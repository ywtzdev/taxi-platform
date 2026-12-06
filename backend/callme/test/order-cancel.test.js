import test from 'node:test';
import assert from 'node:assert/strict';
import {
  CANCEL_CHOICE,
  ORDER_CANCEL_HANDLERS,
  assertNotArrivedOrDeparted,
  cancelPendingOffers,
  isLockedRideStage,
  isLockedStatus,
  requireCreatorOrStaff,
} from '../src/native/order-cancel.js';
import { Federation } from '../src/federation/engine.js';
import { recordCancelPenalty, totals } from '../src/federation/commission.js';

function makeMockCtx({ orders = {}, users = {}, chats = [], settings = { appCommission: 500, adminOrderFee: 300, adminCommissionEnabled: true } } = {}) {
  const state = {
    RideOrder: new Map(Object.entries(orders).map(([k, v]) => [k, { $id: k, ...v }])),
    UserAccount: new Map(Object.entries(users).map(([k, v]) => [k, { $id: k, ...v }])),
    WalletHistory: new Map(),
    ChatMessage: new Map(chats.map((c, i) => [c.$id || `c_${i}`, { $id: c.$id || `c_${i}`, ...c }])),
    FinanceOperationV2: new Map(),
    AdminCommissionAccountV2: new Map([['global', { $id: 'global', balance: 0, lifetimeEarned: 0, lifetimeCleared: 0 }]]),
    AdminCommissionLedgerV2: new Map(),
    DispatchOffer: new Map(),
  };
  const schemas = new Map(Object.keys(state).map((name) => [name, { attrs: { has: () => true } }]));
  const em = {
    schema: { has: (c) => schemas.has(c) },
    col: (c) => schemas.get(c),
    async get(c, id) {
      const row = state[c]?.get(id);
      if (!row) throw Object.assign(new Error('not found'), { status: 404 });
      return { ...row };
    },
    async update(c, id, patch) {
      const row = state[c]?.get(id);
      if (!row) throw Object.assign(new Error('not found'), { status: 404 });
      const next = { ...row, ...patch };
      state[c].set(id, next);
      return { ...next };
    },
    async create(c, id, data) {
      const next = { $id: id, ...data };
      state[c].set(id, next);
      return { ...next };
    },
  };
  const client = {
    async query(sql, params = []) {
      if (sql.includes('FROM app."ChatMessage"') && sql.includes('driver_arrived')) {
        const hit = [...state.ChatMessage.values()].some(
          (m) =>
            m.channelId === params[0] &&
            ['driver_arrived', 'trip_departed'].includes(String(m.type || '').toLowerCase()) &&
            String(m.senderId || '').toLowerCase() === 'system'
        );
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ '?column?': 1 }] : [] };
      }
      if (sql.includes('FROM app."AppSettings"')) {
        return { rowCount: 1, rows: [settings] };
      }
      if (sql.includes('FROM app."UserAccount" WHERE "userId"=$1')) {
        const rows = [...state.UserAccount.values()].filter((u) => u.userId === params[0]).map((u) => ({ $id: u.$id }));
        return { rowCount: rows.length, rows };
      }
      if (sql.includes('FROM app."UserAccount" WHERE phone=$1')) {
        const rows = [...state.UserAccount.values()].filter((u) => u.phone === params[0]).map((u) => ({ $id: u.$id }));
        return { rowCount: rows.length, rows };
      }
      if (sql.includes('FROM app."FinanceOperationV2" WHERE "$id"=$1')) {
        const hit = state.FinanceOperationV2.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ $id: params[0] }] : [] };
      }
      if (sql.includes('FROM app."WalletHistory" WHERE "$id"=$1')) {
        const hit = state.WalletHistory.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ '?column?': 1 }] : [] };
      }
      if (sql.includes('FROM app."ChatMessage" WHERE "$id"=$1')) {
        const hit = state.ChatMessage.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ '?column?': 1 }] : [] };
      }
      if (sql.includes('FROM app."AdminCommissionLedgerV2" WHERE "$id"=$1')) {
        const hit = state.AdminCommissionLedgerV2.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ '?column?': 1 }] : [] };
      }
      if (sql.includes('FROM app."AdminCommissionAccountV2" WHERE "$id"=$1')) {
        const hit = state.AdminCommissionAccountV2.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ $id: params[0] }] : [] };
      }
      if (sql.includes('FROM app."DispatchOffer"')) {
        return { rowCount: 0, rows: [] };
      }
      return { rowCount: 1, rows: [{ $id: params[0] }] };
    },
  };
  return { ctx: { client, em }, state };
}

