// Owner rule: trips/orders of a permanently deleted account stay, and its person is shown as "<name> (Deleted)".
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { pool } from '../src/db.js';
import { labelDeleted, forgetDeletedCache } from '../src/native/deleted-labels.js';

before(async () => {
  await pool.query(`CREATE TABLE IF NOT EXISTS backend_retired_user_id (user_id text PRIMARY KEY, collection text NOT NULL DEFAULT '',
    account_id text NOT NULL DEFAULT '', retired_at timestamptz NOT NULL DEFAULT now())`);
  await pool.query(`INSERT INTO backend_retired_user_id(user_id) VALUES ('DEL1') ON CONFLICT DO NOTHING`);
  forgetDeletedCache();
});
after(async () => { await pool.query(`DELETE FROM backend_retired_user_id WHERE user_id='DEL1'`); await pool.end(); });

test('names of deleted people are labelled on the way out; records and other names stay as they are', async () => {
  const trip = { $id: 't1', driverId: 'DEL1', driverName: 'Ko Aung', cost: 5000 };
  const order = { $id: 'o1', acceptedById: 'DEL1', acceptedByName: 'Ko Aung', creatorId: 'C9', creatorName: 'Staff A', customerName: 'Passenger' };
  const customerOrder = { $id: 'o2', creatorId: 'DEL1', creatorName: 'Ma Su', customerName: 'Ma Su', customerPortalOrder: true, acceptedById: 'D2', acceptedByName: 'Ko Ko' };
  const staffOrder = { $id: 'o3', creatorId: 'DEL1', creatorName: 'Ex staff', customerName: 'Walk-in', customerPortalOrder: false };
  const body = { ok: true, result: { rows: [trip, order, customerOrder, staffOrder] } };
  const out = await labelDeleted(body);
  const [t, o, c, s] = out.result.rows;
  assert.equal(t.driverName, 'Ko Aung (Deleted)'); assert.equal(t.cost, 5000);
  assert.equal(o.acceptedByName, 'Ko Aung (Deleted)'); assert.equal(o.creatorName, 'Staff A'); assert.equal(o.customerName, 'Passenger');
  assert.equal(c.creatorName, 'Ma Su (Deleted)'); assert.equal(c.customerName, 'Ma Su (Deleted)'); assert.equal(c.acceptedByName, 'Ko Ko');
  assert.equal(s.creatorName, 'Ex staff (Deleted)'); assert.equal(s.customerName, 'Walk-in');
  assert.equal(trip.driverName, 'Ko Aung', 'input objects are never mutated (emulator caches share them)');
  assert.equal((await labelDeleted(out)).result.rows[0].driverName, 'Ko Aung (Deleted)', 'labelling twice adds nothing');
  const untouched = { rows: [{ driverId: 'LIVE', driverName: 'Ko Live' }] };
  assert.equal(await labelDeleted(untouched), untouched);
});
