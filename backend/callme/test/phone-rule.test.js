// Owner phone rule (both companies): one live account per phone; a permanently banned phone cannot open a new one.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { pool } from '../src/db.js';
import { Emulator } from '../src/compat/emulator.js';
import { PERMANENT_UNTIL, PHONE_MESSAGES, phoneHash } from '../src/native/phone-bans.js';

let em, savedArchive = false;
const code = (c) => (e) => e.publicCode === c;
before(async () => {
  delete process.env.PERMANENT_PHONE_BANS_ENABLED; // the rule must not depend on the HMAC phone-ban table
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; CREATE SCHEMA app');
  await pool.query(`CREATE TABLE app."_schema" (collection text PRIMARY KEY, schema jsonb NOT NULL);
    CREATE TABLE app."_files" (bucket text, id text, name text, mime text, size bigint, sha256 text, created_at timestamptz DEFAULT now(), PRIMARY KEY (bucket, id));
    CREATE TABLE app."UserAccount" ("$id" text PRIMARY KEY, "$createdAt" timestamptz, "$updatedAt" timestamptz, phone text, role text, "bannedUntil" bigint DEFAULT 0);
    CREATE TABLE app."DriverProfile" ("$id" text PRIMARY KEY, "$createdAt" timestamptz, "$updatedAt" timestamptz, phone text, name text);
    CREATE TABLE app."RegistrationRequest" ("$id" text PRIMARY KEY, "$createdAt" timestamptz, "$updatedAt" timestamptz, phone text, status text, "declineReason" text);`);
  const str = (key) => ({ key, type: 'string', size: 64 });
  await pool.query(`INSERT INTO app."_schema" VALUES ('UserAccount', $1), ('RegistrationRequest', $2), ('DriverProfile', $3)`, [
    { attributes: [str('phone'), str('role'), { key: 'bannedUntil', type: 'integer', default: 0 }] },
    { attributes: [str('phone'), str('status'), str('declineReason')] }, { attributes: [str('phone'), str('name')] }]);
  // Test database only: park a real archive table (it has more NOT NULL columns) and use a minimal one.
  if ((await pool.query("SELECT to_regclass('public.phone_rule_saved_archive') AS t")).rows[0].t) // an interrupted earlier run
    await pool.query('DROP TABLE IF EXISTS backend_account_archive; ALTER TABLE phone_rule_saved_archive RENAME TO backend_account_archive');
  savedArchive = !!(await pool.query("SELECT to_regclass('public.backend_account_archive') AS t")).rows[0].t;
  if (savedArchive) await pool.query('ALTER TABLE backend_account_archive RENAME TO phone_rule_saved_archive');
  await pool.query('CREATE TABLE backend_account_archive (account_id text PRIMARY KEY)');
  em = await new Emulator({ pool }).load();
  await em.create('UserAccount', 'live', { phone: '09781234567', role: 'Driver' });
  await em.create('UserAccount', 'banned', { phone: '+959790000001', role: 'Driver', bannedUntil: PERMANENT_UNTIL });
  await em.create('UserAccount', 'gone', { phone: '09790000002', role: 'Driver', bannedUntil: PERMANENT_UNTIL });
  await pool.query("INSERT INTO backend_account_archive(account_id) VALUES ('gone')");
});
after(async () => {
  await pool.query('DROP TABLE backend_account_archive');
  if (savedArchive) await pool.query('ALTER TABLE phone_rule_saved_archive RENAME TO backend_account_archive');
  await pool.end();
});

test('a phone with a live account cannot open another account, in any phone format', async () => {
  await assert.rejects(em.create('UserAccount', 'dup1', { phone: '+959781234567', role: 'Driver' }), code('PHONE_ALREADY_REGISTERED'));
  await assert.rejects(em.create('RegistrationRequest', 'r1', { phone: '09 7812 34567', status: 'pending' }), code('PHONE_ALREADY_REGISTERED'));
});

test('a permanently banned phone cannot register again and gets the ban message', async () => {
  await assert.rejects(em.create('RegistrationRequest', 'r2', { phone: '09790000001', status: 'pending' }),
    (e) => e.publicCode === 'PHONE_PERMANENTLY_BANNED' && e.message === PHONE_MESSAGES.banned && e.status === 403);
  await assert.rejects(em.create('UserAccount', 'dup2', { phone: '09790000001', role: 'Customer' }), code('PHONE_PERMANENTLY_BANNED'));
});

