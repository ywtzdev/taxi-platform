// End-to-end smoke test of the Mingalarpar driver-order lifecycle against a running scratch stack
// (api + worker): login -> driver posts an app order -> Staff-first window (staff offered, drivers not yet)
// -> after 30 s the order goes Global -> accept lock -> accept -> claim published -> start -> settle ->
// complete; then the database truth. Every mutation carries an operationKey, as the app sends it.
// Env: TARGET (api), DATABASE_URL (scratch *_test db). Uses e2e-* test accounts, removed afterwards.
import crypto from 'node:crypto';
import { pool } from '../src/db.js';
import { hashProof } from '../src/credentials.js';
if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) throw new Error('e2e-smoke only runs on a *_test database');
const TARGET = process.env.TARGET, BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex'), PROOF = sha('e2e-' + Date.now());
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const op = (p) => `${p}:${Date.now()}:${crypto.randomUUID()}`;
const steps = []; let failed = 0;
const check = (ok, label, detail = '') => { steps.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  — ' + detail : ''}`); if (!ok) failed++; return ok; };
const post = async (path, body) => { const r = await fetch(TARGET + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) }; };
const bo = (token, action, extra = {}) => post(BO, { action, sessionToken: token, ...extra });
const one = async (sql, p) => (await pool.query(sql, p)).rows[0];
const users = {
  creator: { id: 'e2e-c', phone: '0984000001', uid: 'E2E1', role: 'Driver' },
  staff: { id: 'e2e-s', phone: '0984000002', uid: 'E2E2', role: 'Admin' },
  driver: { id: 'e2e-d', phone: '0984000003', uid: 'E2E3', role: 'Driver' },
};
const uids = Object.values(users).map((u) => u.uid), phones = Object.values(users).map((u) => u.phone);
const cleanup = async () => {
  const orders = `SELECT "$id" FROM app."RideOrder" WHERE "creatorId" = ANY($1)`;
  for (const t of ['DispatchOffer', 'DispatchClaim']) await pool.query(`DELETE FROM app."${t}" WHERE "orderId" IN (${orders})`, [uids]);
  await pool.query(`DELETE FROM app."ChatMessage" WHERE "channelId" IN (${orders})`, [uids]);
  await pool.query(`DELETE FROM app."TripRecord" WHERE "driverId" = ANY($1)`, [uids]);
  await pool.query(`DELETE FROM app."WalletHistory" WHERE "userId" = ANY($1)`, [uids]);
  await pool.query(`DELETE FROM app."RideOrder" WHERE "creatorId" = ANY($1)`, [uids]);
  await pool.query(`DELETE FROM app."ActiveDriverLocation" WHERE phone = ANY($1)`, [phones]);
  await pool.query(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" LIKE 'e2e-%'`);
  await pool.query(`DELETE FROM command_receipts WHERE actor_id LIKE 'e2e-%'`).catch(() => {});
  await pool.query(`DELETE FROM app."DriverProfile" WHERE phone = ANY($1)`, [phones]);
  await pool.query(`DELETE FROM app."UserAccount" WHERE "$id" LIKE 'e2e-%'`);
};
try {
  await cleanup();
  const stored = await hashProof(PROOF);
  for (const u of Object.values(users)) {
    await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"bannedUntil","currentDeviceId","vehicleClass")
      VALUES ($1,now(),now(),$2,$3,$4,$5,'E2E '||$5,100000,0,'','EV')`, [u.id, u.phone, stored, u.role, u.uid]);
    await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType") VALUES ($1,now(),now(),$2,'E2E','E2E-1','EV')`, ['e2e-p-' + u.uid, u.phone]);
    await pool.query(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking") VALUES ($1,now(),now(),$2,$3,16.8,96.15,0,$4,false)`, ['e2e-l-' + u.uid, u.phone, u.role, Date.now()]);
    const r = await post(BO, { action: 'ISSUE_SESSION', phone: u.phone, passcodeProof: PROOF, deviceId: 'e2e-' + u.uid });
    u.token = r.body?.result?.sessionToken;
    check(!!u.token, `login ${u.uid} (${u.role})`, r.body?.code || '');
  }
  // keep presence fresh during the 30 s Staff window
  const keepFresh = setInterval(() => pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated"=$1 WHERE phone = ANY($2)`, [Date.now(), phones]).catch(() => {}), 5000);
  const settings = (await pool.query(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`)).rows[0] || {};
  const before = await one(`SELECT balance FROM app."UserAccount" WHERE "$id"='e2e-d'`);
  const id = crypto.randomUUID(), now = Date.now(), createKey = 'app-order:' + id;
  const alloc = { body: {} }; // Mingalarpar: CREATE_ORDER allocates and binds the order number itself
  const data = { customId: id, customerPhone: '0900000997', pickupAddress: 'E2E pickup', dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
    audioBase64: '', audioDurationMs: 0, status: 'pending', createdBy: users.creator.phone, creatorId: users.creator.uid, creatorName: 'E2E', iceOrder: false,
    timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 300, adminOrderCommission: 0, serviceFee: 1000,
    customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
    alertRequestedAt: now, alertExpiresAt: now + 60000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0,
    dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '',
    dispatchHasClaim: false, dispatchClaimRevealAt: 0, ...(alloc.body?.result?.displayId ? { orderDisplayIdV2: alloc.body.result.displayId, orderIdSchemeVersion: 2 } : {}) };
  const created = await bo(users.creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: createKey, orderData: data });
  check(created.body?.ok === true && !!created.body?.result?.displayId, 'driver posts an app order (number allocated by the server)', created.body?.result?.displayId || created.body?.code || created.body?.message || '');
  const again = await bo(users.creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: createKey, orderData: data });
  check(again.body?.ok === true && Number((await one(`SELECT count(*) FROM app."RideOrder" WHERE "$id"=$1`, [id])).count) === 1, 'retrying the same post creates no duplicate', again.body?.code || '');
  // Mingalarpar rule: a driver's order goes Global at once (Staff-first is only for staff-created and Customer orders)
  let offer = null;
  for (let k = 0; k < 40 && !offer; k++) { await sleep(250); offer = await one(`SELECT wave,"acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, users.driver.uid]); }
  const staffToo = await one(`SELECT wave FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, users.staff.uid]);
  const own = await one(`SELECT 1 x FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, users.creator.uid]);
  check(offer?.wave === 'GLOBAL' && !!staffToo, 'driver order reaches drivers and staff at once (Global)', `${offer?.wave || 'no offer'}`);
  check(!own, 'the creator does not get their own order');
  const acc = await (async () => {
    await sleep(Math.max(0, Number(offer?.acceptNotBefore || 0) + 50 - Date.now()));
    return bo(users.driver.token, 'ACCEPT_ORDER', { orderId: id, operationKey: op('accept'), driverName: 'E2E', carNo: 'E2E-1', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() });
  })();
  check(acc.body?.ok === true, 'driver accepts', acc.body?.result?.status || acc.body?.code || acc.body?.message);
  let order = null;
  for (let k = 0; k < 80; k++) { order = await one(`SELECT status,"acceptedById" FROM app."RideOrder" WHERE "$id"=$1`, [id]); if (order.status === 'accepted') break; await sleep(250); }
  check(order.status === 'accepted' && order.acceptedById === users.driver.uid, 'claim published: order accepted by the driver', `${order.status}/${order.acceptedById}`);
  const second = await bo(users.staff.token, 'ACCEPT_ORDER', { orderId: id, operationKey: op('accept2'), driverName: 'X', carNo: 'X', acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() });
  check(second.body?.ok !== true, 'nobody else can accept it afterwards', second.body?.code);
  const st = await bo(users.driver.token, 'START_ORDER', { orderId: id, operationKey: op('start') });
  check(st.body?.ok === true, 'driver starts the trip', st.body?.code || st.body?.message || '');
  let cap = {}; try { cap = JSON.parse((await one(`SELECT "specialPricingJson" FROM app."RideOrder" WHERE "$id"=$1`, [id])).specialPricingJson || '{}'); } catch { cap = {}; }
  const t = Date.now();
  const trip = { id, driverId: users.driver.uid, driverPhone: users.driver.phone, driverName: 'E2E', carNo: 'E2E-1', startPoint: 'A', endPoint: 'B',
    startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11, distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000,
    startFare: cap.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2,
    timestamp: t, startTime: t - 300000, endTime: t, date: new Date().toISOString().slice(0, 10), routePath: [], isManualTrip: false, isAdminOrder: false,
    isDongOrder: false, dongPrice: 0, adminOrderCommission: 0, appCommission: data.appCommission, serviceFee: data.serviceFee, customServiceFee: 0, domeFee: 0,
    visibleOrderId: alloc.body?.result?.displayId || '001' };
  // Mingalarpar: the creator's commission is the full service fee
  trip.distanceFare = 12 * (trip.ratePerKm / 10); trip.cost = trip.startFare + trip.distanceFare + data.serviceFee;
  const settle = await post('/v1/fn/callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: 'e2e-' + users.driver.uid, sessionToken: users.driver.token, trip });
  check(settle.status < 400 && settle.body?.ok === true, 'trip settlement', settle.body?.message || settle.body?.code || `customer total ${settle.body?.cost}`);
  const afterFirst = await one(`SELECT balance FROM app."UserAccount" WHERE "$id"='e2e-d'`);
  const settleAgain = await post('/v1/fn/callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: 'e2e-' + users.driver.uid, sessionToken: users.driver.token, trip });
  const done = await bo(users.driver.token, 'COMPLETE_ORDER', { orderId: id, finalCost: trip.cost, operationKey: op('complete') });
  check(done.body?.ok === true, 'order completed', done.body?.code || done.body?.message || '');
  // Staff-created order: 30 s Staff-only window, then Global (owner-confirmed rule)
  const sid = crypto.randomUUID(), sNow = Date.now();
  const sdata = { ...data, customId: sid, createdBy: users.staff.phone, creatorId: users.staff.uid, isAdminOrder: true, adminOrderCommission: 500,
    timestamp: sNow, alertRequestedAt: sNow, alertExpiresAt: sNow + 60000, dispatchStartedAt: sNow };
  delete sdata.orderDisplayIdV2; delete sdata.orderIdSchemeVersion;
  const sc = await bo(users.staff.token, 'CREATE_ORDER', { orderDocumentId: sid, operationKey: 'app-order:' + sid, orderData: sdata });
  check(sc.body?.ok === true, 'staff posts an order', sc.body?.result?.displayId || sc.body?.code || sc.body?.message || '');
  let staffOffer = null;
  const staffMember = { id: 'e2e-s2', phone: '0984000004', uid: 'E2E4' };
  await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"bannedUntil","currentDeviceId","vehicleClass")
    VALUES ($1,now(),now(),$2,$3,'Monitor',$4,'E2E '||$4,100000,0,'','EV') ON CONFLICT DO NOTHING`, [staffMember.id, staffMember.phone, await hashProof(PROOF), staffMember.uid]);
  for (let k = 0; k < 40 && !staffOffer; k++) { await sleep(250); staffOffer = await one(`SELECT wave FROM app."DispatchOffer" WHERE "orderId"=$1 AND wave='STAFF'`, [sid]); }
  check(!!staffOffer, 'staff order: Staff wave first', staffOffer?.wave || 'no STAFF offer');
  await sleep(5000);
  const early = await one(`SELECT wave FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [sid, users.driver.uid]);
  check(!early, 'staff order: drivers are not offered during the 30 s window', early?.wave || '');
  let late = null;
  for (let k = 0; k < 160 && !late; k++) { await sleep(250); late = await one(`SELECT wave FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [sid, users.driver.uid]); }
  const waited = Math.round((Date.now() - sNow) / 1000);
  check(late?.wave === 'GLOBAL' && waited >= 28, 'staff order: Global after the Staff window', `${late?.wave || 'no offer'} after ${waited} s`);
  await bo(users.staff.token, 'CANCEL_ORDER', { orderId: sid, operationKey: op('cancel') });
  await pool.query(`DELETE FROM app."UserAccount" WHERE "$id"='e2e-s2'`);
  clearInterval(keepFresh);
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
    const silent = await post(BO, { action: 'ISSUE_SESSION', phone: d.phone, passcodeProof: PROOF, deviceId: other });
    check(silent.body?.code === 'DEVICE_MISMATCH', 'a silent session restore from another device cannot take the account', silent.body?.code || 'allowed');
    const manual = await post(BO, { action: 'ISSUE_SESSION', phone: d.phone, passcodeProof: PROOF, deviceId: other, allowDeviceTakeover: true });
    check(!!manual.body?.result?.sessionToken, 'a manual login on another device always wins', manual.body?.code || '');
    const old = await bo(d.token, 'ACTIVE_TAXIS_COUNT');
    check(old.body?.ok !== true && /SESSION|DEVICE/.test(String(old.body?.code)), 'the first device is signed out automatically', old.body?.code || 'still signed in');
  }
} catch (e) { check(false, 'unexpected error', e.message); }
finally { await cleanup().catch(() => {}); await pool.end(); }
console.log(steps.join('\n'));
console.log(failed ? `E2E SMOKE: ${failed} step(s) FAILED` : `E2E SMOKE: all ${steps.length} steps passed`);
process.exit(failed ? 1 : 0);