test('arrival and departure lock statuses and ride stages', () => {
  for (const s of ['in_progress', 'driving', 'started', 'arrived', 'driver_arrived', 'departed']) {
    assert.equal(isLockedStatus(s), true);
  }
  for (const s of ['pending', 'accepted', 'assigned', 'active', 'frozen']) {
    assert.equal(isLockedStatus(s), false);
  }
  for (const r of ['arrived', 'driver_arrived', 'started', 'departed', 'driving', 'in_progress']) {
    assert.equal(isLockedRideStage(r), true);
  }
  assert.equal(isLockedRideStage('approaching'), false);
  assert.equal(isLockedRideStage(''), false);
});

test('arrival/departure chat events lock cancellation for BOTH Driver creator and Admin/Monitor/SuperAdmin', async () => {
  const { ctx } = makeMockCtx({
    orders: {
      o1: { status: 'accepted', creatorId: 'D1', createdBy: '09111', acceptedById: 'D2', acceptedBy: '09222', isManualTrip: false },
      o2: { status: 'in_progress', creatorId: 'D1', createdBy: '09111', acceptedById: 'D2', acceptedBy: '09222', isManualTrip: false },
    },
    users: {
      u1: { userId: 'D1', phone: '09111', role: 'Driver', balance: 5000 },
      u2: { userId: 'D2', phone: '09222', role: 'Driver', balance: 5000 },
    },
    chats: [{ channelId: 'o1', senderId: 'system', type: 'driver_arrived' }],
  });

  for (const actor of [
    { $id: 'u1', userId: 'D1', phone: '09111', role: 'Driver' },
    { $id: 'a1', userId: 'A1', phone: '09999', role: 'Admin' },
    { $id: 'm1', userId: 'M1', phone: '09888', role: 'Monitor' },
    { $id: 's1', userId: 'S1', phone: '09777', role: 'SuperAdmin' },
  ]) {
    await assert.rejects(
      () => ORDER_CANCEL_HANDLERS.STAFF_CANCEL_FINANCE_PREVIEW(ctx, actor, { orderId: 'o1' }),
      (e) => e.publicCode === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED'
    );
    await assert.rejects(
      () => ORDER_CANCEL_HANDLERS.STAFF_CANCEL_ORDER_WITH_FINANCE(ctx, actor, { orderId: 'o2', financeChoice: CANCEL_CHOICE.NO_FEE }),
      (e) => e.publicCode === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED'
    );
    await assert.rejects(
      () => ORDER_CANCEL_HANDLERS.CANCEL_ORDER(ctx, actor, { orderId: 'o1' }),
      (e) => e.publicCode === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED'
    );
  }
});

test('generic CANCEL_ORDER on accepted order requires 3-choice finance flow for creator and staff', async () => {
  const { ctx } = makeMockCtx({
    orders: { o1: { status: 'accepted', creatorId: 'D1', createdBy: '09111', acceptedById: 'D2', acceptedBy: '09222', isManualTrip: false } },
  });
  await assert.rejects(
    () => ORDER_CANCEL_HANDLERS.CANCEL_ORDER(ctx, { userId: 'D1', phone: '09111', role: 'Driver' }, { orderId: 'o1' }),
    (e) => e.publicCode === 'STAFF_CANCEL_FINANCE_REQUIRED'
  );
  await assert.rejects(
    () => ORDER_CANCEL_HANDLERS.CANCEL_ORDER(ctx, { userId: 'A1', phone: '09999', role: 'Admin' }, { orderId: 'o1' }),
    (e) => e.publicCode === 'STAFF_CANCEL_FINANCE_REQUIRED'
  );
});

