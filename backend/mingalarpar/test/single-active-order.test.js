// Real Postgres + Fastify HTTP integration tests for Mingalarpar:
// - Single-active-order enforcement on ACCEPT_ORDER (including concurrent double-accept race)
// - REST ChatMessage global banner visibility (scope.js parity with policy.js)
// - DEVICE_MISMATCH & successful login rate-limit refund
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import { pool } from '../src/db.js';
import { bootstrap } from '../scripts/bootstrap.js';
import { migrate } from '../scripts/migrate.js';

assert.match(new URL(process.env.DATABASE_URL).pathname, /_test$/, 'Refuse to reset a non-test database');

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const DB = 'mingalarpartaxi';
let app, em, seq = 0;

function required(c, overrides = {}) {
  const schema = JSON.parse(fs.readFileSync(new URL(`../schema/${c}.json`, import.meta.url)));
  return Object.assign(
    Object.fromEntries(
      schema.attributes
        .filter((a) => a.required)
        .map((a) => [
          a.key,
          a.array ? [] : a.type === 'boolean' ? false : ['integer', 'bigint', 'float', 'double'].includes(a.type) ? Math.max(0, a.min || 0) : '',
        ])
    ),
    overrides
  );
}

const fn = async (payload) => {
  const r = await app.inject({ method: 'POST', url: BO, payload });
  return { status: r.statusCode, body: r.json() };
};

const login = async (phone, deviceId) => {
  const r = await fn({ action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId });
  assert.equal(r.status, 200, JSON.stringify(r.body));
  return r.body.result.sessionToken;
};

const staffCancelNoFee = async (adminToken, orderId) => {
  const prev = await fn({ action: 'STAFF_CANCEL_FINANCE_PREVIEW', sessionToken: adminToken, orderId });
  assert.equal(prev.status, 200, JSON.stringify(prev.body));
  const cancel = await fn({
    action: 'STAFF_CANCEL_ORDER_WITH_FINANCE',
    sessionToken: adminToken,
    orderId,
    operationKey: `op-cancel-${orderId}-${crypto.randomUUID().slice(0, 8)}`,
    financeChoice: 'NO_FEE',
    expectedAppCommission: Number(prev.body.result?.appCommission ?? 0),
    expectedAdminCommission: Number(prev.body.result?.adminCommission ?? 0),
  });
  assert.equal(cancel.status, 200, JSON.stringify(cancel.body));
};

const acceptPayload = (sessionToken, orderId) => ({
  action: 'ACCEPT_ORDER',
  sessionToken,
  orderId,
  operationKey: `op-accept-${orderId}-${crypto.randomUUID().slice(0, 8)}`,
  driverName: 'Driver One',
  carNo: '1A-1234',
  acceptanceLat: 16.8409,
  acceptanceLng: 96.1735,
  acceptanceFixAt: Date.now(),
  acceptanceFixAgeMs: 1000,
});

async function seedLegacyOrder(id, extra = {}) {
  seq += 1;
  const display = extra.orderDisplayIdV2 || `App-T${String(seq).padStart(3, '0')}`;
  await em.create(
    'RideOrder',
    id,
    required('RideOrder', {
      customId: id,
      customerPhone: '09999000',
      pickupAddress: 'Test Pickup',
      dropoffAddress: 'Test Dropoff',
      status: 'pending',
      createdBy: '09333000',
      creatorId: '1003',
      creatorName: 'Creator',
      acceptedBy: '',
      acceptedById: '',
      acceptedByName: '',
      carNo: '',
      iceOrder: false,
      timestamp: Date.now(),
      visibleOrderId: display,
      orderDisplayIdV2: display,
      orderIdSchemeVersion: 2,
      isManualTrip: false,
      isDongOrder: false,
      dongPrice: 0,
      isAdminOrder: false,
      appCommission: 300,
      adminOrderCommission: 0,
      serviceFee: 500,
      customServiceFee: 0,
      domeFee: 0,
      excludedDriverIds: [],
      isLocked: false,
      isScheduled: false,
      scheduledAt: 0,
      alertRevision: 1,
      alertRequestedAt: Date.now(),
      alertExpiresAt: Date.now() + 120000,
      dispatchRevision: 1,
      dispatchType: 'LEGACY',
      dispatchStartedAt: Date.now(),
      dispatchWave: '',
      dispatchHasClaim: false,
      dispatchClaimRevealAt: 0,
      requestedVehicleClass: 'FIELDER',
      ...extra,
    })
  );
  return id;
}

