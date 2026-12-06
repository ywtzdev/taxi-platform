// Load test on the VPS with the REAL imported data and the target usage:
//   500 active drivers (realtime sockets like the app: RideOrder + ChatMessage + ActiveDriverLocation),
//   GPS writes (100 on a trip every 5 s, 400 idle every 60 s), order-board + business-ops polling,
//   20 customer orders with live tracking both ways, 50 app orders with creator location requests,
//   30 manual trips with settlement, private chat traffic.
// Only test accounts lt-* are used; everything they create is removed at the end.
// Run with the worker STOPPED (vps-step13.sh does it) so no push can reach a real phone.
//   docker compose run --rm --no-deps api node scripts/load-vps.js   (env: TARGET, SECONDS)
import crypto from 'node:crypto';
import { Worker } from 'node:worker_threads';
// Modes: (default) seed + drive + cleanup on the VPS | --seed-only / --cleanup-only on the VPS |
// --drive from another machine (a laptop): no database access, needs only the `ws` package.
const DRIVE = process.argv.includes('--drive'), SEED_ONLY = process.argv.includes('--seed-only');
const { pool } = DRIVE ? { pool: null } : await import('../src/db.js');

const TARGET = (process.env.TARGET || 'https://callme.kaitykoko.net').replace(/\/$/, '');
const METRICS = process.env.METRICS || 'http://api:8080';
const WS_TARGET = (process.env.WS_TARGET || TARGET).replace(/\/$/, '');
const METRICS_RT = process.env.METRICS_RT || 'http://realtime:8081';
const DURATION = Number(process.env.SECONDS || 300) * 1000;
// Agreed peak: 200 active, 10 simultaneous app orders, 20 manual trips, 20 customer orders.
const DRIVERS = Number(process.env.DRIVERS || 200), ON_TRIP = Math.round(DRIVERS / 5);
const CUSTOMERS = Number(process.env.CUSTOMERS || 20), APP_ORDERS = Number(process.env.APP_ORDERS || 10), MANUAL = Number(process.env.MANUAL || 20);
// Driver index ranges per role (works for any DRIVERS >= 150): customers' drivers, app-order creators,
// app-order drivers, manual-trip drivers.
const CRE = CUSTOMERS, DRV = CUSTOMERS + APP_ORDERS, MAN = CUSTOMERS + 2 * APP_ORDERS;
if (DRIVERS < MAN + MANUAL) throw new Error(`DRIVERS must be >= ${MAN + MANUAL}`);
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const DOCS = '/v1/databases/callmetaxi/collections';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = process.env.LOAD_PASS || sha('lt-' + crypto.randomBytes(6).toString('hex'));
let T0 = Date.now(); const START = new Date();
const sleep = (ms) => new Promise((r) => setTimeout(r, Math.max(0, Math.min(ms, DURATION - (Date.now() - T0))))); // never past the end
const jitter = (ms) => ms * (0.5 + Math.random());
const dPhone = (i) => '0988' + String(i).padStart(6, '0'), cPhone = (i) => '0987' + String(i).padStart(6, '0');

// ------------------------------------------------------------------ stats
const stats = new Map();
function rec(name, ms, ok) {
  let s = stats.get(name); if (!s) stats.set(name, s = { ms: [], err: 0 });
  s.ms.push(ms); if (!ok) s.err++;
}
const pct = (a, p) => a.length ? a[Math.min(a.length - 1, Math.floor(a.length * p))] : 0;
async function http(name, path, { method = 'GET', body, token } = {}) {
  const t = performance.now();
  try {
    const r = await fetch(TARGET + path, { method, headers: { 'content-type': 'application/json', ...(token ? { 'x-callme-session': token } : {}) }, body: body ? JSON.stringify(body) : undefined });
    const j = await r.json().catch(() => ({}));
    const ok = r.status < 500 && !(path === BO && j.ok === false && !['LOCATION_REQUEST_COOLDOWN', 'RIDE_GPS_INVALID'].includes(j.code));
    rec(name, performance.now() - t, ok);
    if (!ok && (stats.get(name).err <= 3)) console.log(`  ! ${name}: ${r.status} ${JSON.stringify(j).slice(0, 160)}`);
    return { status: r.status, body: j };
  } catch (e) { rec(name, performance.now() - t, false); if (stats.get(name).err <= 3) console.log(`  ! ${name}: ${e.message}`); return { status: 0, body: {} }; }
}
const bo = (name, token, action, extra = {}) => http(name, BO, { method: 'POST', body: { action, sessionToken: token, ...extra } });

