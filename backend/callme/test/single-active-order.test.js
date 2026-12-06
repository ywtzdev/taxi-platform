// Real Postgres + Fastify HTTP integration test for single-active-order enforcement on ACCEPT_ORDER.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';

const dbPath = new URL(process.env.DATABASE_URL || 'postgres://localhost/invalid').pathname;
if (/^\/(callme|mingalarpar)$/.test(dbPath)) {
  throw new Error(`Refusing to wipe non-test database: ${dbPath}`);
}

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
let app, em, seq = 0;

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
  driverName: 'Driver One',
  carNo: '1A-1234',
  acceptanceLat: 16.8409,
  acceptanceLng: 96.1735,
  acceptanceFixAgeMs: 1000,
});

async function seedLegacyOrder(id, extra = {}) {
  seq += 1;
  const display = extra.orderDisplayIdV2 || `App-T${String(seq).padStart(3, '0')}`;
  await em.create('RideOrder', id, {
    customId: id,
    customerPhone: '09999000',
    pickupAddress: 'Test Pickup',
    dropoffAddress: 'Test Dropoff',
    mapLink: '',
    pickupMapLink: '',
    dropoffMapLink: '',
    audioBase64: '',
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
    appCommission: 500,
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
    ...extra,
  });
  return id;
}

before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-sao-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await pool.query(`ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferDirection" varchar(128) DEFAULT ''`);
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-sao-store-'));
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', {
    appCommission: 500, adminOrderFee: 300, orderIdV2Enabled: true, financeV2Enabled: true,
    perKmRate: 1000, waitingRatePerMin: 150, extraChargeStart: 6000,
  });
  await em.create('AdminCommissionAccountV2', 'global', { balance: 0, lifetimeEarned: 0, lifetimeCleared: 0, updatedAt: 0, lastLedgerAt: 0 });
  await em.create('UserAccount', 'drv1', { phone: '09111000', passcode: sha('1234'), role: 'Driver', userId: '1001', name: 'Driver One', balance: 50000, cashWallet: 0, bannedUntil: 0 });
  await em.create('UserAccount', 'drv2', { phone: '09222000', passcode: sha('1234'), role: 'Driver', userId: '1002', name: 'Driver Two', balance: 50000, cashWallet: 0, bannedUntil: 0 });
  await em.create('UserAccount', 'crt1', { phone: '09333000', passcode: sha('1234'), role: 'Driver', userId: '1003', name: 'Creator', balance: 50000, cashWallet: 0, bannedUntil: 0 });
  await em.create('UserAccount', 'adm1', { phone: '09444000', passcode: sha('1234'), role: 'Admin', userId: '1004', name: 'Admin', balance: 50000, cashWallet: 0, bannedUntil: 0 });
  await em.create('DriverProfile', 'dp1', { phone: '09111000', name: 'Driver One', carNo: '1A-1234', carType: 'Probox', hasCng: false });
  await em.create('DriverProfile', 'dp2', { phone: '09222000', name: 'Driver Two', carNo: '2B-5678', carType: 'Probox', hasCng: false });
});

after(async () => {
  await app?.close();
  await pool.end();
});

