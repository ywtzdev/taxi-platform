// Real Postgres + Fastify HTTP integration test for Call Me Creator Repeat restoring declined drivers.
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
const sd1OfferId = (orderId, userId) => `sdo_${sha(`${orderId}:${userId}`).slice(0, 30)}`;
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
let app, em, seq = 0;

const fn = async (payload) => {
  const r = await app.inject({ method: 'POST', url: BO, payload });
  return { status: r.statusCode, body: r.json() };
};

const login = async (phone, deviceId) => {
  const r = await fn({ action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId, allowDeviceTakeover: true });
  assert.equal(r.status, 200, JSON.stringify(r.body));
  return r.body.result.sessionToken;
};

async function seedPendingOrder(id, extra = {}) {
  seq += 1;
  const display = extra.orderDisplayIdV2 || `App-R${String(seq).padStart(3, '0')}`;
  const past = Date.now() - 180_000; // 3 minutes ago so 2-minute repeat cooldown is already satisfied
  await em.create('RideOrder', id, {
    customId: id,
    customerPhone: '09999000',
    pickupAddress: 'Repeat Test Pickup',
    dropoffAddress: 'Repeat Test Dropoff',
    mapLink: '',
    pickupLat: 16.8409,
    pickupLng: 96.1735,
    status: 'pending',
    createdBy: '09333000',
    creatorId: '1003',
    creatorName: 'Creator',
    acceptedBy: '',
    acceptedById: '',
    acceptedByName: '',
    carNo: '',
    timestamp: past,
    iceOrder: false,
    isDongOrder: false,
    dongPrice: 0,
    isManualTrip: false,
    audioBase64: '',
    customerName: 'Passenger',
    customerNote: '',
    appCommission: 0,
    adminOrderCommission: 0,
    visibleOrderId: display,
    orderDisplayIdV2: display,
    serviceFee: 0,
    customServiceFee: 0,
    domeFee: 0,
    isAdminOrder: false,
    excludedDriverIds: [],
    isLocked: false,
    isScheduled: false,
    scheduledAt: 0,
    alertRevision: 1,
    alertRequestedAt: past,
    alertExpiresAt: past + 120_000,
    scheduledReminderSentAt: 0,
    dispatchRevision: 1,
    dispatchType: 'LEGACY',
    dispatchWave: '',
    dispatchStartedAt: past,
    dispatchHasClaim: false,
    dispatchClaimRevealAt: 0,
    ...extra,
  });
}

before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-rep-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await pool.query(`ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferDirection" varchar(128) DEFAULT ''`);
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-rep-store-'));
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

test('GLOBAL order: driver declines -> Creator repeats -> declined driver is restored and can accept, while creator-excluded driver stays excluded', async () => {
  const creatorToken = await login('09333000', 'dev-creator');
  const driverToken = await login('09111000', 'dev-driver-1');

  const orderId = 'repeat-global-order-1';
  const creatorBlockedPhone = '09222000';
  const past = Date.now() - 180_000;
  await seedPendingOrder(orderId, {
    dispatchRevision: 1,
    dispatchType: 'GLOBAL',
    dispatchWave: 'GLOBAL',
    dispatchStartedAt: past,
    excludedDriverIds: [creatorBlockedPhone],
  });
  await em.create('DispatchOffer', sd1OfferId(orderId, '1001'), {
    orderId,
    userId: '1001',
    wave: 'GLOBAL',
    status: 'OFFERED',
    offeredAt: past,
    acceptNotBefore: past,
    revealNotBefore: past,
    audioDurationMs: 0,
    isVip: false,
  });

  // 1) Driver 1001 declines the order
  const declined = await fn({ action: 'DECLINE_ORDER_FOR_DRIVER', sessionToken: driverToken, orderId });
  assert.equal(declined.status, 200, JSON.stringify(declined.body));
  const afterDecline = await em.get('RideOrder', orderId);
  assert.ok(afterDecline.excludedDriverIds.includes('09111000'));
  assert.ok(afterDecline.excludedDriverIds.includes('1001'));
  assert.ok(afterDecline.excludedDriverIds.includes(creatorBlockedPhone));

  // While declined (before Repeat), Driver 1001 cannot accept
  const blockedAccept = await fn({
    action: 'ACCEPT_ORDER',
    sessionToken: driverToken,
    orderId,
    driverName: 'Driver One',
    carNo: '1A-1234',
    acceptanceLat: 16.8409,
    acceptanceLng: 96.1735,
    acceptanceFixAgeMs: 1000,
  });
  assert.equal(blockedAccept.status, 403, JSON.stringify(blockedAccept.body));
  assert.equal(blockedAccept.body.code, 'DISPATCH_EXCLUDED');

  // 2) Creator repeats the order (RE_ALERT_ORDER)
  const repeated = await fn({ action: 'RE_ALERT_ORDER', sessionToken: creatorToken, orderId });
  assert.equal(repeated.status, 200, JSON.stringify(repeated.body));
  assert.equal(repeated.body.result.alertRevision, 2);

  const afterRepeat = await em.get('RideOrder', orderId);
  assert.equal(afterRepeat.excludedDriverIds.includes('09111000'), false, 'Declined driver phone must be removed on Repeat');
  assert.equal(afterRepeat.excludedDriverIds.includes('1001'), false, 'Declined driver userId must be removed on Repeat');
  assert.equal(afterRepeat.excludedDriverIds.includes(creatorBlockedPhone), true, 'Creator-excluded driver must remain excluded');

  // 3) Driver 1001 can now accept the repeated order!
  const accepted = await fn({
    action: 'ACCEPT_ORDER',
    sessionToken: driverToken,
    orderId,
    driverName: 'Driver One',
    carNo: '1A-1234',
    acceptanceLat: 16.8409,
    acceptanceLng: 96.1735,
    acceptanceFixAgeMs: 1000,
  });
  assert.equal(accepted.status, 200, JSON.stringify(accepted.body));
});

