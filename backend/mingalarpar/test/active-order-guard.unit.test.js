import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import { buildLegacyExports } from '../scripts/legacy-exports.js';
import {
  ACTIVE_ORDER_GUARD_CUTOVER_ISO,
  driverLockKeyOf,
  findDriverActiveBlockingOrder,
  formatActiveOrderBlockMessage,
  resolveDriverAcceptLockKey,
} from '../src/native/active-order-guard.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');

test('resolveDriverAcceptLockKey hashes tokenHash and omits revoked or blank sessions', async () => {
  const calls = [];
  const query = async (sql, params) => {
    calls.push({ sql, params });
    if (params[0] === sha('tok-valid')) return { rows: [{ accountDocumentId: 'acc-1' }] };
    return { rows: [] };
  };

  assert.equal(await resolveDriverAcceptLockKey(query, ''), '');
  assert.equal(await resolveDriverAcceptLockKey(query, 'tok-missing'), '');
  assert.equal(await resolveDriverAcceptLockKey(query, 'tok-valid'), 'driver-accept:acc-1');
  assert.equal(calls.length, 2);
  assert.match(calls[1].sql, /LegacySessionV2/);
});

test('formatActiveOrderBlockMessage returns exact owner Burmese message without conflict/409 triggers', () => {
  const msg = formatActiveOrderBlockMessage({ $id: 'o1', displayId: 'App-M001' });
  assert.equal(msg, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');
  assert.equal(/409|conflict|not found|server/i.test(msg), false);
});

test('findDriverActiveBlockingOrder acquires xact lock only when not already pre-locked by runRequest', async () => {
  const queries = [];
  const client = {
    async query(sql, params) {
      queries.push({ sql, params });
      if (sql.includes('FROM matching_orders')) {
        return { rows: [{ $id: 'ord-1', displayId: 'App-M001', status: 'in_progress', isManualTrip: false }] };
      }
      return { rows: [] };
    },
  };
  const actor = { $id: 'acc-1', userId: '1001', phone: '09111' };
  const hit1 = await findDriverActiveBlockingOrder({ client, actor, excludeOrderId: 'ord-2' });
  assert.equal(hit1.$id, 'ord-1');
  assert.equal(hit1.source, 'RideOrder');
  assert.ok(queries[0].sql.includes('pg_advisory_xact_lock'));
  assert.deepEqual(queries[0].params, [driverLockKeyOf(actor)]);

  queries.length = 0;
  const hit2 = await findDriverActiveBlockingOrder({
    client,
    actor,
    excludeOrderId: 'ord-2',
    alsStore: { driverAcceptLocked: driverLockKeyOf(actor) },
  });
  assert.equal(hit2.$id, 'ord-1');
  assert.equal(queries.some((q) => q.sql.includes('pg_advisory_xact_lock')), false);
});

test('findDriverActiveBlockingOrder checks unpublished DispatchClaim when RideOrder check returns empty', async () => {
  const client = {
    async query(sql) {
      if (sql.includes('FROM app."DispatchClaim"')) {
        return { rows: [{ $id: 'ord-claim', displayId: 'Dis-M009', status: 'pending' }] };
      }
      return { rows: [] };
    },
  };
  const hit = await findDriverActiveBlockingOrder({
    client,
    actor: { $id: 'acc-1', userId: '1001', phone: '09111' },
    excludeOrderId: 'ord-other',
    cutoverIso: ACTIVE_ORDER_GUARD_CUTOVER_ISO,
  });
  assert.deepEqual(hit, { $id: 'ord-claim', displayId: 'Dis-M009', status: 'pending', source: 'DispatchClaim' });
});

test('Mingalarpar push-events runtime enforces instant GLOBAL without VIP or 30s Staff-first delay while excluding busy drivers', () => {
  buildLegacyExports();
  const src = fs.readFileSync(new URL('../legacy/push-events/main.js.runtime.js', import.meta.url), 'utf8');
  assert.match(src, /const SD1_PRESENCE_FRESH_MS=300000;/);
  assert.match(src, /async function sd1OnlineGlobalPhones\(db\)/);
  assert.match(src, /Query\.greaterThan\("\$updatedAt",cutoff\)/);
  assert.match(src, /!acceptedAppIds\.has\(sd1Norm\(user\.userId\)\)/);
  assert.match(src, /sd1GlobalStaffRole\(user\.role\)\|\|onlinePhones\.has\(sd1Norm\(user\.phone\)\)/);
  assert.match(src, /const acceptedAppIds=await sd1AcceptedAppIds\(db\);/);
  assert.match(src, /if\(false && order\.isAdminOrder===true && !skipRoleStaffGate\)\{/);
  assert.match(src, /isVip:false/);
  assert.match(src, /offerVip:"0"/);
});