test('COMPENSATE_2000 deducts 2,000 Ks from Creator and credits 2,000 Ks to Driver whether Creator or Admin cancels', async () => {
  for (const canceller of [
    { $id: 'u1', userId: 'D1', phone: '09111', role: 'Driver', name: 'CreatorDriver' },
    { $id: 'a1', userId: 'A1', phone: '09999', role: 'Admin', name: 'AdminOne' },
  ]) {
    const { ctx, state } = makeMockCtx({
      orders: {
        o1: {
          status: 'accepted',
          visibleOrderId: 'App-M009',
          creatorId: 'D1',
          createdBy: '09111',
          acceptedById: 'D2',
          acceptedBy: '09222',
          acceptedByName: 'DriverTwo',
          isManualTrip: false,
        },
      },
      users: {
        u1: { userId: 'D1', phone: '09111', role: 'Driver', balance: 500 },
        u2: { userId: 'D2', phone: '09222', role: 'Driver', balance: 4000, connectedOrderId: 'o1' },
      },
    });
    const res = await ORDER_CANCEL_HANDLERS.STAFF_CANCEL_ORDER_WITH_FINANCE(ctx, canceller, {
      orderId: 'o1',
      financeChoice: CANCEL_CHOICE.COMPENSATE_2000,
    });
    assert.equal(res.status, 'cancelled');
    assert.equal(res.choice, 'COMPENSATE_2000');
    assert.equal(res.walletDelta, 2000);
    // Creator can go negative: 500 - 2000 = -1500
    assert.equal(state.UserAccount.get('u1').balance, -1500);
    // Accepted Driver credited +2000 and connectedOrderId released
    assert.equal(state.UserAccount.get('u2').balance, 6000);
    assert.equal(state.UserAccount.get('u2').connectedOrderId, '');
    assert.equal(state.RideOrder.get('o1').status, 'cancelled');
  }
});

test('DEDUCT_COMMISSIONS checks live settings and deducts App + Admin commission from Driver wallet', async () => {
  const { ctx, state } = makeMockCtx({
    orders: {
      o1: {
        status: 'accepted',
        visibleOrderId: 'App-M010',
        creatorId: 'D1',
        createdBy: '09111',
        acceptedById: 'D2',
        acceptedBy: '09222',
        isManualTrip: false,
      },
    },
    users: {
      u1: { userId: 'D1', phone: '09111', role: 'Driver', balance: 5000 },
      u2: { userId: 'D2', phone: '09222', role: 'Driver', balance: 5000 },
    },
    settings: { appCommission: 500, adminOrderFee: 300, adminCommissionEnabled: true },
  });
  const creator = { $id: 'u1', userId: 'D1', phone: '09111', role: 'Driver' };
  const preview = await ORDER_CANCEL_HANDLERS.STAFF_CANCEL_FINANCE_PREVIEW(ctx, creator, { orderId: 'o1' });
  assert.equal(preview.appCommission, 500);
  assert.equal(preview.adminCommission, 300);
  assert.equal(preview.deductionAmount, 800);

  await assert.rejects(
    () => ORDER_CANCEL_HANDLERS.STAFF_CANCEL_ORDER_WITH_FINANCE(ctx, creator, {
      orderId: 'o1',
      financeChoice: CANCEL_CHOICE.DEDUCT_COMMISSIONS,
      expectedAppCommission: 100,
      expectedAdminCommission: 300,
    }),
    (e) => e.publicCode === 'STAFF_CANCEL_SETTINGS_CHANGED'
  );

  const res = await ORDER_CANCEL_HANDLERS.STAFF_CANCEL_ORDER_WITH_FINANCE(ctx, creator, {
    orderId: 'o1',
    financeChoice: CANCEL_CHOICE.DEDUCT_COMMISSIONS,
    expectedAppCommission: 500,
    expectedAdminCommission: 300,
  });
  assert.equal(res.walletDelta, -800);
  assert.equal(state.UserAccount.get('u1').balance, 5000);
  assert.equal(state.UserAccount.get('u2').balance, 4200);
  assert.equal(state.AdminCommissionAccountV2.get('global').balance, 300);
});

