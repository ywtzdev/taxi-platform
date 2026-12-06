import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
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
  assert.match(calls[1].sql, /COALESCE\(revoked, false\) IS NOT TRUE/);
});

test('formatActiveOrderBlockMessage preserves clean Burmese message without conflict/409 triggers', () => {
  const msg = formatActiveOrderBlockMessage({ $id: 'o1', displayId: 'App-M041' });
  assert.equal(msg, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');
  assert.equal(/409|conflict|not found|server/i.test(msg), false);
  assert.equal(
    formatActiveOrderBlockMessage({}),
    'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ'
  );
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

test('findDriverActiveBlockingOrder fallback api.list handles exclusions (same order, outbound, pre-cutover, stale, unstarted scheduled, settled)', async () => {
  const nowIso = new Date().toISOString();
  const oldCutoverIso = '2026-11-10T00:00:00Z';
  const staleIso = new Date(Date.now() - 13 * 3600_000).toISOString();
  const docsById = [
    { $id: 'same-ord', status: 'accepted', acceptedById: '1001', $createdAt: nowIso, $updatedAt: nowIso },
    { $id: 'out-ord', status: 'accepted', acceptedById: '1001', transferDirection: 'out', $createdAt: nowIso, $updatedAt: nowIso },
    { $id: 'old-ord', status: 'accepted', acceptedById: '1001', $createdAt: oldCutoverIso, $updatedAt: nowIso },
    { $id: 'stale-ord', status: 'accepted', acceptedById: '1001', $createdAt: nowIso, $updatedAt: staleIso },
    { $id: 'sched-wait', status: 'accepted', acceptedById: '1001', isScheduled: true, $createdAt: nowIso, $updatedAt: nowIso },
    { $id: 'settled-ord', status: 'accepted', acceptedById: '1001', $createdAt: nowIso, $updatedAt: nowIso },
  ];
  const api = {
    async list(collection, queries = []) {
      if (collection === 'RideOrder') return { documents: docsById };
      if (collection === 'TripRecord') {
        const parsed = queries.map((s) => JSON.parse(s));
        const customIdQ = parsed.find((q) => q.attribute === 'customId');
        const target = customIdQ?.values?.[0];
        const all = [{ $id: 't1', customId: 'settled-ord' }];
        return { documents: target ? all.filter((d) => d.customId === target) : all };
      }
      return { documents: [] };
    },
  };
  const clear = await findDriverActiveBlockingOrder({
    api,
    actor: { $id: 'acc-1', userId: '1001', phone: '09111' },
    excludeOrderId: 'same-ord',
  });
  assert.equal(clear, null);

  docsById.push({
    $id: 'live-sched',
    orderDisplayIdV2: 'Sch-M001',
    status: 'in_progress',
    acceptedById: '1001',
    isScheduled: true,
    $createdAt: nowIso,
    $updatedAt: nowIso,
  });
  const blocked = await findDriverActiveBlockingOrder({
    api,
    actor: { $id: 'acc-1', userId: '1001', phone: '09111' },
    excludeOrderId: 'same-ord',
  });
  assert.equal(blocked.$id, 'live-sched');
  assert.equal(blocked.displayId, 'Sch-M001');
});
