// End-to-end order lifecycle with the app's exact payloads, on real data, with the worker running:
//   ALLOCATE_ORDER_ID -> CREATE_ORDER (push-events dispatch + order-alerts run in the worker)
//   -> ACCEPT_ORDER -> START_ORDER -> SETTLE_TRIP -> COMPLETE_ORDER, plus a second order CANCEL_ORDER.
// Test accounts only: creator 8998 (smoke-creator) and driver 8999 (smoke-driver). Everything they
// create is deleted at the end.   docker compose -p callme-core exec -T api node scripts/smoke-orders.js
import crypto from 'node:crypto';
import { pool } from '../src/db.js';

const API = process.env.SMOKE_API || 'http://127.0.0.1:8080';
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = sha(crypto.randomBytes(8).toString('hex')), DEV = 'smoke-orders-' + Date.now();
const results = []; let failed = 0;
async function step(name, fn) {
  const t = performance.now();
  try { const d = await fn(); results.push(['OK', name, Math.round(performance.now() - t), d ?? '']); }
  catch (e) { failed++; results.push(['FAIL', name, Math.round(performance.now() - t), String(e.message).slice(0, 220)]); }
}
const post = async (path, body) => { const r = await fetch(API + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }); return { status: r.status, body: await r.json().catch(() => ({})) }; };
const bo = async (token, action, payload = {}) => {
  const r = await post(BO, { action, sessionToken: token, ...payload });
  if (!r.body.ok) throw new Error(`${action}: ${r.status} ${r.body.code} ${r.body.message}`);
  return r.body.result;
};
const order = async (id) => (await pool.query(`SELECT * FROM app."RideOrder" WHERE "$id" = $1`, [id])).rows[0];
const waitFor = async (what, fn, ms = 20000) => { const t = Date.now(); for (;;) { const v = await fn(); if (v) return v; if (Date.now() - t > ms) throw new Error('timeout waiting for ' + what); await new Promise((r) => setTimeout(r, 300)); } };