test('NO_FEE leaves both wallets unchanged and stranger cannot cancel', async () => {
  const { ctx, state } = makeMockCtx({
    orders: { o1: { status: 'accepted', creatorId: 'D1', createdBy: '09111', acceptedById: 'D2', acceptedBy: '09222', isManualTrip: false } },
    users: {
      u1: { userId: 'D1', phone: '09111', role: 'Driver', balance: 5000 },
      u2: { userId: 'D2', phone: '09222', role: 'Driver', balance: 5000 },
    },
  });
  assert.throws(
    () => requireCreatorOrStaff({ userId: 'D3', phone: '09333', role: 'Driver' }, state.RideOrder.get('o1')),
    (e) => e.publicCode === 'ORDER_CANCEL_ACCESS_DENIED'
  );
  const res = await ORDER_CANCEL_HANDLERS.STAFF_CANCEL_ORDER_WITH_FINANCE(
    ctx,
    { $id: 'u1', userId: 'D1', phone: '09111', role: 'Driver' },
    { orderId: 'o1', financeChoice: CANCEL_CHOICE.NO_FEE }
  );
  assert.equal(res.walletDelta, 0);
  assert.equal(state.UserAccount.get('u1').balance, 5000);
  assert.equal(state.UserAccount.get('u2').balance, 5000);
});

test('federation cancel_settled invokes cancelledOrigin and PENALTY nets into Transfer Settlement totals', async () => {
  const calls = [];
  const origin = new Federation({
    tenant: 'callme',
    peer: 'mingalarpar',
    adapter: {
      async cancelledOrigin(_ctx, row, cancelFinance) {
        calls.push({ id: row.id, choice: cancelFinance.choice });
        return { ...row, state: 'cancelled' };
      },
    },
  });
  let row = {
    id: 't1',
    local_role: 'origin',
    origin: 'callme',
    destination: 'mingalarpar',
    state: 'accepted',
    version: 2,
    target_sequence: 1,
    order_data: { _acceptIntent: 'intent-1' },
    creator: { id: 'D1' },
    driver: { id: 'M2' },
  };
  origin.row = async () => row;
  await origin.apply({}, 'cancel_settled', {
    transferId: 't1',
    intentId: 'intent-1',
    targetSequence: 2,
    cancelFinance: { choice: 'COMPENSATE_2000', amount: 2000 },
  });
  assert.deepEqual(calls, [{ id: 't1', choice: 'COMPENSATE_2000' }]);

  const inserted = [];
  await recordCancelPenalty(
    {
      client: {
        async query(_sql, params) {
          inserted.push(params);
          return { rowCount: 1 };
        },
      },
    },
    row,
    'App-M001',
    'App-M099'
  );
  // Origin (callme) owes Destination (mingalarpar) 2,000 Ks
  assert.equal(inserted[0][1], 'callme');
  assert.equal(inserted[0][2], 'mingalarpar');
  assert.deepEqual(
    totals([
      { kind: 'PENALTY', payer: 'callme', amount_ks: 2000 },
      { kind: 'DRIVER', payer: 'mingalarpar', amount_ks: 1000 },
    ]),
    { callmeOwes: 2000, mingalarparOwes: 1000, netPayer: 'callme', netAmount: 1000 }
  );
});

test('assertNotArrivedOrDeparted locks on distanceOver100m or transferRideStage=arrived', async () => {
  const { ctx } = makeMockCtx();
  await assert.rejects(
    () => assertNotArrivedOrDeparted(ctx, { $id: 'o1', status: 'accepted', distanceOver100m: true }),
    (e) => e.publicCode === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED'
  );
  await assert.rejects(
    () => assertNotArrivedOrDeparted(ctx, { $id: 'o2', status: 'transferred', transferRideStage: 'arrived' }),
    (e) => e.publicCode === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED'
  );
});

test('cancelPendingOffers uses FOR UPDATE SKIP LOCKED and ignores concurrent 404 delete race', async () => {
  const updated = [];
  let sawSkipLocked = false;
  const ctx = {
    client: {
      async query(sql) {
        if (sql.includes('FOR UPDATE SKIP LOCKED')) sawSkipLocked = true;
        return { rowCount: 2, rows: [{ $id: 'sdo_gone' }, { $id: 'sdo_live' }] };
      },
    },
  };
  const em = {
    schema: { has: (c) => c === 'DispatchOffer' },
    async update(col, id, patch) {
      if (id === 'sdo_gone') throw Object.assign(new Error('Document with the requested ID could not be found.'), { code: 404 });
      updated.push({ col, id, patch });
      return { $id: id, ...patch };
    },
  };
  await cancelPendingOffers(ctx, em, 'ord-race-1');
  assert.equal(sawSkipLocked, true);
  assert.deepEqual(updated, [{ col: 'DispatchOffer', id: 'sdo_live', patch: { status: 'cancelled' } }]);
});
