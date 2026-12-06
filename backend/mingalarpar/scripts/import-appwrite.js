// Appwrite export -> Postgres, 1:1 (same collection names, same field names, same values).
// Schema is generated from the exported Appwrite schema, so every field the Android app
// reads today exists with the same name and shape.
//
//   node scripts/import-appwrite.js /export/<time> [--replace]
//
// Target: schema "app" in DATABASE_URL. Transient collections are skipped.
// After import it reconciles counts and money totals against the export files and exits
// non-zero on any mismatch.
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import readline from 'node:readline';
import { fileURLToPath } from 'node:url';
import { pool } from '../src/db.js';

// Every collection gets its table (the original code writes to all of them); only the DATA of
// DispatchOffer is skipped: ~250k expired offers of finished orders, never read again.
const SKIP_DATA = new Set(['DispatchOffer']);
// Short-lived positions, rewritten by every online driver within 60 s: no WAL / fsync per GPS write.
const UNLOGGED = new Set(['ActiveDriverLocation']);
const SCHEMA = 'app';
const META = new Set(['$permissions', '$databaseId', '$collectionId', '$sequence', '$tenant']);
const qi = (s) => '"' + String(s).replace(/"/g, '""') + '"';
const T = (c) => `${qi(SCHEMA)}.${qi(c)}`;

// Money/consistency checks: [collection, numeric field] summed on both sides.
const MONEY = [
  ['UserAccount', 'balance'], ['UserAccount', 'customerTripBalance'], ['UserAccount', 'coinBalance'],
  ['AdminCommissionAccountV2', 'balance'], ['AdminCommissionLedgerV2', 'amount'], ['WalletHistory', 'amount'],
  ['TripRecord', 'cost'], ['TopUpRecord', 'amount'], ['DirectTransferV2', 'amount'], ['CashWithdrawalV2', 'amount'],
  ['RideOrder', 'cost'],
];

function columnType(a) {
  const base = {
    string: 'text', varchar: 'text', email: 'text', url: 'text', ip: 'text', enum: 'text',
    integer: 'bigint', bigint: 'bigint', double: 'double precision', float: 'double precision',
    boolean: 'boolean', datetime: 'timestamptz',
  }[a.format && a.type === 'string' ? 'string' : a.type] || 'jsonb'; // relationship/point/line/polygon -> jsonb
  return a.array ? (base === 'jsonb' ? 'jsonb' : `${base}[]`) : base;
}

export function ddlFor(schema) {
  const cols = [`${qi('$id')} text PRIMARY KEY`, `${qi('$createdAt')} timestamptz`, `${qi('$updatedAt')} timestamptz`];
  for (const a of schema.attributes || []) {
    if (a.status && a.status !== 'available') continue;
    if (['$id', '$createdAt', '$updatedAt'].includes(a.key)) continue;
    // Appwrite applies attribute defaults on create; keep them in Postgres too.
    const lit = (v) => typeof v === 'number' ? String(v) : typeof v === 'boolean' ? String(v) : `'${String(v).replace(/'/g, "''")}'`;
    const def = a.default !== undefined && a.default !== null && !a.array ? ` DEFAULT ${lit(a.default)}` : '';
    cols.push(`${qi(a.key)} ${columnType(a)}${def}`);
  }
  const stmts = [`CREATE ${UNLOGGED.has(schema.id) ? 'UNLOGGED ' : ''}TABLE ${T(schema.id)} (\n  ${cols.join(',\n  ')}\n)`];
  const known = new Set(['$id', '$createdAt', '$updatedAt', ...(schema.attributes || []).map((a) => a.key)]);
  for (const ix of schema.indexes || []) {
    if (!['key', 'unique'].includes(ix.type) || !(ix.attributes || []).every((k) => known.has(k))) continue;
    const name = `${schema.id}_${ix.key}`.slice(0, 63);
    stmts.push(`CREATE ${ix.type === 'unique' ? 'UNIQUE ' : ''}INDEX ${qi(name)} ON ${T(schema.id)} (${ix.attributes.map(qi).join(', ')})`);
  }
  return stmts;
}

function sameValue(a, b) {
  if (a === null || a === undefined) return b === null || b === undefined;
  if (Array.isArray(a)) return Array.isArray(b) && a.length === b.length && a.every((x, i) => sameValue(x, b[i]));
  if (typeof a === 'number') return Number(b) === a;
  if (typeof a === 'boolean') return b === a;
  if (typeof a === 'string' && /^\d{4}-\d\d-\d\dT/.test(a) && typeof b === 'string') return Date.parse(a) === Date.parse(b);
  if (typeof a === 'object') return JSON.stringify(a) === JSON.stringify(b);
  return String(a) === String(b);
}

async function* lines(file) {
  const rl = readline.createInterface({ input: fs.createReadStream(file).pipe(zlib.createGunzip()), crlfDelay: Infinity });
  for await (const line of rl) if (line.trim()) yield JSON.parse(line);
}

export async function importExport(root, { replace = false, log = console.log } = {}) {
  const database=new URL(process.env.DATABASE_URL).pathname.slice(1);
  if(!/^mingalarpar_(?:test|staging_import(?:_[a-z0-9]+)?)$/.test(database))
    throw new Error('Import is restricted to a disposable Mingalarpar staging/test database; production cutover requires a separately reviewed promotion');
  const schemaDir = path.join(root, 'schema'), dataDir = path.join(root, 'data');
  const collections = fs.readdirSync(schemaDir).filter((f) => f.endsWith('.json')).map((f) => f.slice(0, -5))
    .sort();
  const exists = (await pool.query('SELECT 1 FROM pg_namespace WHERE nspname = $1', [SCHEMA])).rowCount > 0;
  if (exists && !replace) throw new Error(`schema "${SCHEMA}" already exists; pass --replace to rebuild it`);
  await pool.query(`DROP SCHEMA IF EXISTS ${qi(SCHEMA)} CASCADE`);
  await pool.query(`CREATE SCHEMA ${qi(SCHEMA)}`);
  // Metadata the Appwrite emulator needs: attribute rules per collection, and stored files.
  await pool.query(`CREATE TABLE ${qi(SCHEMA)}."_schema" (collection text PRIMARY KEY, schema jsonb NOT NULL)`);
  await pool.query(`CREATE TABLE ${qi(SCHEMA)}."_files" (bucket text NOT NULL, id text NOT NULL, name text NOT NULL,
    mime text NOT NULL, size bigint NOT NULL, sha256 text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
    owner_id text, deleted_at timestamptz, PRIMARY KEY (bucket, id))`);

  const expected = {}, report = { collections: {}, money: [], ok: true };
  for (const c of collections) {
    const schema = JSON.parse(fs.readFileSync(path.join(schemaDir, `${c}.json`), 'utf8'));
    schema.id = schema.id || c;
    for (const s of ddlFor(schema)) await pool.query(s);
    await pool.query(`INSERT INTO ${qi(SCHEMA)}."_schema" VALUES ($1, $2)`, [c, { attributes: schema.attributes || [], indexes: schema.indexes || [] }]);
    const columns = new Set(['$id', '$createdAt', '$updatedAt', ...(schema.attributes || []).map((a) => a.key)]);
    const file = path.join(dataDir, `${c}.jsonl.gz`);
    let n = 0, batch = [], bytes = 0;
    const sample = []; // reservoir sample for the field-by-field check
    const sums = Object.fromEntries(MONEY.filter(([col]) => col === c).map(([, f]) => [f, 0n]));
    const flush = async () => {
      if (!batch.length) return;
      await pool.query(`INSERT INTO ${T(c)} SELECT * FROM jsonb_populate_recordset(NULL::${T(c)}, $1::jsonb)`, [JSON.stringify(batch)]);
      batch = []; bytes = 0;
    };
    if (fs.existsSync(file) && !SKIP_DATA.has(c)) {
      for await (const doc of lines(file)) {
        const row = {};
        for (const [k, v] of Object.entries(doc)) if (columns.has(k)) row[k] = v;
        for (const f of Object.keys(sums)) if (Number.isFinite(Number(doc[f]))) sums[f] += BigInt(Math.trunc(Number(doc[f])));
        const size = JSON.stringify(row).length;
        batch.push(row); n++; bytes += size;
        const orig = Object.fromEntries(Object.entries(doc).filter(([k]) => !META.has(k))); // compare against the ORIGINAL document
        if (sample.length < 25) sample.push(orig); else { const j = Math.floor(Math.random() * n); if (j < 25) sample[j] = orig; }
        if (batch.length >= 500 || bytes > 8_000_000) await flush();
      }
      await flush();
    }
    expected[c] = { n, sums };
    const got = Number((await pool.query(`SELECT count(*) FROM ${T(c)}`)).rows[0].count);
    // Field-by-field: what Postgres returns must equal what Appwrite exported.
    const diffs = [];
    if (sample.length) {
      const { rows } = await pool.query(`SELECT row_to_json(t) j FROM ${T(c)} t WHERE ${qi('$id')} = ANY($1)`, [sample.map((r) => r.$id)]);
      const byId = new Map(rows.map((r) => [r.j.$id, r.j]));
      for (const src of sample) {
        const dst = byId.get(src.$id);
        if (!dst) { diffs.push(`${src.$id}: missing`); continue; }
        for (const [k, v] of Object.entries(src)) if (!sameValue(v, dst[k])) diffs.push(`${k}`);
      }
    }
    const uniqueDiffs = [...new Set(diffs)];
    const ok = got === n && uniqueDiffs.length === 0;
    report.collections[c] = { exported: n, imported: got, sampled: sample.length, fieldDiffs: uniqueDiffs, ok };
    if (!ok) report.ok = false;
    log(`  ${c.padEnd(30)} ${String(n).padStart(7)} -> ${String(got).padStart(7)}  sample ${String(sample.length).padStart(2)} ${ok ? 'OK' : 'MISMATCH ' + uniqueDiffs.slice(0, 5).join(',')}`);
  }

  for (const [c, f] of MONEY) {
    if (!expected[c]) continue;
    const db = BigInt((await pool.query(`SELECT COALESCE(sum(trunc(${qi(f)}))::text, '0') s FROM ${T(c)}`)).rows[0].s);
    const ex = expected[c].sums[f];
    const ok = db === ex;
    if (!ok) report.ok = false;
    report.money.push({ collection: c, field: f, export: ex.toString(), postgres: db.toString(), ok });
    log(`  sum ${`${c}.${f}`.padEnd(36)} export ${ex.toString().padStart(13)}  postgres ${db.toString().padStart(13)}  ${ok ? 'OK' : 'MISMATCH'}`);
  }
  // Tables were recreated: put the list-cache generation triggers back (migration 006).
  if ((await pool.query(`SELECT to_regprocedure('callme_install_cache_triggers()') AS f`)).rows[0].f) {
    await pool.query('SELECT callme_install_cache_triggers()');
  }
  if ((await pool.query(`SELECT to_regprocedure('callme_install_rt_triggers()') AS f`)).rows[0].f) {
    await pool.query('SELECT callme_install_rt_triggers()');
  }
  // A schema rebuild must restore constraints even if the migration ledger was
  // already populated. Duplicate IDs/negative wallets stop staging promotion.
  await pool.query(fs.readFileSync(new URL('../migrations/014_account_authority.sql',import.meta.url),'utf8'));
  await pool.query(fs.readFileSync(new URL('../migrations/016_varchar_compatibility.sql',import.meta.url),'utf8'));
  await pool.query(fs.readFileSync(new URL('../migrations/017_account_archive.sql',import.meta.url),'utf8'));
  await pool.query(fs.readFileSync(new URL('../migrations/018_account_vehicle_reset.sql',import.meta.url),'utf8'));
  await pool.query(`ANALYZE`);
  return report;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const root = process.argv[2];
  if (!root) { console.error('usage: import-appwrite.js <export-dir> [--replace]'); process.exit(2); }
  const t0 = Date.now();
  importExport(root, { replace: process.argv.includes('--replace') })
    .then(async (r) => {
      console.log(`\n${r.ok ? 'RECONCILIATION PASSED' : 'RECONCILIATION FAILED'} in ${((Date.now() - t0) / 1000).toFixed(1)}s`);
      await pool.end(); process.exit(r.ok ? 0 : 1);
    })
    .catch(async (e) => { console.error('IMPORT FAILED:', e.message); await pool.end(); process.exit(1); });
}