// ------------------------------------------------------------------ seed
async function seed() {
  const rows = [];
  for (let i = 0; i < DRIVERS; i++) rows.push([`lt-d-${i}`, dPhone(i), `LT${i}`, 'Driver']);
  await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId")
    SELECT id, now(), now(), ph, $1, r, uid, 'LOAD ' || uid, 100000, 0, 0, '' FROM unnest($2::text[], $3::text[], $4::text[], $5::text[]) AS t(id, ph, uid, r)
    ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = '', balance = 100000`,
    [PASS, rows.map((r) => r[0]), rows.map((r) => r[1]), rows.map((r) => r[2]), rows.map((r) => r[3])]);
  await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","hasCng")
    SELECT 'lt-dp-' || i, now(), now(), '0988' || lpad(i::text, 6, '0'), 'LOAD', 'LT-' || i, 'Test', false FROM generate_series(0, $1 - 1) i ON CONFLICT DO NOTHING`, [DRIVERS]);
  await pool.query(`INSERT INTO app."Customer" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId","customerId",name,"bannedUntil","currentDeviceId")
    SELECT 'lt-c-' || i, now(), now(), '0987' || lpad(i::text, 6, '0'), $1, 'Customer', 'LTC' || i, 'LTC' || i, 'LOAD C', 0, '' FROM generate_series(0, $2 - 1) i
    ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = ''`, [PASS, CUSTOMERS]);
  await pool.query(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking")
    SELECT 'lt-loc-' || i, now(), now(), '0988' || lpad(i::text, 6, '0'), 'Driver', 16.8 + random() / 10, 96.15 + random() / 10, 0, $2::bigint, false
    FROM generate_series(0, $1 - 1) i ON CONFLICT DO NOTHING`, [DRIVERS, Date.now()]);
  const now = Date.now();
  // customer orders: customer i, accepted by driver i;  app orders: created by driver CRE+i, accepted by DRV+i
  await pool.query(`INSERT INTO app."RideOrder" ("$id","$createdAt","$updatedAt","customerPhone","pickupAddress",status,timestamp,"customerPortalOrder","creatorId","createdBy","acceptedById","acceptedBy","iceOrder","distanceOver100m","isManualTrip")
    SELECT 'lt-co-' || i, now(), now(), '0987' || lpad(i::text, 6, '0'), 'LOAD', 'accepted', $1::bigint, true, 'LTC' || i, '0987' || lpad(i::text, 6, '0'), 'LT' || i, '0988' || lpad(i::text, 6, '0'), false, false, false FROM generate_series(0, $2 - 1) i
    UNION ALL
    SELECT 'lt-ao-' || i, now(), now(), '0900000000', 'LOAD', 'accepted', $1::bigint, false, 'LT' || ($4::int + i), '0988' || lpad(($4::int + i)::text, 6, '0'), 'LT' || ($5::int + i), '0988' || lpad(($5::int + i)::text, 6, '0'), false, false, false FROM generate_series(0, $3 - 1) i
    ON CONFLICT DO NOTHING`, [now, CUSTOMERS, APP_ORDERS, CRE, DRV]);
}

async function cleanup() {
  const q = (sql, p = []) => pool.query(sql, p).then((r) => r.rowCount).catch((e) => { console.log('  cleanup:', e.message); return 0; });
  const ltUsers = `SELECT "userId" FROM app."UserAccount" WHERE "$id" LIKE 'lt-d-%'`;
  const n = {
    orders: await q(`DELETE FROM app."RideOrder" WHERE "$id" LIKE 'lt-%' OR "creatorId" IN (${ltUsers})`),
    trips: await q(`DELETE FROM app."TripRecord" WHERE "driverId" IN (${ltUsers})`),
    wallet: await q(`DELETE FROM app."WalletHistory" WHERE "userId" IN (${ltUsers})`),
    chats: await q(`DELETE FROM app."ChatMessage" WHERE "channelId" LIKE 'lt-%' OR "senderPhone" LIKE '0988%' OR "channelId" LIKE '0988%'`),
    locations: await q(`DELETE FROM app."ActiveDriverLocation" WHERE "$id" LIKE 'lt-%'`),
    sessions: await q(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" LIKE 'lt-%'`) + await q(`DELETE FROM app."CustomerSession" WHERE "accountDocumentId" LIKE 'lt-%'`),
    profiles: await q(`DELETE FROM app."DriverProfile" WHERE "$id" LIKE 'lt-%'`),
    live: await q(`DELETE FROM live_customer_points WHERE order_id LIKE 'lt-%'`) + await q(`DELETE FROM live_location_requests WHERE order_id LIKE 'lt-%'`) + await q(`DELETE FROM live_driver_capability WHERE user_id LIKE 'LT%'`),
    jobs: await q(`DELETE FROM jobs WHERE run_at >= $1`, [START]),
  };
  n.accounts = await q(`DELETE FROM app."UserAccount" WHERE "$id" LIKE 'lt-d-%'`) + await q(`DELETE FROM app."Customer" WHERE "$id" LIKE 'lt-c-%'`);
  return n;
}

