// ACTIVE_TAXIS_COUNT on real PostgreSQL (scratch *_test database only).
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';
import { activeTaxisCount, resetActiveTaxisCache, ACTIVE_TAXI_HANDLERS } from '../src/native/active-taxis.js';

before(async () => {
  assert.match(new URL(process.env.DATABASE_URL).pathname, /_test$/);
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await migrate();
  const now = Date.now(), loc = (id, phone, role, lat, lng, ageMin) => pool.query(`INSERT INTO app."ActiveDriverLocation"
    ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking") VALUES ($1,now(),now(),$2,$3,$4,$5,0,$6,false)`,
    [id, phone, role, lat, lng, now - ageMin * 60000]);
  await loc('a', '0911', 'Driver', 16.8, 96.1, 1);
  await loc('a2', '0911', 'Driver', 16.8, 96.1, 2);      // duplicate row of the same phone counts once
  await loc('b', '0922', 'Admin', 16.8, 96.1, 10);
  await loc('c', '0933', 'Driver', 16.8, 96.1, 31);      // stale
  await loc('d', '0944', 'Super Admin', 16.8, 96.1, 1);  // SuperAdmin hidden from the fleet
  await loc('e', '0955', 'Driver', 0, 0, 1);             // no fix
  await loc('f', '0999999999', 'Driver', 16.8, 96.1, 1); // placeholder phone
});
after(async () => { await pool.end(); });

test('counts distinct fresh fleet phones with the fleet-map rules; cached for 15 s', async () => {
  resetActiveTaxisCache();
  const ctx = { client: pool }, t = Date.now();
  assert.equal((await activeTaxisCount(ctx, t)).count, 2);
  await pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated"=$1 WHERE "$id"='c'`, [t]);
  assert.equal((await activeTaxisCount(ctx, t + 1000)).count, 2, 'served from cache');
  assert.equal((await activeTaxisCount(ctx, t + 16000)).count, 3, 'refreshed after 15 s');
});

test('customers cannot read the fleet size', async () => {
  await assert.rejects(() => ACTIVE_TAXI_HANDLERS.ACTIVE_TAXIS_COUNT({ client: pool }, { role: 'Customer' }), (e) => e.publicCode === 'ROLE_FORBIDDEN');
});
