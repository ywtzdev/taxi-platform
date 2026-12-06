// End-to-end smoke test of the real order lifecycle against a running scratch stack (api + worker), the
// same HTTP calls the app makes: login -> post app order -> worker fan-out -> accept -> claim published ->
// start -> settle (money) -> complete; then the database truth (order, trip, wallets, history).
// Env: TARGET (api), DATABASE_URL (scratch *_test db). Uses e2e-* test accounts, removed afterwards.
import crypto from 'node:crypto';
import { pool } from '../src/db.js';
if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) throw new Error('e2e-smoke only runs on a *_test database');
const TARGET = process.env.TARGET, BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex'), PASS = sha('e2e-' + Date.now());
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const steps = []; let failed = 0;
const check = (ok, label, detail = '') => { steps.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`); if (!ok) failed++; return ok; };
const post = async (path, body) => { const r = await fetch(TARGET + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) }; };
const bo = (token, action, extra = {}) => post(BO, { action, sessionToken: token, ...extra });
const one = async (sql, p) => (await pool.query(sql, p)).rows[0];
const users = { creator: { id: 'e2e-c', phone: '0985000001', uid: 'E2E1' }, driver: { id: 'e2e-d', phone: '0985000002', uid: 'E2E2' } };
const cleanup = async () => {
  const ids = Object.values(users).map((u) => u.uid), phones = Object.values(users).map((u) => u.phone);
  await pool.query(`DELETE FROM app."DispatchOffer" WHERE "orderId" IN (SELECT "$id" FROM app."RideOrder" WHERE "creatorId" = ANY($1))`, [ids]);
  await pool.query(`DELETE FROM app."DispatchClaim" WHERE "orderId" IN (SELECT "$id" FROM app."RideOrder" WHERE "creatorId" = ANY($1))`, [ids]);
  await pool.query(`DELETE FROM app."TripRecord" WHERE "driverId" = ANY($1)`, [ids]);
  await pool.query(`DELETE FROM app."WalletHistory" WHERE "userId" = ANY($1) OR "userId" = ANY($2)`, [ids, phones]);
  await pool.query(`DELETE FROM app."ChatMessage" WHERE "channelId" IN (SELECT "$id" FROM app."RideOrder" WHERE "creatorId" = ANY($1))`, [ids]);
  await pool.query(`DELETE FROM app."RideOrder" WHERE "creatorId" = ANY($1)`, [ids]);
  await pool.query(`DELETE FROM app."ActiveDriverLocation" WHERE phone = ANY($1)`, [phones]);
  await pool.query(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" LIKE 'e2e-%'`);
  await pool.query(`DELETE FROM app."DriverProfile" WHERE phone = ANY($1)`, [phones]);
  await pool.query(`DELETE FROM app."UserAccount" WHERE "$id" LIKE 'e2e-%'`);
};
try {
  await cleanup();
  for (const u of Object.values(users)) {
    await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId")
      VALUES ($1,now(),now(),$2,$3,'Driver',$4,'E2E '||$4,100000,0,0,'')`, [u.id, u.phone, PASS, u.uid]);
    await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","hasCng") VALUES ($1,now(),now(),$2,'E2E','E2E-1','Test',false)`, ['e2e-p-' + u.uid, u.phone]);
    await pool.query(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking") VALUES ($1,now(),now(),$2,'Driver',16.8,96.15,0,$3,false)`, ['e2e-l-' + u.uid, u.phone, Date.now()]);
    const r = await post(BO, { action: 'ISSUE_SESSION', phone: u.phone, passcodeProof: PASS, deviceId: 'e2e-' + u.uid });
    u.token = r.body?.result?.sessionToken;
    check(!!u.token, `login ${u.uid}`, r.body?.code || '');
  }
  const settings = (await pool.query(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`)).rows[0] || {};
  const before = await one(`SELECT balance FROM app."UserAccount" WHERE "$id"='e2e-d'`);
  const id = crypto.randomUUID(), now = Date.now();
  const alloc = await bo(users.creator.token, 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + id });
  check(alloc.body?.ok === true, 'allocate order number', alloc.body?.result?.displayId || alloc.body?.code);
  const data = { customId: id, customerPhone: '0900000997', pickupAddress: 'E2E pickup', dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
    audioBase64: '', audioDurationMs: 0, status: 'pending', createdBy: users.creator.phone, creatorId: users.creator.uid, creatorName: 'E2E', iceOrder: false,
    timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 500, adminOrderCommission: 0, serviceFee: 1000,
    customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
    alertRequestedAt: now, alertExpiresAt: now + 60000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0,
    dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '',
    dispatchHasClaim: false, dispatchClaimRevealAt: 0, ...(alloc.body?.result?.displayId ? { orderDisplayIdV2: alloc.body.result.displayId, orderIdSchemeVersion: 2 } : {}) };
  const created = await bo(users.creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData: data });
  check(created.body?.ok === true, 'post app order', created.body?.code || '');
  const again = await bo(users.creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData: data });
  check(again.body?.ok === true && Number((await one(`SELECT count(*) FROM app."RideOrder" WHERE "$id"=$1`, [id])).count) === 1, 'retrying the same post creates no duplicate');
  let offer = null;
  for (let k = 0; k < 60 && !offer; k++) { await sleep(250); offer = await one(`SELECT "acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, users.driver.uid]); }
  const creatorOffer = await one(`SELECT 1 x FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, users.creator.uid]);
  check(!!offer, 'worker delivered the offer to the driver'); check(!creatorOffer, 'the creator does not get their own order');
  const early = await bo(users.driver.token, 'ACCEPT_ORDER', { orderId: id, driverName: 'E2E', carNo: 'E2E-1', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() });
  check(early.body?.code === 'ACCEPT_LOCKED' || Date.now() >= Number(offer?.acceptNotBefore), 'accept before the 3 s lock is refused', early.body?.code || 'lock already over');
  await sleep(Math.max(0, Number(offer?.acceptNotBefore || 0) + 50 - Date.now()));
  const acc = await bo(users.driver.token, 'ACCEPT_ORDER', { orderId: id, driverName: 'E2E', carNo: 'E2E-1', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() });
  check(acc.body?.ok === true, 'driver accepts', acc.body?.result?.status || acc.body?.code);
  let order = null;
  for (let k = 0; k < 60; k++) { order = await one(`SELECT status,"acceptedById" FROM app."RideOrder" WHERE "$id"=$1`, [id]); if (order.status === 'accepted') break; await sleep(250); }
  check(order.status === 'accepted' && order.acceptedById === users.driver.uid, 'claim published: order accepted by the driver', `${order.status}/${order.acceptedById}`);
  const second = await bo(users.creator.token, 'ACCEPT_ORDER', { orderId: id, driverName: 'X', carNo: 'X', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() });
  check(second.body?.ok !== true, 'nobody else can accept it afterwards', second.body?.code);
  const pricing = await bo(users.driver.token, 'ORDER_START_PRICING_GET', { orderId: id });
  const st = await bo(users.driver.token, 'START_ORDER', { orderId: id });
  check(st.body?.ok === true, 'driver starts the trip', st.body?.code || '');
  const t = Date.now(), appCommission = Number(data.appCommission);
  let cap = {}; try { cap = JSON.parse((await one(`SELECT "specialPricingJson" FROM app."RideOrder" WHERE "$id"=$1`, [id])).specialPricingJson || '{}'); } catch { cap = {}; }
  const trip = { id, driverId: users.driver.uid, driverPhone: users.driver.phone, driverName: 'E2E', carNo: 'E2E-1', startPoint: 'A', endPoint: 'B',
    startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11, distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000,
    startFare: cap.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0, extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0,
    minusDemandFare: 0, minusStops: 0, locations: 2, timestamp: t, startTime: t - 300000, endTime: t, date: new Date().toISOString().slice(0, 10), routePath: [],
    isManualTrip: false, isAdminOrder: false, isDongOrder: false, dongPrice: 0, adminOrderCommission: 0, appCommission, serviceFee: data.serviceFee, customServiceFee: 0, domeFee: 0,
    visibleOrderId: alloc.body?.result?.displayId || '001' };
  // customer total = meter subtotal + the creator's commission (service fee above the 500 Ks driver share)
  trip.distanceFare = 12 * (trip.ratePerKm / 10); trip.cost = trip.startFare + trip.distanceFare + Math.max(0, data.serviceFee - 500);
  const settle = await post('/v1/fn/callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: 'e2e-' + users.driver.uid, sessionToken: users.driver.token, trip });
  check(settle.status < 400 && settle.body?.ok === true, 'trip settlement', settle.body?.message || settle.body?.code || '');
  const afterFirst = await one(`SELECT balance FROM app."UserAccount" WHERE "$id"='e2e-d'`);
  const settleAgain = await post('/v1/fn/callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: 'e2e-' + users.driver.uid, sessionToken: users.driver.token, trip });
  const done = await bo(users.driver.token, 'COMPLETE_ORDER', { orderId: id, finalCost: trip.cost });
  check(done.body?.ok === true, 'order completed', done.body?.code || '');
  const after = await one(`SELECT balance FROM app."UserAccount" WHERE "$id"='e2e-d'`);
  const trips = Number((await one(`SELECT count(*) FROM app."TripRecord" WHERE "driverId"=$1`, [users.driver.uid])).count);
  const final = await one(`SELECT status FROM app."RideOrder" WHERE "$id"=$1`, [id]);
  check(final.status === 'completed', 'database: order completed', final.status);
  check(trips === 1, 'database: exactly one trip record even though settlement was sent twice', `trips=${trips}, second settle ok=${settleAgain.body?.ok}`);
  check(before.balance > afterFirst.balance && afterFirst.balance === after.balance, 'database: driver wallet charged once (a repeated settlement does not charge again)',
    `${before.balance} -> ${afterFirst.balance} -> ${after.balance}; customer total ${settle.body?.cost}`);
  // Owner rule: the newest manual login wins; the first device is signed out automatically.
  {
    const d = users.driver, other = 'e2e-other-phone';
    const silent = await post(BO, { action: 'ISSUE_SESSION', phone: d.phone, passcodeProof: PASS, deviceId: other });
    check(silent.body?.code === 'DEVICE_MISMATCH', 'a silent session restore from another device cannot take the account', silent.body?.code || 'allowed');
    const manual = await post(BO, { action: 'ISSUE_SESSION', phone: d.phone, passcodeProof: PASS, deviceId: other, allowDeviceTakeover: true });
    check(!!manual.body?.result?.sessionToken, 'a manual login on another device always wins', manual.body?.code || '');
    const old = await bo(d.token, 'ACTIVE_TAXIS_COUNT');
    check(old.body?.ok !== true && /SESSION|DEVICE/.test(String(old.body?.code)), 'the first device is signed out automatically', old.body?.code || 'still signed in');
  }
} catch (e) { check(false, 'unexpected error', e.message); }
finally { await cleanup().catch(() => {}); await pool.end(); }
console.log(steps.join('\n'));
console.log(failed ? `E2E SMOKE: ${failed} step(s) FAILED` : `E2E SMOKE: all ${steps.length} steps passed`);
process.exit(failed ? 1 : 0);
