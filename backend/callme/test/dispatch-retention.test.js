// DispatchOffer retention on real PostgreSQL (scratch *_test database only).
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';
import { pruneDispatchOffers } from '../src/native/dispatch-retention.js';

const ids = async () => (await pool.query(`SELECT "$id" FROM app."DispatchOffer" ORDER BY 1`)).rows.map((r) => r.$id);
before(async () => {
  assert.match(new URL(process.env.DATABASE_URL).pathname, /_test$/);
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await migrate();
  const order = (id, status, ice, minutesAgo) => pool.query(`INSERT INTO app."RideOrder" ("$id","$createdAt","$updatedAt",status,"iceOrder")
    VALUES ($1, now(), now() - make_interval(mins => $4), $2, $3)`, [id, status, ice, minutesAgo]);
  await order('o-open', 'pending', false, 60);
  await order('o-accepted-old', 'accepted', false, 60);
  await order('o-cancelled-recent', 'cancelled', false, 2);
  await order('o-frozen-old', 'pending', true, 60);
  const offer = (id, orderId, hoursAgo = 0) => pool.query(`INSERT INTO app."DispatchOffer" ("$id","$createdAt","$updatedAt","orderId","userId",status)
    VALUES ($1, now() - make_interval(hours => $3), now(), $2, 'u-' || $1, 'OFFERED')`, [id, orderId, hoursAgo]);
  for (let i = 0; i < 3; i++) {
    await offer(`open-${i}`, 'o-open'); await offer(`acc-${i}`, 'o-accepted-old');
    await offer(`can-${i}`, 'o-cancelled-recent'); await offer(`ice-${i}`, 'o-frozen-old');
  }
  await offer('orphan-old', 'o-deleted', 48); await offer('orphan-new', 'o-deleted-2', 1);
});
after(async () => { await pool.end(); });

test('only offers of orders resolved >10 min ago, and day-old orphans, are pruned', async () => {
  const r = await pruneDispatchOffers(pool, { batch: 2 });
  assert.deepEqual(r, { resolvedOffersDeleted: 6, orphanOffersDeleted: 1 });
  assert.deepEqual(await ids(), ['can-0', 'can-1', 'can-2', 'open-0', 'open-1', 'open-2', 'orphan-new']);
  assert.deepEqual(await pruneDispatchOffers(pool), { resolvedOffersDeleted: 0, orphanOffersDeleted: 0 });
  assert.equal(Number((await pool.query(`SELECT count(*) FROM app."RideOrder"`)).rows[0].count), 4, 'orders are never deleted');
});
