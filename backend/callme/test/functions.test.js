// End-to-end: the ORIGINAL business-ops + settlement code over HTTP, on Postgres, with the real
// production schema (test/fixtures/appwrite-schema). Requires DATABASE_URL (database is reset).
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
let app, em;
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';

before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-store-'));
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  em = (await import('../src/compat/registry.js')).getEmulator();
  // Same values as production AppSettings (from the export profile).
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300, orderIdV2Enabled: true, financeV2Enabled: true,
    cashWithdrawalEnabled: true, adminCommissionEnabled: true, perKmRate: 1000, waitingRatePerMin: 150, extraChargeStart: 6000,
    demandFee: 1000, highDemandRate: 1000, airportRate: 2000, busInterchangeRate: 2000, extraCargoRate: 1000, extraDropOffRate: 0,
    extraPassengerRate: 1000, petRate: 1000, riverCrossingRate: 2000, tollGateRate: 500, activeUserBoostAmount: 100,
    activeUserBoostEnabled: false, customExtraCharges: '[]', customHoursPricing: '[]' });
  await em.create('AdminCommissionAccountV2', 'global', { balance: 0, lifetimeEarned: 0, lifetimeCleared: 0, updatedAt: 0, lastLedgerAt: 0 });
  await em.create('UserAccount', 'drv1', { phone: '09111000', passcode: sha('1234'), role: 'Driver', userId: '1001', name: 'Driver One', balance: 50000, cashWallet: 0, bannedUntil: 0 });
  await em.create('DriverProfile', 'dp1', { phone: '09111000', name: 'Driver One', carNo: '1A-1234', carType: 'Probox', hasCng: false });
});
after(async () => { await app?.close(); await pool.end(); });

const fn = async (url, payload) => { const r = await app.inject({ method: 'POST', url, payload }); return { status: r.statusCode, body: r.json() }; };

test('login rules come from the original code', async () => {
  assert.equal((await fn(BO, { action: 'ISSUE_SESSION', phone: '09111000', passcodeProof: sha('0000'), deviceId: 'dev-1' })).body.code, 'AUTH_FAILED');
  const ok = await fn(BO, { action: 'ISSUE_SESSION', phone: '09111000', passcodeProof: sha('1234'), deviceId: 'dev-1' });
  assert.equal(ok.status, 200);
  assert.ok(ok.body.result.sessionToken);
  assert.equal((await fn(BO, { action: 'ISSUE_SESSION', phone: '09111000', passcodeProof: sha('1234'), deviceId: 'dev-2' })).body.code, 'DEVICE_MISMATCH');
  assert.equal((await fn(BO, { action: 'NO_SUCH_ACTION', sessionToken: ok.body.result.sessionToken })).body.code, 'ACTION_UNSUPPORTED');
});

