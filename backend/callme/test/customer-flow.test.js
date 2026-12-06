// Customer order rules: demands on fixed-price trips (live total + chat notice + settlement), release -> DISTANCE.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
let app, em; const tok = {};
before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  for (const m of ['011_active_user_slots.sql', '012_customer_demand.sql']) await pool.query(fs.readFileSync(new URL(`../migrations/${m}`, import.meta.url), 'utf8'));
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-store-'));
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300 });
  for (const [id, phone, userId, role] of [['sup1', '09777000', '1007', 'SuperAdmin'], ['drv1', '09111000', '1001', 'Driver'], ['drv2', '09222000', '1002', 'Driver']]) {
    await em.create('UserAccount', id, { phone, passcode: sha('1234'), role, userId, name: 'Name ' + id, balance: 50000, cashWallet: 0, bannedUntil: 0 });
    tok[id] = (await app.inject({ method: 'POST', url: BO, payload: { action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId: 'd-' + id } })).json().result.sessionToken;
  }
});
after(async () => { await app?.close(); await pool.end(); });
const bo = async (who, action, extra = {}) => (await app.inject({ method: 'POST', url: BO, payload: { action, sessionToken: tok[who], ...extra } })).json();
const base = { customId: '', customerName: 'Cus', customerPhone: '09555000', pickupAddress: 'Hledan', dropoffAddress: '', mapLink: '', timestamp: Date.now(),
  createdBy: '09555000', creatorId: '3001', creatorName: 'Cus', customerPortalOrder: true, dispatchRevision: 1 };

test('driver adds demands to a fixed-price Customer trip: live total + chat notice; only that driver', async () => {
  await em.create('RideOrder', 'fix1', { ...base, customId: 'fix1', status: 'in_progress', isDongOrder: true, dongPrice: 10000, adminOrderCommission: 500,
    acceptedBy: '09111000', acceptedById: '1001', acceptedByName: 'Name drv1', dispatchType: 'DISTANCE' });
  let r = await bo('drv2', 'CUSTOMER_DEMAND_UPDATE', { orderId: 'fix1', demandFare: 2000 });
  assert.equal(r.code, 'NOT_ORDER_DRIVER');
  r = await bo('drv1', 'CUSTOMER_DEMAND_UPDATE', { orderId: 'fix1', demandFare: 2000, summary: 'အိတ်ကြီး x1' });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.result.total, 12500);
  assert.equal((await em.get('RideOrder', 'fix1')).customerDemandFare, 2000);
  const chat = (await pool.query(`SELECT text FROM app."ChatMessage" WHERE "channelId" = 'fix1'`)).rows.map((x) => x.text);
  assert.ok(chat.some((t) => t.includes('+2,000 Ks') && t.includes('12,500 Ks')), chat.join(' | '));
  assert.equal((await bo('drv1', 'CUSTOMER_DEMAND_UPDATE', { orderId: 'fix1', demandFare: 2000 })).result.unchanged, true);
  await em.create('RideOrder', 'meter1', { ...base, customId: 'meter1', status: 'in_progress', isDongOrder: false, acceptedBy: '09111000', acceptedById: '1001', dispatchType: 'DISTANCE' });
  assert.equal((await bo('drv1', 'CUSTOMER_DEMAND_UPDATE', { orderId: 'meter1', demandFare: 1 })).code, 'NOT_FIXED_CUSTOMER_ORDER');
});

test('released start-only Customer order is dispatched as DISTANCE around the pickup pin', async () => {
  await em.create('RideOrder', 'st1', { ...base, customId: 'st1', status: 'pending', isDongOrder: false, dispatchType: 'GLOBAL', dispatchWave: 'STAFF',
    pickupMapLink: 'https://maps.google.com/?q=16.81,96.15', customerNote: 'Hledan bus stop' });
  assert.equal((await bo('drv1', 'RELEASE_CUSTOMER_STAFF_ORDER', { orderId: 'st1' })).ok, false, 'staff only');
  const r = await bo('sup1', 'RELEASE_CUSTOMER_STAFF_ORDER', { orderId: 'st1' });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.result.dispatchWave, 'DISTANCE');
  const o = await em.get('RideOrder', 'st1');
  assert.equal(o.dispatchType, 'DISTANCE');
  assert.equal(o.dispatchCenterLat, 16.81);
  assert.equal(o.dispatchCenterLng, 96.15);
  assert.equal(o.dispatchCenterSource, 'CUSTOMER_PICKUP');
});

test('settlement: fixed price + the demands + admin commission; anything else refused', async () => {
  await em.create('Customer', 'cus1', { phone: '09555000', passcode: sha('1234'), role: 'Customer', userId: '3001', customerId: '3001', name: 'Cus', bannedUntil: 0, currentDeviceId: '' });
  const now = Date.now();
  const trip = { id: 'fix1', driverId: '1001', driverPhone: '09111000', driverName: 'Name drv1', carNo: '1A', startPoint: 'A', endPoint: 'B',
    startLat: 16.8, startLng: 96.1, endLat: 16.85, endLng: 96.15, distance: 3.2, distanceSteps100m: 32, ratePerKm: 0, distanceFare: 0, startFare: 0,
    waitingSeconds: 900, waitingRatePerMinute: 0, waitingFare: 0, extraLines: [{ name: 'အိတ်ကြီး', count: 1, unitRate: 2000, amount: 2000 }],
    totalExtraChargesFare: 2000, extraChargesMap: { 'အိတ်ကြီး': 1 }, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2,
    timestamp: now, startTime: now - 900000, endTime: now, date: '2026-11-05', routePath: [], isManualTrip: false, isAdminOrder: false, isDongOrder: true,
    dongPrice: 10000, adminOrderCommission: 500, appCommission: 0, serviceFee: 0, customServiceFee: 0, domeFee: 0, visibleOrderId: 'C-1' };
  const settle = async (t) => (await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-trip-settlement-v1', payload: { action: 'SETTLE_TRIP', deviceId: 'd-drv1', sessionToken: tok.drv1, trip: t } })).json();
  let r = await settle({ ...trip, cost: 10500 });
  assert.equal(r.ok, false, 'the demand must be charged');
  r = await settle({ ...trip, cost: 12500, waitingFare: 300 });
  assert.equal(r.ok, false, 'no waiting fare on a fixed price');
  r = await settle({ ...trip, cost: 12500 });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.cost, 12500);
});