test('driver cannot accept a second order while active order is accepted or in_progress, and unlocks on completed or cancelled', async () => {
  const d1 = await login('09111000', 'dev-1');
  const d2 = await login('09222000', 'dev-2');
  const adm = await login('09444000', 'dev-adm');

  const o1 = await seedLegacyOrder('sao-ord-1', { orderDisplayIdV2: 'App-T001' });
  const o2 = await seedLegacyOrder('sao-ord-2', { orderDisplayIdV2: 'App-T002' });
  const o3 = await seedLegacyOrder('sao-ord-3', { orderDisplayIdV2: 'App-T003' });

  // 1. Driver 1 accepts o1 cleanly
  const a1 = await fn(acceptPayload(d1, o1));
  assert.equal(a1.status, 200, JSON.stringify(a1.body));

  // 2. While o1 is accepted, Driver 1 cannot accept o2
  const blockedAccepted = await fn(acceptPayload(d1, o2));
  assert.equal(blockedAccepted.status, 409, JSON.stringify(blockedAccepted.body));
  assert.equal(blockedAccepted.body.code, 'DRIVER_HAS_ACTIVE_ORDER');
  assert.equal(blockedAccepted.body.message, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');

  // 3. Another driver (Driver 2) is unaffected and CAN still accept o3
  const a3 = await fn(acceptPayload(d2, o3));
  assert.equal(a3.status, 200, JSON.stringify(a3.body));

  // 4. Driver 1 starts o1 (connectedOrderId releases, status -> in_progress) -> STILL blocked from o2!
  const st1 = await fn({ action: 'START_ORDER', sessionToken: d1, orderId: o1 });
  assert.equal(st1.status, 200, JSON.stringify(st1.body));
  const blockedInProgress = await fn(acceptPayload(d1, o2));
  assert.equal(blockedInProgress.status, 409, JSON.stringify(blockedInProgress.body));
  assert.equal(blockedInProgress.body.code, 'DRIVER_HAS_ACTIVE_ORDER');

  // 5. Completing o1 unlocks Driver 1 to accept o2
  const comp1 = await fn({ action: 'COMPLETE_ORDER', sessionToken: d1, orderId: o1, finalCost: 5000 });
  assert.equal(comp1.status, 200, JSON.stringify(comp1.body));
  const a2 = await fn(acceptPayload(d1, o2));
  assert.equal(a2.status, 200, JSON.stringify(a2.body));

  // 6. Staff cancelling o2 unlocks Driver 1 to accept o4 (while cancelling o3 unlocks Driver 2)
  await staffCancelNoFee(adm, o2);
  await staffCancelNoFee(adm, o3);

  const o4 = await seedLegacyOrder('sao-ord-4', { orderDisplayIdV2: 'App-T004' });
  const a4 = await fn(acceptPayload(d1, o4));
  assert.equal(a4.status, 200, JSON.stringify(a4.body));
  await staffCancelNoFee(adm, o4);
});

test('historical pre-cutover ghosts, unstarted scheduled bookings, settled rows, and outbound transfers do not falsely block', async () => {
  const d1 = await login('09111000', 'dev-1');
  const adm = await login('09444000', 'dev-adm');

  // Historical pre-cutover stuck order
  await pool.query(
    `INSERT INTO app."RideOrder"("$id", status, "acceptedById", "acceptedBy", "isManualTrip", "isScheduled", "$createdAt", "$updatedAt")
     VALUES ('hist-ghost-1', 'in_progress', '1001', '09111000', false, false, '2026-11-10T00:00:00Z', '2026-11-10T01:00:00Z')`
  );
  // Pre-booked future scheduled order (accepted, not started yet)
  await seedLegacyOrder('sched-future-1', { status: 'accepted', acceptedById: '1001', acceptedBy: '09111000', isScheduled: true, scheduledAt: Date.now() + 7200_000 });
  // Outbound transferred order carrying same userId even with active status
  await pool.query(
    `INSERT INTO app."RideOrder"("$id", status, "acceptedById", "acceptedBy", "transferDirection", "$createdAt", "$updatedAt")
     VALUES ('out-xfer-1', 'accepted', '1001', '09111000', 'out', NOW(), NOW())`
  );
  // Post-cutover manual order whose TripRecord already exists (settled)
  await seedLegacyOrder('man-settled-1', { status: 'in_progress', acceptedById: '1001', acceptedBy: '09111000', isManualTrip: true, timestamp: Date.now() });
  await em.create('TripRecord', 'trip-man-settled-1', { customId: 'man-settled-1', driverId: '1001', driverPhone: '09111000', cost: 7000, timestamp: Date.now() });

  const o5 = await seedLegacyOrder('sao-ord-5', { orderDisplayIdV2: 'App-T005' });
  const a5 = await fn(acceptPayload(d1, o5));
  assert.equal(a5.status, 200, JSON.stringify(a5.body));

  await staffCancelNoFee(adm, o5);
  // Once a scheduled order IS started (in_progress), it MUST block new accepts on a fresh pending order
  const o5b = await seedLegacyOrder('sao-ord-5b', { orderDisplayIdV2: 'App-T05B' });
  await em.update('RideOrder', 'sched-future-1', { status: 'in_progress' });
  const blockedStartedSched = await fn(acceptPayload(d1, o5b));
  assert.equal(blockedStartedSched.status, 409, JSON.stringify(blockedStartedSched.body));
  assert.equal(blockedStartedSched.body.code, 'DRIVER_HAS_ACTIVE_ORDER');
  await em.update('RideOrder', 'sched-future-1', { status: 'cancelled' });
  await em.update('RideOrder', o5b, { status: 'cancelled' });
});

test('unpublished DispatchClaim and live unsettled Manual trip both block a new ACCEPT_ORDER until resolved', async () => {
  const d1 = await login('09111000', 'dev-1');
  const adm = await login('09444000', 'dev-adm');

  // Active unsettled manual trip blocks app accept
  const man = await fn({
    action: 'CREATE_MANUAL_TRIP', sessionToken: d1, orderDocumentId: 'sao-man-1',
    operationKey: 'op-sao-man-1-0001', mode: 'meter', specialPriceClientVersion: 1, dongPrice: 0,
    driverName: 'Driver One', carNo: '1A-1234',
  });
  assert.equal(man.status, 200, JSON.stringify(man.body));

  const o6 = await seedLegacyOrder('sao-ord-6', { orderDisplayIdV2: 'App-T006' });
  const blockedMan = await fn(acceptPayload(d1, o6));
  assert.equal(blockedMan.status, 409, JSON.stringify(blockedMan.body));
  assert.equal(blockedMan.body.code, 'DRIVER_HAS_ACTIVE_ORDER');

  // Finishing manual trip unblocks
  const fin = await fn({ action: 'FINISH_MANUAL_TRIP', sessionToken: d1, orderId: 'sao-man-1' });
  assert.equal(fin.status, 200, JSON.stringify(fin.body));

  // Unpublished Smart Dispatch claim on o6 blocks o7
  const sd1OfferId = 'sdo_' + sha(`${o6}:1001`).slice(0, 30);
  await em.create('DispatchOffer', sd1OfferId, { orderId: o6, userId: '1001', status: 'OFFERED', acceptNotBefore: 0, offeredAt: Date.now(), wave: 'G1' });
  await em.update('RideOrder', o6, { dispatchType: 'GLOBAL', dispatchWave: 'G1' });
  const claim6 = await fn(acceptPayload(d1, o6));
  assert.equal(claim6.status, 200, JSON.stringify(claim6.body));

  const o7 = await seedLegacyOrder('sao-ord-7', { orderDisplayIdV2: 'App-T007' });
  const blockedClaim = await fn(acceptPayload(d1, o7));
  assert.equal(blockedClaim.status, 409, JSON.stringify(blockedClaim.body));
  assert.equal(blockedClaim.body.code, 'DRIVER_HAS_ACTIVE_ORDER');
  assert.equal(blockedClaim.body.message, 'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ');

  // Publish & complete o6 cleanly
  const claims = (await em.list('DispatchClaim', [])).docs.filter((c) => c.orderId === o6);
  assert.equal(claims.length, 1);
  await em.update('DispatchClaim', claims[0].$id, { published: true });
  await em.update('RideOrder', o6, { status: 'completed', acceptedById: '1001', acceptedBy: '09111000' });
  const afterClaimDone = await fn(acceptPayload(d1, o7));
  assert.equal(afterClaimDone.status, 200, JSON.stringify(afterClaimDone.body));
  await staffCancelNoFee(adm, o7);
});

test('concurrent double-accept race by same driver across two orders allows strictly ONE winner', async () => {
  const d1 = await login('09111000', 'dev-1');
  const adm = await login('09444000', 'dev-adm');
  const raceA = await seedLegacyOrder('sao-race-a', { orderDisplayIdV2: 'App-R001' });
  const raceB = await seedLegacyOrder('sao-race-b', { orderDisplayIdV2: 'App-R002' });

  const [rA, rB] = await Promise.all([fn(acceptPayload(d1, raceA)), fn(acceptPayload(d1, raceB))]);
  const statuses = [rA.status, rB.status].sort();
  assert.deepEqual(statuses, [200, 409], JSON.stringify({ rA, rB }));
  const loser = rA.status === 409 ? rA : rB;
  assert.equal(loser.body.code, 'DRIVER_HAS_ACTIVE_ORDER');

  const winnerId = rA.status === 200 ? raceA : raceB;
  await staffCancelNoFee(adm, winnerId);
});