before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public');
  await bootstrap();
  await migrate();
  await pool.query(`ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferDirection" varchar(128) DEFAULT ''`);
  process.env.PUBLIC_API_ENABLED = 'true';
  process.env.PUSH_DELIVERY_ENABLED = 'false';
  process.env.STORAGE_DIR = '/tmp/mingalar-sao-storage';
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', required('AppSettings', {
    appCommission: 300, adminOrderFee: 500, orderIdV2Enabled: true, financeV2Enabled: true,
    perKmRate: 1000, waitingRatePerMin: 150, extraChargeStart: 7000,
    customExtraCharges: '[]', customHoursPricing: '[]',
  }));
  await em.create('AdminCommissionAccountV2', 'global', required('AdminCommissionAccountV2', { balance: 0, lifetimeEarned: 0, lifetimeCleared: 0, updatedAt: 0, lastLedgerAt: 0 }));
  await em.create('DispatchRuntimeConfig', 'dispatch', required('DispatchRuntimeConfig', { distanceWaveSeconds: 15, globalStaffSeconds: 30 }));
  for (const [id, phone, role, userId] of [
    ['drv1', '09111000', 'Driver', '1001'],
    ['drv2', '09222000', 'Driver', '1002'],
    ['crt1', '09333000', 'Driver', '1003'],
    ['adm1', '09444000', 'Admin', '1004'],
    ['cus1', '09555000', 'Customer', 'CID-001'],
  ]) {
    await em.create('UserAccount', id, required('UserAccount', {
      phone, role, userId, name: id, passcode: sha('1234'),
      balance: 50000, coinBalance: 20000, customerTripBalance: 20000,
      vehicleClass: 'FIELDER', bannedUntil: 0,
    }));
    if (role !== 'Customer') {
      await em.create('DriverProfile', `dp-${id}`, required('DriverProfile', { phone, name: id, carNo: '1A-1234', vehicleClass: 'FIELDER' }));
      await em.create('ActiveDriverLocation', `pos-${id}`, required('ActiveDriverLocation', { phone, lat: 16.8409, lng: 96.1735, lastUpdated: Date.now() }));
    }
  }
});

after(async () => {
  await app?.close();
  await pool.end();
});