test('staff distance order: every driver of a band at once (D1 1 km, then D2 ...), no VIP lock', async () => {
  // A throwaway Firebase credential: offers are written first; push sending just fails offline.
  const { privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048, privateKeyEncoding: { type: 'pkcs8', format: 'pem' }, publicKeyEncoding: { type: 'spki', format: 'pem' } });
  process.env.FIREBASE_SERVICE_ACCOUNT_B64 = Buffer.from(JSON.stringify({ type: 'service_account', project_id: 'test', private_key_id: 'x', private_key: privateKey,
    client_email: 'x@test.iam.gserviceaccount.com', client_id: '1', token_uri: 'https://oauth2.googleapis.com/token' })).toString('base64');
  const now = Date.now();
  // centre 16.8000,96.1500; ~0.009 deg lat = 1 km
  const drivers = [['b1', '09300001', '2001', 16.8030], ['b2', '09300002', '2002', 16.8060], ['b3', '09300003', '2003', 16.8150], ['b4', '09300004', '2004', 16.8240]];
  for (const [id, phone, userId, lat] of drivers) {
    await em.create('UserAccount', id, { phone, passcode: sha('1'), role: 'Driver', userId, name: id, balance: 50000, cashWallet: 0, bannedUntil: 0 });
    await em.create('ActiveDriverLocation', 'loc-' + id, { phone, lat, lng: 96.15, lastUpdated: now, role: 'Driver', isTracking: false });
  }
  await em.create('SystemCounters', 'mp-order-relay-distance-v1', { count: 2 }).catch(() => {}); // 2 s bands for the test
  await em.create('RideOrder', 'dist1', { ...base, customerPortalOrder: false, customId: 'dist1', status: 'pending', isDongOrder: false, dispatchType: 'DISTANCE',
    dispatchCenterLat: 16.8, dispatchCenterLng: 96.15, createdBy: '09777000', creatorId: '1007', creatorName: 'sup1', dispatchStartedAt: now });
  const { runEventJob } = await import('../src/compat/functions.js');
  const offers = async () => (await pool.query(`SELECT "userId", wave, status, "acceptNotBefore" - "offeredAt" lock FROM app."DispatchOffer" WHERE "orderId" = 'dist1' ORDER BY "userId"`)).rows;
  const step = async () => runEventJob({ fn: 'callmetaxi-push-events-v2', event: 'databases.callmetaxi.collections.RideOrder.documents.dist1.update', doc: await em.get('RideOrder', 'dist1') }, () => {});
  await step();
  let o = await offers();
  assert.deepEqual(o.filter((x) => x.status === 'OFFERED').map((x) => x.userId), ['2001', '2002'], 'both drivers within 1 km together');
  assert.ok(o.every((x) => x.wave === 'D1S' && Number(x.lock) === 0), JSON.stringify(o));
  await step(); // waits for the band time, then D2
  o = await offers();
  assert.deepEqual(o.filter((x) => x.status === 'OFFERED').map((x) => x.userId), ['2003'], JSON.stringify(o));
});

test('customer distance order: one driver at a time, nearest first', async () => {
  const now = Date.now();
  await em.create('RideOrder', 'cdist1', { ...base, customId: 'cdist1', status: 'pending', isDongOrder: true, dongPrice: 8000, dispatchType: 'DISTANCE',
    dispatchCenterLat: 16.8, dispatchCenterLng: 96.15, dispatchStartedAt: now, customerOfferTimeoutSeconds: 10 });
  const { runEventJob } = await import('../src/compat/functions.js');
  await runEventJob({ fn: 'callmetaxi-push-events-v2', event: 'databases.callmetaxi.collections.RideOrder.documents.cdist1.update', doc: await em.get('RideOrder', 'cdist1') }, () => {});
  const o = (await pool.query(`SELECT "userId", wave, status, "expiresAt" - "offeredAt" ms FROM app."DispatchOffer" WHERE "orderId" = 'cdist1' AND status = 'OFFERED'`)).rows;
  assert.equal(o.length, 1, JSON.stringify(o));
  assert.equal(o[0].userId, '2001', 'the nearest driver only');
  assert.equal(Number(o[0].ms), 10000, 'customer offer timeout');
});

test('a Customer order in Staff review is invisible to drivers (documents API)', async () => {
  await em.create('RideOrder', 'st2', { ...base, customId: 'st2', status: 'pending', isDongOrder: false, dispatchType: 'GLOBAL', dispatchWave: 'STAFF',
    pickupMapLink: 'https://maps.google.com/?q=16.81,96.15', customerNote: 'note' });
  const list = async (who) => (await app.inject({ method: 'GET', url: '/v1/databases/callmetaxi/collections/RideOrder/documents?queries[]=' + encodeURIComponent(JSON.stringify({ method: 'limit', values: [100] })),
    headers: { 'x-callme-session': tok[who] } })).json().documents.map((d) => d.$id);
  assert.ok(!(await list('drv1')).includes('st2'), 'driver must not see it');
  assert.ok((await list('sup1')).includes('st2'), 'staff sees it');
});