test('DISTANCE sequential order: driver declines D1S offer -> Creator repeats -> DispatchOffer reopens to GLOBAL OFFERED and driver can accept', async () => {
  const creatorToken = await login('09333000', 'dev-creator-2');
  const driver2Token = await login('09222000', 'dev-driver-2');

  const orderId = 'repeat-distance-order-1';
  const past = Date.now() - 180_000;
  await seedPendingOrder(orderId, {
    dispatchRevision: 1,
    dispatchType: 'DISTANCE',
    dispatchWave: 'D1S',
    dispatchStartedAt: past,
    customerPortalOrder: true,
    excludedDriverIds: [],
  });
  const distOfferId = sd1OfferId(orderId, '1002');
  await em.create('DispatchOffer', distOfferId, {
    orderId,
    userId: '1002',
    wave: 'D1S',
    status: 'OFFERED',
    offeredAt: past,
    acceptNotBefore: past,
    revealNotBefore: past,
    audioDurationMs: 0,
    isVip: false,
  });

  // 1) Driver 1002 declines sequential offer -> DispatchOffer becomes DECLINED
  const declined = await fn({ action: 'DECLINE_ORDER_FOR_DRIVER', sessionToken: driver2Token, orderId });
  assert.equal(declined.status, 200, JSON.stringify(declined.body));
  const declinedOffer = await em.get('DispatchOffer', distOfferId);
  assert.equal(declinedOffer.status, 'DECLINED');

  // 2) Creator repeats -> offer reopens to GLOBAL OFFERED & order becomes GLOBAL & driver removed from excludedDriverIds
  const repeated = await fn({ action: 'RE_ALERT_ORDER', sessionToken: creatorToken, orderId });
  assert.equal(repeated.status, 200, JSON.stringify(repeated.body));
  assert.equal(repeated.body.result.alertRevision, 2);

  const reopenedOffer = await em.get('DispatchOffer', distOfferId);
  assert.equal(reopenedOffer.status, 'OFFERED');
  assert.equal(reopenedOffer.wave, 'GLOBAL');
  const afterRepeat = await em.get('RideOrder', orderId);
  assert.equal(afterRepeat.dispatchWave, 'GLOBAL');
  assert.equal(afterRepeat.excludedDriverIds.length, 0);

  // 3) Driver 1002 can now see the offer in DISPATCH_MY_OFFERS and accept the repeated order!
  const myOffers = await fn({ action: 'DISPATCH_MY_OFFERS', sessionToken: driver2Token, orderIds: [orderId] });
  assert.equal(myOffers.status, 200, JSON.stringify(myOffers.body));
  assert.equal(myOffers.body.result.offers.length, 1);
  assert.equal(myOffers.body.result.offers[0].wave, 'GLOBAL');

  const accepted = await fn({
    action: 'ACCEPT_ORDER',
    sessionToken: driver2Token,
    orderId,
    driverName: 'Driver Two',
    carNo: '2B-5678',
    acceptanceLat: 16.8409,
    acceptanceLng: 96.1735,
    acceptanceFixAgeMs: 1000,
  });
  assert.equal(accepted.status, 200, JSON.stringify(accepted.body));
});