// ------------------------------------------------------------------ actors
const running = () => Date.now() - T0 < DURATION;
let wsEvents = 0, wsErrors = 0; const chatLatency = []; const sentAt = new Map();

const gpsLatency = [];

async function login(phone, i, kind) {
  const r = await http('login ISSUE_SESSION', BO, { method: 'POST', body: { action: 'ISSUE_SESSION', phone, passcodeProof: PASS, deviceId: `lt-${kind}-${i}` } });
  return r.body?.result?.sessionToken;
}
async function pool20(n, fn) { const out = new Array(n); let k = 0; await Promise.all(Array.from({ length: 20 }, async () => { while (k < n) { const i = k++; out[i] = await fn(i); } })); return out; }

async function driverLoop(i, token) {
  const onTrip = i < ON_TRIP, every = onTrip ? 5000 : 60000;
  const BOARD_MS = Number(process.env.BOARD_EVERY || 300) * 1000;
  let nextGps = Date.now() + jitter(every), nextBoard = Date.now() + Math.random() * BOARD_MS, nextBo = Date.now() + jitter(30000), nextSaved = Date.now() + jitter(120000);
  const actions = ['ACTIVE_USERS', 'CAPABILITIES', 'ANNOUNCEMENT_LIST', 'DISPATCH_MY_OFFERS'];
  while (running()) {
    const now = Date.now();
    if (now >= nextGps) {
      nextGps = now + every;
      await http('docs PATCH ActiveDriverLocation', `${DOCS}/ActiveDriverLocation/documents/lt-loc-${i}`, { method: 'PATCH', token,
        body: { data: { lat: 16.8 + Math.random() / 10, lng: 96.15 + Math.random() / 10, bearing: Math.floor(Math.random() * 359), lastUpdated: now, isTracking: onTrip } } });
    }
    if (now >= nextBoard) {
      nextBoard = now + BOARD_MS;
      await http('docs list RideOrder (board)', `${DOCS}/RideOrder/documents?queries[]=${encodeURIComponent(JSON.stringify({ method: 'greaterThan', attribute: 'timestamp', values: [now - 48 * 3600000] }))}&queries[]=${encodeURIComponent(JSON.stringify({ method: 'orderDesc', attribute: 'timestamp' }))}&queries[]=${encodeURIComponent(JSON.stringify({ method: 'limit', values: [200] }))}`, { token });
    }
    if (now >= nextBo) { nextBo = now + 30000; const a = actions[Math.floor(Math.random() * actions.length)]; await bo('bo ' + a, token, a); }
    if (now >= nextSaved) { nextSaved = now + 120000; await bo('bo SAVED_LOCATION_LIST', token, 'SAVED_LOCATION_LIST'); }
    await sleep(250);
  }
}