test('an archived account still holds its phone (not a ban); a permanently deleted account frees it', async () => {
  // 'gone' is archived with the archive suspension (permanent bannedUntil), exactly like Mingalarpar's Archive.
  await assert.rejects(em.create('RegistrationRequest', 'r3', { phone: '09790000002', status: 'pending' }), code('PHONE_ALREADY_REGISTERED'));
  await em.create('UserAccount', 'fresh', { phone: '09790000003', role: 'Driver' });
  await em.create('RegistrationRequest', 'r5', { phone: '09790000003', status: 'approved' });
  await em.delete('UserAccount', 'fresh');
  assert.equal((await em.get('RegistrationRequest', 'r5')).status, 'declined'); // old approval no longer blocks re-applying
  await em.create('UserAccount', 'fresh', { phone: '09790000003', role: 'Customer' });
  await em.create('RegistrationRequest', 'r4', { phone: '09781234567', status: 'customer_created' });
});

test('changing an account phone to one in use is refused; keeping the same phone is allowed', async () => {
  await assert.rejects(em.update('UserAccount', 'fresh', { phone: '09781234567' }), code('PHONE_ALREADY_REGISTERED'));
  await em.update('UserAccount', 'live', { phone: '+959781234567' });
});

test('a deleted, permanently banned account keeps its phone banned (ban registry)', async () => {
  process.env.PERMANENT_PHONE_BANS_ENABLED = 'true'; process.env.PHONE_BAN_HMAC_SECRET = 'ab'.repeat(32);
  try {
    await pool.query(`CREATE TABLE IF NOT EXISTS backend_permanent_phone_ban (phone_hash char(64) PRIMARY KEY, active boolean NOT NULL,
      reason text NOT NULL, set_by text NOT NULL, set_at timestamptz NOT NULL DEFAULT now(), lifted_by text, lifted_at timestamptz)`);
    await pool.query(`INSERT INTO backend_permanent_phone_ban(phone_hash,active,reason,set_by) VALUES ($1,true,'test','test')
      ON CONFLICT (phone_hash) DO UPDATE SET active=true`, [phoneHash('09790000009')]);
    await assert.rejects(em.create('RegistrationRequest', 'r9', { phone: '+959790000009', status: 'pending' }),
      (e) => e.publicCode === 'PHONE_PERMANENTLY_BANNED' && e.message === PHONE_MESSAGES.banned);
    // deleting a permanently banned account records its ban, so the phone stays banned
    await em.create('UserAccount', 'b2', { phone: '09790000008', role: 'Customer', bannedUntil: PERMANENT_UNTIL });
    await em.delete('UserAccount', 'b2');
    await assert.rejects(em.create('UserAccount', 'b3', { phone: '09790000008', role: 'Driver' }), code('PHONE_PERMANENTLY_BANNED'));
  } finally {
    await pool.query('DELETE FROM backend_permanent_phone_ban WHERE phone_hash = ANY($1)', [[phoneHash('09790000009'), phoneHash('09790000008')]]);
    delete process.env.PERMANENT_PHONE_BANS_ENABLED; delete process.env.PHONE_BAN_HMAC_SECRET;
  }
});

test('deleting an account deletes its DriverProfile, unless another account still uses that phone', async () => {
  await em.create('UserAccount', 'dp1', { phone: '09790000020', role: 'Driver' });
  await em.create('DriverProfile', 'p1', { phone: '+959790000020', name: 'Driver One' });
  await em.delete('UserAccount', 'dp1');
  await assert.rejects(em.get('DriverProfile', 'p1'), (e) => e.status === 404);
  // two legacy rows share a phone (Call Me has a few): deleting one keeps the profile of the other
  await pool.query(`INSERT INTO app."UserAccount" ("$id",phone,role) VALUES ('dp2','09790000021','Driver'), ('dp3','09790000021','Driver')`);
  await em.create('DriverProfile', 'p2', { phone: '09790000021', name: 'Shared' });
  await em.delete('UserAccount', 'dp2');
  assert.equal((await em.get('DriverProfile', 'p2')).name, 'Shared');
});
