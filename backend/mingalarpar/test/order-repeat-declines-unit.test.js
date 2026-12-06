// Unit test (no database): Mingalarpar Creator Repeat restores drivers who declined, keeps
// creator-configured exclusions, and the legacy business-ops runtime is wired to both hooks.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { recordDriverDecline, restoreDeclinedDriversOnRepeat } from '../src/native/order-repeat-declines.js';
import { buildLegacyExports } from '../scripts/legacy-exports.js';

function fakeClient({ declines = [], offers = [] } = {}) {
  const table = new Map(declines.map((d) => [`${d.order_id}|${d.identity}`, d]));
  const calls = [];
  return {
    calls,
    table,
    async query(sql, params = []) {
      calls.push(sql.trim().split(/\s+/).slice(0, 2).join(' '));
      if (/^(SAVEPOINT|RELEASE|ROLLBACK)/.test(sql.trim())) return { rows: [] };
      if (sql.includes('INSERT INTO order_driver_declines')) {
        table.set(`${params[0]}|${params[1]}`, { order_id: params[0], identity: params[1], declined_at: params[2] });
        return { rows: [] };
      }
      if (sql.includes('DELETE FROM order_driver_declines')) {
        const rows = [];
        for (const [k, v] of table) if (v.order_id === params[0]) { rows.push({ identity: v.identity }); table.delete(k); }
        return { rows };
      }
      if (sql.includes('FROM app."DispatchOffer"')) return { rows: offers.filter((o) => o.order_id === params[0]) };
      throw new Error(`unexpected SQL: ${sql}`);
    },
  };
}

test('decline is recorded under both phone and userId of the driver', async () => {
  const client = fakeClient();
  await recordDriverDecline({ client, orderId: 'ord1', actor: { phone: '09111', userId: '4321' } });
  assert.deepEqual([...client.table.keys()].sort(), ['ord1|09111', 'ord1|4321']);
});

test('Repeat restores declined drivers but keeps creator exclusions', async () => {
  const client = fakeClient();
  await recordDriverDecline({ client, orderId: 'ord1', actor: { phone: '09111', userId: '4321' } });
  const order = { $id: 'ord1', excludedDriverIds: ['09111', '4321', '09222' /* creator excluded */] };
  const r = await restoreDeclinedDriversOnRepeat({ client, order, now: 1000 });
  assert.deepEqual(r.excludedDriverIds, ['09222']);
  assert.equal(r.restoredCount, 2);
  assert.equal(client.table.size, 0, 'decline records are consumed by the Repeat');
});

test('Repeat re-offers DECLINED dispatch offers and restores their drivers', async () => {
  const client = fakeClient({ offers: [
    { order_id: 'ord2', offer_id: 'o1', user_id: '777', user_phone: '09777', offer_status: 'DECLINED', offer_wave: 'D1S' },
    { order_id: 'ord2', offer_id: 'o2', user_id: '888', user_phone: '09888', offer_status: 'OFFERED', offer_wave: 'D1S' },
  ] });
  const order = { $id: 'ord2', excludedDriverIds: ['09777', '777', '09999'], dispatchRevision: 1, dispatchWave: 'D2S' };
  const r = await restoreDeclinedDriversOnRepeat({ client, order, now: 5000 });
  assert.deepEqual(r.excludedDriverIds, ['09999']);
  assert.deepEqual(r.offerUpdates, [{ documentId: 'o1', data: { status: 'OFFERED', wave: 'GLOBAL', offeredAt: 5000, acceptNotBefore: 5000, revealNotBefore: 5000 } }]);
  assert.equal(r.dispatchWave, 'GLOBAL');
});

test('Repeat with no client (no DB) changes nothing', async () => {
  const r = await restoreDeclinedDriversOnRepeat({ client: null, order: { $id: 'x', excludedDriverIds: ['a'] } });
  assert.deepEqual(r.excludedDriverIds, ['a']);
  assert.deepEqual(r.offerUpdates, []);
});

test('business-ops runtime records declines and restores them on RE_ALERT_ORDER', () => {
  buildLegacyExports();
  const src = fs.readFileSync(new URL('../legacy/business-ops/main.js.runtime.js', import.meta.url), 'utf8');
  const fnBody = (name) => {
    const start = src.indexOf(`async function ${name}(`);
    assert.ok(start >= 0, `${name} missing`);
    return src.slice(start, src.indexOf('\nasync function ', start + 10));
  };
  assert.match(src, /from "\.\.\/\.\.\/src\/native\/order-repeat-declines\.js"/);
  assert.match(fnBody('declineOrderForDriverAuthoritatively'), /await __recordDriverDecline\(/);
  const reAlert = fnBody('reAlertOrder');
  assert.match(reAlert, /__restoreDeclinedDriversOnRepeat\(/);
  assert.match(reAlert, /excludedDriverIds: __repeatRestore\.excludedDriverIds/);
});