async function customerTracking(i, ctoken, dtoken) {
  const orderId = `lt-co-${i}`;
  while (running()) {
    await bo('live CUSTOMER_LIVE_LOCATION_PUBLISH', ctoken, 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId, lat: 16.8 + Math.random() / 100, lng: 96.15, accuracy: 12, fixAt: Date.now() - 300 });
    await bo('live DRIVER_CUSTOMER_LOCATION_GET', dtoken, 'DRIVER_CUSTOMER_LOCATION_GET', { orderId });
    await sleep(jitter(5000));
  }
}
async function creatorRequests(i, creator, driver) {
  const orderId = `lt-ao-${i}`;
  await sleep(jitter(20000));
  while (running()) {
    const r = await bo('live CREATOR_DRIVER_LOCATION_REQUEST', creator, 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId, operationKey: 'lt:' + crypto.randomUUID() });
    if (r.body?.result?.requestedAt) await bo('live DRIVER_LOCATION_SNAPSHOT_PUBLISH', driver, 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId, requestedAt: r.body.result.requestedAt, lat: 16.8, lng: 96.15, accuracy: 10, fixAt: Date.now() });
    for (let k = 0; k < 4 && running(); k++) { await bo('live PRIVATE_DRIVER_LOCATION_STATE', creator, 'PRIVATE_DRIVER_LOCATION_STATE', { orderId }); await sleep(2000); }
    await sleep(jitter(60000));
  }
}
async function chatter(i, a, b, aPhone, bPhone, aId, bId) {
  const channelId = `lt-ao-${i}`;
  await sleep(jitter(10000));
  while (running()) {
    for (const [tok, ph, uid] of [[a, aPhone, aId], [b, bPhone, bId]]) {
      const id = `lt-chat-${crypto.randomBytes(6).toString('hex')}`;
      sentAt.set(id, Date.now());
      await http('docs create ChatMessage', `${DOCS}/ChatMessage/documents`, { method: 'POST', token: tok, body: { documentId: id,
        data: { customId: id, chatCategory: 'private_messages', channelId, senderId: uid, senderName: 'LOAD', senderPhone: ph, text: `load test ${id} ${Date.now()}`, message: '', timestamp: Date.now(), isRead: false, imageBase64: '', audioBase64: '', type: 'text' } } });
      await http('docs list ChatMessage (channel)', `${DOCS}/ChatMessage/documents?queries[]=${encodeURIComponent(JSON.stringify({ method: 'equal', attribute: 'channelId', values: [channelId] }))}&queries[]=${encodeURIComponent(JSON.stringify({ method: 'orderDesc', attribute: 'timestamp' }))}&queries[]=${encodeURIComponent(JSON.stringify({ method: 'limit', values: [100] }))}`, { token: tok });
      await sleep(jitter(30000));
    }
  }
}
async function manualTrips(i, token) {
  await sleep(Math.random() * Math.max(1000, DURATION - 30000));
  if (!running()) return;
  const orderId = `lt-man-${i}-${Date.now().toString(36)}`;
  const c = await bo('bo CREATE_MANUAL_TRIP', token, 'CREATE_MANUAL_TRIP', { orderDocumentId: orderId, operationKey: 'op-' + orderId + '-load', mode: 'meter', specialPriceClientVersion: 1, dongPrice: 0, driverName: 'LOAD', carNo: 'LT-' + i });
  if (!c.body?.ok) return;
  const order = (await http('docs get RideOrder (trip)', `${DOCS}/RideOrder/documents/${orderId}`, { token })).body;
  if (!order?.$id) return;
  const cap = JSON.parse(order.specialPricingJson || '{}'), now = Date.now(), uid = `LT${MAN + i}`;
  const trip = { id: orderId, driverId: uid, driverPhone: dPhone(MAN + i), driverName: 'LOAD', carNo: 'LT-' + i, startPoint: 'A', endPoint: 'B', startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11,
    distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000, startFare: cap.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2, timestamp: now, startTime: now - 300000, endTime: now,
    date: new Date().toISOString().slice(0, 10), routePath: [], isManualTrip: true, isAdminOrder: true, isDongOrder: false, dongPrice: 0, adminOrderCommission: order.adminOrderCommission ?? 0,
    appCommission: order.appCommission ?? 0, serviceFee: 0, customServiceFee: 0, domeFee: 0, visibleOrderId: c.body.result.displayId };
  trip.distanceFare = 12 * (trip.ratePerKm / 10); trip.cost = trip.startFare + trip.distanceFare + trip.adminOrderCommission;
  const t = performance.now();
  try {
    const r = await fetch(TARGET + '/v1/fn/callmetaxi-trip-settlement-v1', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ action: 'SETTLE_TRIP', deviceId: `lt-d-${MAN + i}`, sessionToken: token, trip }) });
    const j = await r.json().catch(() => ({})); rec('settle SETTLE_TRIP', performance.now() - t, r.ok && j.ok);
    if (!(r.ok && j.ok) && stats.get('settle SETTLE_TRIP').err <= 3) console.log('  ! settle', r.status, JSON.stringify(j).slice(0, 160));
  } catch (e) { rec('settle SETTLE_TRIP', performance.now() - t, false); }
  await bo('bo FINISH_MANUAL_TRIP', token, 'FINISH_MANUAL_TRIP', { orderId });
}