test('manual trip: create -> settle (money) -> retry is idempotent -> finish; events queued', async () => {
  const token = (await fn(BO, { action: 'ISSUE_SESSION', phone: '09111000', passcodeProof: sha('1234'), deviceId: 'dev-1' })).body.result.sessionToken;
  const created = await fn(BO, { action: 'CREATE_MANUAL_TRIP', sessionToken: token, orderDocumentId: 'man-0001', operationKey: 'op-man-0001-abcdef',
    mode: 'meter', specialPriceClientVersion: 1, dongPrice: 0, driverName: 'Driver One', carNo: '1A-1234' });
  assert.equal(created.status, 200, JSON.stringify(created.body));
  assert.ok(created.body.result.displayId);
  const order = await em.get('RideOrder', 'man-0001');
  const now = Date.now();
  const trip = { id: 'man-0001', driverId: '1001', driverPhone: '09111000', driverName: 'Driver One', carNo: '1A-1234',
    startPoint: 'A', endPoint: 'B', startLat: 16.8, startLng: 96.1, endLat: 16.85, endLng: 96.15,
    distance: 1.25, distanceSteps100m: 12, ratePerKm: 1000, distanceFare: 1200, startFare: 7000,
    waitingSeconds: 720, waitingRatePerMinute: 150, waitingFare: 300, extraLines: [], totalExtraChargesFare: 0,
    extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2,
    timestamp: now, startTime: now - 600000, endTime: now, date: '2026-11-04', routePath: [],
    isManualTrip: true, isAdminOrder: true, isDongOrder: false, dongPrice: 0,
    adminOrderCommission: order.adminOrderCommission ?? 300, appCommission: order.appCommission ?? 500,
    serviceFee: 0, customServiceFee: 0, domeFee: 0, visibleOrderId: created.body.result.displayId };
  // The order captured its authoritative prices at creation; the meter must use exactly those (as the app does).
  const cap = JSON.parse(order.specialPricingJson || '{}');
  if (cap.version === 1) {
    trip.startFare = cap.effectiveStartFare; trip.ratePerKm = cap.ratePerKm; trip.waitingRatePerMinute = cap.waitingRatePerMinute;
    trip.distanceFare = trip.distanceSteps100m * (cap.ratePerKm / 10);
    trip.waitingFare = Math.max(0, Math.floor((trip.waitingSeconds - 600) / 60)) * cap.waitingRatePerMinute;
  }
  trip.cost = trip.startFare + trip.distanceFare + trip.waitingFare + trip.adminOrderCommission;
  const exec = async () => {
    const r = await app.inject({ method: 'POST', url: '/v1/functions/callmetaxi-trip-settlement-v1/executions',
      payload: { body: JSON.stringify({ action: 'SETTLE_TRIP', deviceId: 'dev-1', trip }), async: false } });
    assert.equal(r.statusCode, 201);
    const e = r.json();
    return { code: e.responseStatusCode, body: JSON.parse(e.responseBody) };
  };
  const before = (await em.get('UserAccount', 'drv1')).balance;
  const s1 = await exec();
  assert.equal(s1.code, 200, JSON.stringify(s1.body));
  assert.equal(s1.body.cost, trip.cost);
  const afterFirst = (await em.get('UserAccount', 'drv1')).balance;
  assert.ok(afterFirst < before, 'driver commission debited');
  const history = await em.list('WalletHistory', []);
  assert.ok(history.docs.length >= 1);
  const s2 = await exec();
  assert.equal(s2.body.duplicate, true);
  assert.equal((await em.get('UserAccount', 'drv1')).balance, afterFirst, 'retry posts no money');
  assert.equal((await em.list('TripRecord', [])).docs.length, 1);
  const fin = await fn(BO, { action: 'FINISH_MANUAL_TRIP', sessionToken: token, orderId: 'man-0001' });
  assert.equal(fin.status, 200, JSON.stringify(fin.body));
  const jobs = (await pool.query("SELECT payload->>'fn' fn, payload->>'event' ev FROM jobs WHERE kind = 'fn_event'")).rows;
  assert.ok(jobs.some((j) => j.fn === 'callmetaxi-push-events-v2' && j.ev.includes('.RideOrder.documents.man-0001.create')), 'push-events trigger queued');
  assert.ok(jobs.some((j) => j.fn === 'callmetaxi-order-alerts-v1' && j.ev.endsWith('.update')), 'order-alerts trigger queued');
});

test('event-triggered function runs from the queue (push-events), without Firebase it fails cleanly', async () => {
  const { runOneJob } = await import('../src/jobs.js');
  let n = 0; while (await runOneJob()) n++;
  assert.ok(n >= 2);
});

test('settlement: a session token, when sent, must belong to the trip driver', async () => {
  const token = (await fn(BO, { action: 'ISSUE_SESSION', phone: '09111000', passcodeProof: sha('1234'), deviceId: 'dev-1' })).body.result.sessionToken;
  const exec = async (body) => { const r = await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-trip-settlement-v1', payload: body }); return { status: r.statusCode, body: r.json() }; };
  const bad = await exec({ action: 'SETTLE_TRIP', deviceId: 'dev-1', sessionToken: token, trip: { id: 'x', driverId: '9999', driverPhone: '09999999' } });
  assert.equal(bad.status, 403);
  const anon = await exec({ action: 'SETTLE_TRIP', deviceId: 'dev-1', sessionToken: 'nope', trip: { id: 'x', driverId: '1001', driverPhone: '09111000' } });
  assert.equal(anon.status, 401);
  const own = await exec({ action: 'SETTLE_TRIP', deviceId: 'dev-1', sessionToken: token, trip: { id: 'no-such-order', driverId: '1001', driverPhone: '09111000' } });
  assert.notEqual(own.status, 401); assert.notEqual(own.status, 403); // passes the session gate, then the original rules apply
});

test('hourly scheduled maintenance runs the original handler', async () => {
  const { runFunction } = await import('../src/compat/functions.js');
  const r = await runFunction('callmetaxi-v39-business-ops-v1', { headers: { 'x-appwrite-trigger': 'schedule' } });
  assert.equal(r.status, 200, JSON.stringify(r.body));
  assert.equal(r.body.finalFreezeScheduledMaintenanceV1, true);
});
