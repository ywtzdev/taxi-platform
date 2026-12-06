// One-off, idempotent: accounts (not deleted/archived) that already carry a permanent ban (bannedUntil = PERMANENT_UNTIL, e.g. set before
// the ban registry existed) get a backend_permanent_phone_ban row, so the phone stays banned even if the account is
// deleted later. Only inserts; never lifts or changes a ban. Prints counts only (no phone numbers).
// Run inside the company's API container (it has PHONE_BAN_HMAC_SECRET):  node scripts/backfill-phone-bans.js [--apply]
import { pool } from '../src/db.js';
import { PERMANENT_UNTIL, phoneHash, phoneBansEnabled } from '../src/native/phone-bans.js';

const apply = process.argv.includes('--apply');
if (!phoneBansEnabled()) { console.log('PERMANENT_PHONE_BANS_ENABLED is not true; nothing to do'); process.exit(0); }
let candidates = 0, added = 0, skipped = 0;
const client = await pool.connect();
try {
  await client.query('BEGIN');
  // Mingalarpar's Delete archives an account and sets the same permanent bannedUntil: that is a delete, not a ban.
  const archive = (await client.query("SELECT to_regclass('public.backend_account_archive') AS t")).rows[0].t;
  for (const collection of ['UserAccount', 'Customer']) {
    if (!(await client.query(`SELECT to_regclass('app."${collection}"') AS t`)).rows[0].t) continue;
    const rows = (await client.query(`SELECT "$id" AS id, phone FROM app."${collection}"
      WHERE coalesce("bannedUntil"::text,'0') ~ '^[0-9]+$' AND coalesce("bannedUntil"::text,'0')::numeric >= $1
      ${archive ? 'AND NOT EXISTS (SELECT 1 FROM backend_account_archive a WHERE a.account_id = "$id")' : ''}`, [PERMANENT_UNTIL])).rows;
    for (const row of rows) {
      candidates++;
      let key;
      try { key = phoneHash(row.phone); } catch { skipped++; continue; }
      const existing = await client.query('SELECT active FROM backend_permanent_phone_ban WHERE phone_hash=$1', [key]);
      if (existing.rows[0]?.active) continue;
      if (existing.rowCount) { skipped++; continue; } // a lifted ban stays a SuperAdmin decision
      await client.query(`INSERT INTO backend_permanent_phone_ban(phone_hash,active,reason,set_by) VALUES ($1,true,$2,'system-backfill')`,
        [key, 'Permanent ban recorded before the ban registry existed']);
      await client.query(`INSERT INTO backend_permanent_phone_ban_account(phone_hash,collection,account_id,previous_until)
        VALUES ($1,$2,$3,0) ON CONFLICT DO NOTHING`, [key, collection, row.id]);
      await client.query(`INSERT INTO backend_phone_ban_audit(phone_hash,actor_id,action,reason) VALUES ($1,'system-backfill','BAN',$2)`,
        [key, 'Backfill of an existing permanent ban']);
      added++;
    }
  }
  await client.query(apply ? 'COMMIT' : 'ROLLBACK');
} catch (e) { await client.query('ROLLBACK'); throw e; } finally { client.release(); await pool.end(); }
console.log(JSON.stringify({ mode: apply ? 'applied' : 'dry-run', permanentBannedAccounts: candidates, registryRowsAdded: added, skipped }));