// Real order flow: a creator posts a GLOBAL app order, the worker fans it out (DispatchOffer rows), then
// RACERS drivers press Accept at the same moment after the 3 s lock. Exactly one may win.
const ORDER_EVERY = Number(process.env.ORDER_EVERY || 20) * 1000, RACERS = Number(process.env.RACERS || 10);
const race = { orders: 0, winners: [], offersSeen: [] };
async function orderRace(dTok) {
  const settings = (await pool.query(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`).catch(() => ({ rows: [] }))).rows[0] || {};
  await sleep(jitter(ORDER_EVERY));
  while (running()) {
    if (DURATION - (Date.now() - T0) < 15000) break; // sleep() is cut at the end of the run; no race can finish in time
    const c = CRE + Math.floor(Math.random() * APP_ORDERS), creator = dTok[c];
    const id = crypto.randomUUID(), now = Date.now();
    const alloc = await bo('bo ALLOCATE_ORDER_ID', creator, 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + id });
    const data = { customId: id, customerPhone: '0900000997', pickupAddress: 'LOAD', dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
      audioBase64: '', audioDurationMs: 0, status: 'pending', createdBy: dPhone(c), creatorId: `LT${c}`, creatorName: 'LOAD', iceOrder: false,
      timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 500, adminOrderCommission: 0, serviceFee: 1000,
      customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
      alertRequestedAt: now, alertExpiresAt: now + 60000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0,
      dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '',
      dispatchHasClaim: false, dispatchClaimRevealAt: 0 };
    if (alloc.body?.result?.displayId) { data.orderDisplayIdV2 = alloc.body.result.displayId; data.orderIdSchemeVersion = 2; }
    const created = await bo('bo CREATE_ORDER', creator, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData: data });
    if (created.body?.ok) {
      race.orders++;
      // wait for the worker fan-out, then measure how many drivers got an offer
      let offers = 0; const tFan = performance.now();
      for (let k = 0; k < 40 && running(); k++) { offers = Number((await pool.query('SELECT count(*) FROM app."DispatchOffer" WHERE "orderId"=$1', [id])).rows[0].count); if (offers >= DRIVERS - 1) break; await sleep(250); }
      rec('dispatch fan-out (all offers written)', performance.now() - tFan, offers > 0); race.offersSeen.push(offers);
      // press Accept the moment the 3 s accept lock of the offers ends
      const pool10 = new Set(); while (pool10.size < RACERS) { const d = MAN + MANUAL + Math.floor(Math.random() * (DRIVERS - MAN - MANUAL)); if (d !== c) pool10.add(d); }
      // press Accept when every racer's own offer exists and its accept lock has ended
      let lock = 0;
      for (let k = 0; k < 60 && running(); k++) {
        const r = (await pool.query('SELECT count(*)::int n, max("acceptNotBefore") t FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId" = ANY($2)', [id, [...pool10].map((d) => `LT${d}`)])).rows[0];
        if (r.n === RACERS) { lock = Number(r.t); break; } await sleep(250);
      }
      await sleep(Math.max(0, (lock || now + 3000) + 50 - Date.now()));
      const fix = Date.now();
      const results = await Promise.all([...pool10].map((d) => bo('bo ACCEPT_ORDER (race)', dTok[d], 'ACCEPT_ORDER', { orderId: id, driverName: 'LOAD', carNo: 'LT-' + d,
        acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: fix })));
      race.winners.push(results.filter((r) => r.body?.ok === true).length);
      if (race.winners.at(-1) !== 1) {
        const st = (await pool.query(`SELECT o.status, o."dispatchHasClaim", o."acceptedById", (SELECT count(*) FROM app."DispatchClaim" c WHERE c."orderId"=o."$id") claims,
          (SELECT count(*) FROM app."DispatchOffer" f WHERE f."orderId"=o."$id" AND f."userId" = ANY($2)) racer_offers FROM app."RideOrder" o WHERE o."$id"=$1`, [id, [...pool10].map((d) => `LT${d}`)])).rows[0];
        console.log(`  ! race without single winner: codes=${results.map((r) => r.body?.code || r.status).join(',')} lockAt=${lock} pressedAt=${fix} state=${JSON.stringify(st)}`);
      }
      await bo('bo CANCEL_ORDER', creator, 'CANCEL_ORDER', { orderId: id });
    }
    await sleep(jitter(ORDER_EVERY));
  }
}
// ------------------------------------------------------------------ main
if (process.argv.includes('--cleanup-only')) { console.log('cleanup:', JSON.stringify(await cleanup())); await pool.end(); process.exit(0); }
if (SEED_ONLY) { await cleanup(); await seed(); console.log(`seeded ${DRIVERS} drivers, ${CUSTOMERS} customers, ${CUSTOMERS} customer orders, ${APP_ORDERS} app orders`); await pool.end(); process.exit(0); }
let cleaned = DRIVE; // a remote driver cannot reach the database; the VPS cleans up
const finish = async (code) => { if (!cleaned) { cleaned = true; console.log('\ncleanup:', JSON.stringify(await cleanup())); } await pool?.end().catch(() => {}); process.exit(code); };
process.on('uncaughtException', (e) => { console.log('load generator error:', e.message); finish(2); });
process.on('unhandledRejection', (e) => { console.log('load generator error:', e?.message || e); });
console.log(`LOAD TEST -> ${TARGET} | ${DRIVERS} drivers (${ON_TRIP} on trip), ${CUSTOMERS} customer orders, ${APP_ORDERS} app orders, ${MANUAL} manual trips | ${DURATION / 1000} s`);
if (!DRIVE) {
  await cleanup();
  await seed();
  await fetch(METRICS + '/internal/metrics/reset', { method: 'POST' }).catch(() => {});
}
const tL = performance.now();
const dTok = await pool20(DRIVERS, (i) => login(dPhone(i), i, 'd'));
const cTok = await pool20(CUSTOMERS, (i) => login(cPhone(i), i, 'c'));
console.log(`logins: ${dTok.filter(Boolean).length}/${DRIVERS} drivers, ${cTok.filter(Boolean).length}/${CUSTOMERS} customers in ${Math.round(performance.now() - tL)} ms`);
const tS = performance.now();
const WS_THREADS = Number(process.env.WS_THREADS || 3);
const wsWorkers = [];
for (let w = 0; w < WS_THREADS; w++) {
  const share = dTok.filter((_, i) => i % WS_THREADS === w);
  const worker = new Worker(new URL('./load-ws-worker.js', import.meta.url), { workerData: { tokens: share, wsTarget: WS_TARGET } });
  wsWorkers.push(new Promise((res) => worker.once('message', (m) => res({ worker, ...m }))));
}
const wsReady = await Promise.all(wsWorkers);
for (const r of wsReady) for (const ms of r.connect) rec('ws connect', ms, true);
console.log(`realtime sockets: ${wsReady.reduce((a, r) => a + r.open, 0)}/${DRIVERS} in ${Math.round(performance.now() - tS)} ms (${WS_THREADS} receiver threads)`);

T0 = Date.now(); // measured phase starts after logins + sockets
const usage = [], rtUsage = [];
const sampler = DRIVE ? null : setInterval(async () => {
  try { const m = await (await fetch(METRICS + '/internal/metrics')).json(); usage.push({ ...m.process, lag: m.eventLoopLagMs }); } catch { /* ignore */ }
  try { const m = await (await fetch(METRICS_RT + '/internal/metrics')).json(); rtUsage.push({ ...m.process, lag: m.eventLoopLagMs, sockets: m.realtime?.sockets }); } catch { /* ignore */ }
}, 10000);
let profile = null, rtProfile = null;
if (!DRIVE) setTimeout(async () => { try { rtProfile = (await (await fetch(METRICS_RT + '/internal/profile?seconds=30')).json()).top; } catch (e) { rtProfile = ['profile failed: ' + e.message]; } }, Math.min(90000, DURATION / 3));
if (!DRIVE) setTimeout(async () => { try { profile = (await (await fetch(METRICS + '/internal/profile?seconds=30')).json()).top; } catch (e) { profile = ['profile failed: ' + e.message]; } }, Math.min(90000, DURATION / 3));
const tasks = [];
dTok.forEach((t, i) => t && tasks.push(driverLoop(i, t)));
for (let i = 0; i < CUSTOMERS; i++) if (cTok[i] && dTok[i]) tasks.push(customerTracking(i, cTok[i], dTok[i]));
for (let i = 0; i < APP_ORDERS; i++) if (dTok[CRE + i] && dTok[DRV + i]) {
  tasks.push(creatorRequests(i, dTok[CRE + i], dTok[DRV + i]));
  tasks.push(chatter(i, dTok[CRE + i], dTok[DRV + i], dPhone(CRE + i), dPhone(DRV + i), `LT${CRE + i}`, `LT${DRV + i}`));
}
for (let i = 0; i < MANUAL; i++) if (dTok[MAN + i]) tasks.push(manualTrips(i, dTok[MAN + i]));
if (!DRIVE && ORDER_EVERY > 0) tasks.push(orderRace(dTok));
const progress = setInterval(() => console.log(`  t+${Math.round((Date.now() - T0) / 1000)}s requests ${[...stats.values()].reduce((a, s) => a + s.ms.length, 0)} ws events ${wsEvents}`), 60000);
await Promise.all(tasks);
clearInterval(progress); clearInterval(sampler);
const wsDone = await Promise.all(wsReady.map((r) => new Promise((res) => { r.worker.once('message', res); r.worker.postMessage('stop'); })));
wsEvents = wsDone.reduce((a, d) => a + d.events, 0); wsErrors = wsDone.reduce((a, d) => a + d.errors, 0);
for (const d of wsDone) { gpsLatency.push(...d.gps); chatLatency.push(...d.chat); }
for (const r of wsReady) r.worker.terminate();

const secs = (Date.now() - T0) / 1000;
let total = 0, errs = 0;
console.log(`\nRESULTS (client side, via ${TARGET}, ${Math.round(secs)} s)`);
console.log('  ' + 'operation'.padEnd(40) + 'count'.padStart(7) + '  p50'.padStart(7) + '  p95'.padStart(7) + '  p99'.padStart(7) + '  max'.padStart(7) + '  errors');
for (const [name, s] of [...stats.entries()].sort()) {
  s.ms.sort((a, b) => a - b); total += s.ms.length; errs += s.err;
  console.log('  ' + name.padEnd(40) + String(s.ms.length).padStart(7) + [0.5, 0.95, 0.99].map((p) => String(Math.round(pct(s.ms, p))).padStart(7)).join('') + String(Math.round(s.ms.at(-1) || 0)).padStart(7) + '  ' + s.err);
}
chatLatency.sort((a, b) => a - b);
if (race.orders) {
  const bad = race.winners.filter((w) => w !== 1).length;
  console.log(`  ORDER RACE: ${race.orders} orders, ${RACERS} simultaneous accepts each -> exactly one winner in ${race.winners.length - bad}/${race.winners.length}` +
    ` (winners per order: ${[...new Set(race.winners)].join(',')}); offers written per order: min ${Math.min(...race.offersSeen)} max ${Math.max(...race.offersSeen)} of ${DRIVERS - 1}`);
}
console.log(`  total ${total} requests (${(total / secs).toFixed(1)}/s), errors ${errs} (${(100 * errs / Math.max(1, total)).toFixed(2)}%)`);
gpsLatency.sort((a, b) => a - b);
const expected = Math.round(((DRIVERS - ON_TRIP) / 60 + ON_TRIP / 5) * DRIVERS * secs);
console.log(`  realtime GPS: write -> other drivers' sockets p50 ${pct(gpsLatency, 0.5)} ms, p95 ${pct(gpsLatency, 0.95)} ms, p99 ${pct(gpsLatency, 0.99)} ms (sampled)`);
console.log(`  realtime: ${wsEvents} events delivered (${(wsEvents / secs).toFixed(0)}/s, GPS alone expected ~${Math.round(expected / secs)}/s), socket errors ${wsErrors}, chat write->all sockets p50 ${pct(chatLatency, 0.5)} ms p95 ${pct(chatLatency, 0.95)} ms`);
if (!DRIVE) try {
  const m = await (await fetch(METRICS + '/internal/metrics')).json();
  console.log('\nSERVER SIDE (api process, time inside the server)');
  console.log('  ' + 'operation'.padEnd(52) + 'count'.padStart(7) + '    p50    p95    p99    max');
  for (const [k, v] of Object.entries(m.actions).sort()) console.log('  ' + k.slice(0, 52).padEnd(52) + String(v.count).padStart(7) + [v.p50, v.p95, v.p99, v.max].map((x) => String(Math.round(x)).padStart(7)).join(''));
  const worst = Object.entries(m.actions).filter(([k]) => !k.includes('ISSUE_SESSION')).sort((a, b) => b[1].p95 - a[1].p95);
  const under = worst.filter(([, v]) => v.p95 <= 200).length;
  console.log(`  => server p95 <= 200 ms for ${under}/${worst.length} operations; worst: ${worst.slice(0, 3).map(([k, v]) => `${k.replace('v39-business-ops:', '')} ${Math.round(v.p95)} ms`).join(', ')}`);
  console.log(`  event loop lag (whole run): p50 ${m.eventLoopLagMs.p50} ms, p99 ${m.eventLoopLagMs.p99} ms, max ${m.eventLoopLagMs.max} ms`);
  const cpu = usage.map((u) => u.cpuPercentSinceLast).filter(Number.isFinite), wait = usage.map((u) => u.pool?.waiting ?? 0);
  console.log(`  api process CPU (100% = 1 core): avg ${(cpu.reduce((a, b) => a + b, 0) / Math.max(1, cpu.length)).toFixed(0)}%, max ${Math.max(0, ...cpu).toFixed(0)}% | rss max ${Math.max(0, ...usage.map((u) => u.rssMiB))} MiB | DB pool waiting max ${Math.max(0, ...wait)}`);
  const rc = rtUsage.map((u) => u.cpuPercentSinceLast).filter(Number.isFinite);
  if (rc.length) console.log(`  realtime process CPU: avg ${(rc.reduce((a, b) => a + b, 0) / rc.length).toFixed(0)}%, max ${Math.max(...rc).toFixed(0)}% | rss max ${Math.max(...rtUsage.map((u) => u.rssMiB))} MiB | event loop p99 max ${Math.max(...rtUsage.map((u) => u.lag?.p99 || 0))} ms | sockets ${Math.max(...rtUsage.map((u) => u.sockets || 0))}`);
  console.log('\nCPU PROFILE of the api process (30 s, self time):');
  for (const l of (profile || ['(not taken)']).slice(0, 15)) console.log('  ' + l);
  console.log('\nCPU PROFILE of the realtime process (30 s, self time):');
  for (const l of (rtProfile || ['(not taken)']).slice(0, 15)) console.log('  ' + l);
} catch (e) { console.log('server metrics unavailable', e.message); }
await finish(errs / Math.max(1, total) > 0.01 ? 1 : 0);