test('driver cannot accept a second order while active order is accepted or in_progress, and unlocks on completed or cancelled', async () => {
  const d1 = await login('09111000', 'dev-1');
  const d2 = await login('09222000', 'dev-2');
  const adm = await login('09444000', 'dev-adm');

  const o1 = await seedLegacyOrder('msao-ord-1', { orderDisplayIdV2: 'App-T001' });
  const o2 = await seedLegacyOrder('msao-ord-2', { orderDisplayIdV2: 'App-T002' });
  const o3 = await seedLegacyOrder('msao-ord-3', { orderDisplayIdV2: 'App-T003' });

  const a1 = await fn(acceptPayload(d1, o1));
  assert.equal(a1.status, 200, JSON.stringify(a1.body));

  const blockedAccepted = await fn(acceptPayload(d1, o2));
  assert.equal(blockedAccepted.status, 409, JSON.stringify(blockedAccepted.body));
  assert.equal(blockedAccepted.body.code, 'DRIVER_HAS_ACTIVE_ORDER');
  assert.equal(blockedAccepted.body.message, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');

  // Another driver unaffected
  const a3 = await fn(acceptPayload(d2, o3));
  assert.equal(a3.status, 200, JSON.stringify(a3.body));

  // Starting o1 (in_progress) MUST STILL block o2 (old Mingalarpar unlocked on START!)
  const st1 = await fn({ action: 'START_ORDER', sessionToken: d1, orderId: o1, operationKey: `op-start-${o1}` });
  assert.equal(st1.status, 200, JSON.stringify(st1.body));
  const blockedInProgress = await fn(acceptPayload(d1, o2));
  assert.equal(blockedInProgress.status, 409, JSON.stringify(blockedInProgress.body));
  assert.equal(blockedInProgress.body.code, 'DRIVER_HAS_ACTIVE_ORDER');

  // Completing o1 unlocks o2
  const comp1 = await fn({ action: 'COMPLETE_ORDER', sessionToken: d1, orderId: o1, finalCost: 7000, operationKey: `op-comp-${o1}` });
  assert.equal(comp1.status, 200, JSON.stringify(comp1.body));
  const a2 = await fn(acceptPayload(d1, o2));
  assert.equal(a2.status, 200, JSON.stringify(a2.body));

  await staffCancelNoFee(adm, o2);
  await staffCancelNoFee(adm, o3);
});

test('concurrent double-accept race by same driver across two orders allows strictly ONE winner', async () => {
  const d1 = await login('09111000', 'dev-1');
  const adm = await login('09444000', 'dev-adm');
  const raceA = await seedLegacyOrder('msao-race-a', { orderDisplayIdV2: 'App-R001' });
  const raceB = await seedLegacyOrder('msao-race-b', { orderDisplayIdV2: 'App-R002' });

  const [rA, rB] = await Promise.all([fn(acceptPayload(d1, raceA)), fn(acceptPayload(d1, raceB))]);
  const statuses = [rA.status, rB.status].sort();
  assert.deepEqual(statuses, [200, 409], JSON.stringify({ rA, rB }));
  const loser = rA.status === 409 ? rA : rB;
  assert.equal(loser.body.code, 'DRIVER_HAS_ACTIVE_ORDER');
  assert.equal(loser.body.message, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');

  await staffCancelNoFee(adm, rA.status === 200 ? raceA : raceB);
});

test('REST ChatMessage listDocuments returns global order banners to Drivers & owning Customers while hiding Staff-only alerts', async () => {
  const d1 = await login('09111000', 'dev-1');
  const adm = await login('09444000', 'dev-adm');
  const c1 = await login('09555000', 'dev-cus1');

  const mkNoti = (id, text, extra = {}) =>
    em.create('ChatMessage', id, required('ChatMessage', {
      customId: id,
      chatCategory: 'system_notifications',
      channelId: 'global',
      senderId: 'system',
      senderName: 'System',
      senderPhone: 'Admin',
      senderRole: 'Admin',
      text,
      message: text,
      timestamp: Date.now(),
      isRead: false,
      ...extra,
    }));

  await mkNoti('bn-acc', 'ACCEPT_NOTI_V4|App-M001|1002|09222000|ord-1|09555000|16.8|96.1');
  await mkNoti('bn-frz', 'FREEZE_NOTI|App-M001|09555000');
  await mkNoti('bn-can-d1', 'CANCEL_NOTI|App-M001|Admin|09111000');
  await mkNoti('bn-can-d2', 'CANCEL_NOTI|App-M001|Admin|09222000');
  await mkNoti('bn-admin', 'ADMIN_CHAT_REQ|ord-1|App-M001|1001|drv1|Driver', { type: 'admin_connect_request' });
  await mkNoti('bn-topup', '💰 ငွေသွင်းလွှာအသစ်: ID-1001 မှ 5000 Ks');

  const listIds = async (token) => {
    const q = encodeURIComponent(JSON.stringify({ method: 'equal', attribute: 'chatCategory', values: ['system_notifications'] }));
    const r = await app.inject({
      method: 'GET',
      url: `/v1/databases/${DB}/collections/ChatMessage/documents?queries[]=${q}`,
      headers: { 'x-callme-session': token, 'x-mingalar-transport': 'explicit' },
    });
    assert.equal(r.statusCode, 200, r.body);
    return new Set(r.json().documents.map((d) => d.$id));
  };

  const d1Ids = await listIds(d1);
  assert.equal(d1Ids.has('bn-acc'), true);
  assert.equal(d1Ids.has('bn-frz'), true);
  assert.equal(d1Ids.has('bn-can-d1'), true);
  assert.equal(d1Ids.has('bn-can-d2'), false);
  assert.equal(d1Ids.has('bn-admin'), false);
  assert.equal(d1Ids.has('bn-topup'), false);

  const c1Ids = await listIds(c1);
  assert.equal(c1Ids.has('bn-acc'), true);
  assert.equal(c1Ids.has('bn-frz'), true);
  assert.equal(c1Ids.has('bn-can-d1'), false);
  assert.equal(c1Ids.has('bn-admin'), false);
  assert.equal(c1Ids.has('bn-topup'), false);

  const admIds = await listIds(adm);
  assert.equal(admIds.has('bn-admin'), true);
  assert.equal(admIds.has('bn-topup'), true);
});

test('DEVICE_MISMATCH and successful logins refund rate-limit slots without triggering 429 LOGIN_RATE_LIMITED', async () => {
  await login('09222000', 'dev-2');
  // 14 consecutive DEVICE_MISMATCH retries from another device must NOT trigger 429 (limit is 10)
  for (let i = 0; i < 14; i++) {
    const r = await fn({ action: 'ISSUE_SESSION', phone: '09222000', passcodeProof: sha('1234'), deviceId: `stale-dev-${i}` });
    assert.equal(r.status, 409, `iter ${i}: ${JSON.stringify(r.body)}`);
    assert.equal(r.body.code, 'DEVICE_MISMATCH');
  }
  // Real device can still log in cleanly without 429
  const ok = await fn({ action: 'ISSUE_SESSION', phone: '09222000', passcodeProof: sha('1234'), deviceId: 'dev-2' });
  assert.equal(ok.status, 200, JSON.stringify(ok.body));
});