const accounts = [['smoke-creator', '0900000998', '8998', 'SMOKE CREATOR'], ['smoke-driver', '0900000999', '8999', 'SMOKE TEST']];
for (const [id, phone, uid, name] of accounts) {
  await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId","fcmToken")
    VALUES ($1,now(),now(),$2,$3,'Driver',$4,$5,100000,0,0,'',$6) ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = '', balance = 100000, "fcmToken" = EXCLUDED."fcmToken"`, [id, phone, PASS, uid, name, 'smoke-test-token-' + uid]); // dispatch only offers drivers that have a push token (a fake one: the push itself just fails)
  await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","hasCng") VALUES ($1,now(),now(),$2,$3,'SMOKE-' || $4,'Test',false) ON CONFLICT DO NOTHING`, [id + '-profile', phone, name, uid]);
  await pool.query(`UPDATE app."LegacySessionV2" SET revoked = true WHERE "accountDocumentId" = $1`, [id]);
}
const before = await pool.query(`SELECT max(id) AS id FROM jobs`).then((r) => Number(r.rows[0].id || 0)).catch(() => 0);
let creator, driver; const made = [];
await step('login creator + driver', async () => {
  creator = (await bo(undefined, 'ISSUE_SESSION', { phone: '0900000998', passcodeProof: PASS, deviceId: DEV + '-c' })).sessionToken;
  driver = (await bo(undefined, 'ISSUE_SESSION', { phone: '0900000999', passcodeProof: PASS, deviceId: DEV + '-d' })).sessionToken;
  return 'ok';
});
const settings = (await pool.query(`SELECT * FROM app."AppSettings" LIMIT 1`)).rows[0] || {};
async function createOrder(label) {
  const customId = crypto.randomUUID(), now = Date.now();
  let alloc = { displayId: '', reservationId: '' };
  if (settings.orderIdV2Enabled) alloc = await bo(creator, 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + customId });
  const data = { customId, customerPhone: '0900000997', pickupAddress: 'SMOKE ' + label, dropoffAddress: 'SMOKE B', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
    audioBase64: '', status: 'pending', createdBy: '0900000998', creatorId: '8998', creatorName: 'SMOKE CREATOR', iceOrder: false, timestamp: now, visibleOrderId: '001',
    isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 500, adminOrderCommission: 0, serviceFee: 1000, customServiceFee: 0, domeFee: 0,
    isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1, alertRequestedAt: now, alertExpiresAt: now + 60000,
    scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0, dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '',
    dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0, audioDurationMs: 0 };
  if (alloc.displayId) { data.orderDisplayIdV2 = alloc.displayId; data.orderIdSchemeVersion = 2; }
  const r = await bo(creator, 'CREATE_ORDER', { orderDocumentId: customId, operationKey: 'app-order:' + customId, orderData: data });
  made.push(customId);
  return { id: customId, displayId: r.displayId };
}
let o1, o2;
await step('CREATE_ORDER (app order, GLOBAL dispatch)', async () => { o1 = await createOrder('1'); return o1.displayId; });
await step('worker ran push-events + order-alerts for it', async () => {
  await waitFor('event jobs to be consumed', async () => (await pool.query(`SELECT count(*)::int n FROM jobs WHERE id > $1 AND payload->'doc'->>'$id' = $2`, [before, o1.id])).rows[0].n === 0);
  return 'queue drained';
});
await step('ACCEPT_ORDER (driver 8999, with acceptance GPS)', async () => {
  await new Promise((r) => setTimeout(r, Number(settings.dispatchAcceptDelayMs || 0)));
  const p = { orderId: o1.id, driverName: 'SMOKE TEST', carNo: 'SMOKE-8999', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() - 1000, acceptanceAccuracy: 15, acceptanceBearing: 0 };
  for (let i = 0; ; i++) { // smart dispatch may hold new orders briefly before anyone can accept
    try { await bo(driver, 'ACCEPT_ORDER', p); break; }
    catch (e) { if (i < 160 && /NOT_YET|WAVE|OFFER|DISPATCH|LOCK|EARLY/i.test(e.message)) /* receivers cached 60 s, wave G2 +5 s */ { await new Promise((r) => setTimeout(r, 500)); continue; } throw e; }
  }
  // Smart dispatch: the accept is a claim; the worker reveals the winner after the claim window.
  const o = await waitFor('the claim to be published', async () => { const x = await order(o1.id); return x.acceptedById === '8999' && x.status === 'accepted' ? x : null; }, 30000);
  return `claim published -> ${o.status}`;
});
let capture = {};
await step('START_ORDER', async () => { const r = await bo(driver, 'START_ORDER', { orderId: o1.id, specialPriceClientVersion: 1 }); capture = JSON.parse(r.specialPricingJson || '{}'); return (await order(o1.id)).status; });
let cost = 0;
await step('SETTLE_TRIP (app order, money)', async () => {
  const o = await order(o1.id), now = Date.now();
  const trip = { id: o1.id, driverId: '8999', driverPhone: '0900000999', driverName: 'SMOKE TEST', carNo: 'SMOKE-8999', startPoint: 'A', endPoint: 'B', startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11,
    distance: 1.25, distanceSteps100m: 12, ratePerKm: capture.ratePerKm ?? 1000, startFare: capture.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: capture.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2, timestamp: now, startTime: now - 300000, endTime: now,
    date: new Date().toISOString().slice(0, 10), routePath: [], isManualTrip: false, isAdminOrder: !!o.isAdminOrder, isDongOrder: false, dongPrice: 0, adminOrderCommission: o.adminOrderCommission ?? 0,
    appCommission: o.appCommission ?? 0, serviceFee: o.serviceFee ?? 0, customServiceFee: o.customServiceFee ?? 0, domeFee: o.domeFee ?? 0, visibleOrderId: o.orderDisplayIdV2 || o.visibleOrderId };
  // Customer total = meter + creator commission (admin orders: admin fee; driver-created: preset fee - hidden 500).
  const creatorCommission = trip.isAdminOrder ? trip.adminOrderCommission : trip.customServiceFee > 0 ? trip.customServiceFee : Math.max(0, trip.serviceFee - 500);
  trip.distanceFare = 12 * (trip.ratePerKm / 10); trip.cost = trip.startFare + trip.distanceFare + creatorCommission;
  const r = await post('/v1/fn/callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: DEV + '-d', trip });
  if (!r.body.ok) throw new Error(`${r.status} ${r.body.message}`);
  cost = r.body.cost; return `cost ${cost}`;
});
await step('COMPLETE_ORDER', async () => { await bo(driver, 'COMPLETE_ORDER', { orderId: o1.id, finalCost: cost }); const s = (await order(o1.id)).status; if (s !== 'completed') throw new Error(s); return s; });
await step('CREATE_ORDER #2 then CANCEL_ORDER by creator', async () => {
  o2 = await createOrder('2');
  await bo(creator, 'CANCEL_ORDER', { orderId: o2.id });
  const s = (await order(o2.id)).status; if (!/cancel/i.test(s)) throw new Error(s); return s;
});
await step('worker: all queued events processed', async () => {
  await waitFor('queue', async () => (await pool.query(`SELECT count(*)::int n FROM jobs WHERE id > $1`, [before])).rows[0].n === 0, 30000);
  return 'ok';
});

// cleanup (orders, trips, money rows of the two test accounts)
const del = async (sql, p) => pool.query(sql, p).then((r) => r.rowCount).catch(() => 0);
const n = await del(`DELETE FROM app."RideOrder" WHERE "$id" = ANY($1)`, [made]) + await del(`DELETE FROM app."TripRecord" WHERE "driverId" = '8999' AND "timestamp" > $1`, [Date.now() - 3600000])
  + await del(`DELETE FROM app."DispatchOffer" WHERE "orderId" = ANY($1)`, [made]) + await del(`DELETE FROM app."ChatMessage" WHERE "channelId" = ANY($1)`, [made]);
await pool.query(`UPDATE app."LegacySessionV2" SET revoked = true WHERE "accountDocumentId" IN ('smoke-creator','smoke-driver')`);
await pool.query(`UPDATE app."UserAccount" SET "fcmToken" = '' WHERE "$id" IN ('smoke-creator','smoke-driver')`);

console.log('\nORDER LIFECYCLE (real data, worker running, test accounts 8998/8999)');
for (const [s, name, ms, d] of results) console.log(`  ${s === 'OK' ? '✔' : '✘'} ${name.padEnd(48)} ${String(ms).padStart(6)} ms  ${d}`);
console.log(`  cleanup: ${n} rows`);
console.log(failed ? `\n${failed} FAILED` : '\nALL PASSED');
await pool.end();
process.exit(failed ? 1 : 0);
