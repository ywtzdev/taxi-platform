// Move inline base64 media (old rows) into storage files and store the file URL instead.
// The app already plays/shows both forms (it checks for "https://" first, else base64-decodes), and new
// uploads already store URLs - so users see no difference, but lists like the order board stop shipping
// megabytes of base64 on every refresh.
//   node scripts/externalize-media.js [--dry-run]
// Re-runnable: only values that are not URLs and are longer than MIN_LEN are touched; file ids are the
// content hash, so a re-run never duplicates.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { pool } from '../src/db.js';

const FIELDS = [
  ['RideOrder', 'audioBase64'], ['ChatMessage', 'imageBase64'], ['ChatMessage', 'audioBase64'],
  ['DriverProfile', 'profilePicBase64'], ['TopUpRecord', 'slipUrl'], ['Customer', 'profileImageUrl'], ['DriverProfile', 'profileImageUrl'],
];
const MIN_LEN = 512;
const BUCKET = 'pickup_media_bucket';

function sniff(buf) {
  const h = buf.subarray(0, 16);
  if (h[0] === 0xff && h[1] === 0xd8) return ['image/jpeg', 'jpg'];
  if (h.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))) return ['image/png', 'png'];
  if (h.subarray(0, 4).toString() === 'RIFF' && h.subarray(8, 12).toString() === 'WEBP') return ['image/webp', 'webp'];
  if (h.subarray(0, 3).toString() === 'GIF') return ['image/gif', 'gif'];
  if (h.subarray(4, 8).toString() === 'ftyp') return ['audio/mp4', 'm4a'];
  if (h.subarray(0, 5).toString() === '#!AMR') return ['audio/amr', 'amr'];
  if (h.subarray(0, 4).toString() === 'OggS') return ['audio/ogg', 'ogg'];
  if (h.subarray(0, 3).toString() === 'ID3' || (h[0] === 0xff && (h[1] & 0xe0) === 0xe0)) return ['audio/mpeg', 'mp3'];
  return null;
}

export async function externalize({ storageDir = process.env.STORAGE_DIR || '/data/storage', publicUrl = process.env.PUBLIC_API_URL, dryRun = false, log = console.log } = {}) {
  if (!publicUrl) throw new Error('PUBLIC_API_URL is required');
  const base = `${publicUrl.replace(/\/$/, '')}/v1/storage/buckets/${BUCKET}/files/`;
  const report = {};
  fs.mkdirSync(path.join(storageDir, BUCKET), { recursive: true });
  for (const [table, col] of FIELDS) {
    const exists = (await pool.query(`SELECT 1 FROM information_schema.columns WHERE table_schema = 'app' AND table_name = $1 AND column_name = $2`, [table, col])).rowCount;
    if (!exists) continue;
    const r = { rows: 0, moved: 0, bytes: 0, skipped: 0 };
    let after = '';
    for (;;) {
      const rows = (await pool.query(`SELECT "$id", "${col}" AS v FROM app."${table}"
        WHERE "$id" > $1 AND length("${col}") > $2 AND "${col}" NOT LIKE 'http%' ORDER BY "$id" LIMIT 100`, [after, MIN_LEN])).rows;
      if (!rows.length) break;
      after = rows.at(-1).$id;
      for (const row of rows) {
        r.rows++;
        const raw = String(row.v).replace(/^data:[^;]+;base64,/, '').replace(/\s+/g, '');
        if (!/^[A-Za-z0-9+/=_-]+$/.test(raw)) { r.skipped++; continue; }
        const buf = Buffer.from(raw.replace(/-/g, '+').replace(/_/g, '/'), 'base64');
        const kind = sniff(buf);
        if (!kind || buf.length < 64) { r.skipped++; continue; }
        const sha = crypto.createHash('sha256').update(buf).digest('hex');
        const id = 'm' + sha.slice(0, 35);
        r.bytes += raw.length;
        if (dryRun) { r.moved++; continue; }
        const file = path.join(storageDir, BUCKET, id);
        if (!fs.existsSync(file)) fs.writeFileSync(file, buf);
        await pool.query(`INSERT INTO app."_files" (bucket, id, name, mime, size, sha256) VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT DO NOTHING`,
          [BUCKET, id, `${id}.${kind[1]}`, kind[0], buf.length, sha]);
        // Only replace if the value did not change meanwhile.
        const u = await pool.query(`UPDATE app."${table}" SET "${col}" = $3 WHERE "$id" = $1 AND md5("${col}") = md5($2)`, [row.$id, row.v, base + id + '/view']);
        if (u.rowCount) r.moved++; else r.skipped++;
      }
    }
    if (r.rows) { report[`${table}.${col}`] = r; log(`  ${table}.${col}: ${r.moved}/${r.rows} moved to files (${(r.bytes / 1048576).toFixed(1)} MB of base64), ${r.skipped} left as is`); }
  }
  if (!Object.keys(report).length) log('  no inline base64 media found');
  return report;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  await externalize({ dryRun: process.argv.includes('--dry-run') });
  await pool.end();
}
