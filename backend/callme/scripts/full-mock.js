// FULL MOCK TEST (owner's scenario) — ISOLATED scratch stack only (tools/loadtest.sh <n> <s> "" full).
//   200 drivers online for the whole test (login, realtime socket, GPS like the app, board/action polling).
//   Then AT THE SAME MOMENT, each through to the end of the trip:
//     30 app orders     : post -> worker dispatch -> accept (after the lock) -> start -> settle -> complete
//     50 manual trips   : create -> settle -> finish
//     20 customer orders: quote -> book -> the offered nearby driver accepts -> start -> settle -> complete
//   Drivers stay online until every flow has finished. Prints per-flow results, latencies, DB truth.
// Test identities fm-* / 0900777xxx / 0900778xxx only. Refuses any database that is not *_test.
// Env: COMPANY=callme|mingalarpar, TARGET, WS_TARGET, METRICS, DATABASE_URL. Same file in both companies.
import crypto from 'node:crypto';
import httpMod from 'node:http';
import { Worker } from 'node:worker_threads';
import { pool } from '../src/db.js';
import { hashProof } from '../src/credentials.js';

if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) throw new Error('full-mock only runs on a *_test database');
const COMPANY = process.env.COMPANY === 'mingalarpar' ? 'mingalarpar' : 'callme';
const MP = COMPANY === 'mingalarpar', DBID = MP ? 'mingalarpartaxi' : 'callmetaxi';
const TARGET = (process.env.TARGET || 'http://lt-api:8080').replace(/\/$/, ''), WS_TARGET = (process.env.WS_TARGET || TARGET).replace(/\/$/, '');
const METRICS = process.env.METRICS || TARGET;
const N = { drivers: Number(process.env.DRIVERS || 200), app: Number(process.env.APP_ORDERS || 30), manual: Number(process.env.MANUAL || 50), customers: Number(process.env.CUSTOMERS || 20) };
const FCM_CAPTURE = process.env.FCM_CAPTURE === '1';
const CHAT_MSGS = process.env.CHAT_MSGS === '1';
const APP_AUDIO = process.env.APP_AUDIO !== '0';
const AUDIO_BYTES = (() => {
  const b = crypto.randomBytes(48 * 1024);
  Buffer.from([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x4d, 0x34, 0x41, 0x20, 0x00, 0x00, 0x00, 0x00, 0x4d, 0x34, 0x41, 0x20, 0x6d, 0x70, 0x34, 0x32]).copy(b, 0);
  return b;
})();
const AUDIO_LISTENERS = Number(process.env.AUDIO_LISTENERS || 3);
// driver index ranges: app creators | manual drivers | app acceptors | customer-order pool (rest, near the pickups)
const R = { creators: [0, N.app], manual: [N.app, N.app + N.manual], appAcc: [N.app + N.manual, 2 * N.app + N.manual] };
R.pool = [R.appAcc[1], N.drivers];
if (R.pool[1] - R.pool[0] < N.customers * 2) throw new Error('not enough drivers for the customer pool');
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1', SETTLE = '/v1/fn/callmetaxi-trip-settlement-v1', DOCS = `/v1/databases/${DBID}/collections`;
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = sha('fm-' + crypto.randomBytes(8).toString('hex'));
const sleep = (ms) => new Promise((r) => setTimeout(r, Math.max(0, ms)));
const op = (p) => `${p}:${crypto.randomUUID()}`;
const dPhone = (i) => '0900777' + String(i).padStart(3, '0'), cPhone = (i) => '0900778' + String(i).padStart(3, '0');
const PICK = { lat: 16.8053, lng: 96.1561 };
const CLASS = 'EV';

// ------------------------------------------------------------------ stats
const stats = new Map(), phaseStats = { steady: new Map(), rush: new Map() }, notes = [];
let phase = 'boot';
const recMap = (m, name, ms, ok) => { let s = m.get(name); if (!s) m.set(name, s = { ms: [], err: 0 }); s.ms.push(ms); if (!ok) s.err++; };
const rec = (name, ms, ok) => { recMap(stats, name, ms, ok); if (phaseStats[phase]) recMap(phaseStats[phase], name, ms, ok); };
const pct = (a, p) => (a.length ? a[Math.min(a.length - 1, Math.floor(a.length * p))] : 0);
async function http(name, path, { method = 'GET', body, token } = {}) {
  const t = performance.now();
  try {
    const r = await fetch(TARGET + path, { method, headers: { 'content-type': 'application/json', ...(token ? { 'x-callme-session': token } : {}) }, body: body ? JSON.stringify(body) : undefined });
    const j = await r.json().catch(() => ({}));
    const ok = r.status < 500 && !(j && j.ok === false && !['ACCEPT_LOCKED', 'LOCATION_REQUEST_COOLDOWN'].includes(j.code));
    rec(name, performance.now() - t, ok);
    if (!ok && stats.get(name).err <= 5) console.log(`  ! ${name}: ${r.status} ${JSON.stringify(j).slice(0, 220)}`);
    return { status: r.status, body: j };
  } catch (e) { rec(name, performance.now() - t, false); if (stats.get(name).err <= 5) console.log(`  ! ${name}: ${e.message}`); return { status: 0, body: {} }; }
}
async function uploadAudio(token, fileId) {
  const t = performance.now();
  try {
    const form = new FormData();
    form.append('fileId', fileId);
    form.append('file', new Blob([AUDIO_BYTES], { type: 'audio/mp4' }), `${fileId}.m4a`);
    const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files`, { method: 'POST', headers: { 'x-callme-session': token }, body: form });
    const j = await r.json().catch(() => ({}));
    const ok = r.status >= 200 && r.status < 300 && Boolean(j.$id);
    rec('storage POST audio (48KB)', performance.now() - t, ok);
    if (!ok && stats.get('storage POST audio (48KB)').err <= 5) console.log(`  ! storage POST audio: ${r.status} ${JSON.stringify(j).slice(0, 220)}`);
    return { ok, status: r.status, body: j, url: ok ? `${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(j.$id)}/view?project=${MP ? 'mingalarpar' : 'callme'}` : '' };
  } catch (e) {
    rec('storage POST audio (48KB)', performance.now() - t, false);
    if (stats.get('storage POST audio (48KB)').err <= 5) console.log(`  ! storage POST audio: ${e.message}`);
    return { ok: false, status: 0, body: {}, url: '' };
  }
}
async function downloadAudio(token, fileId) {
  const t = performance.now();
  try {
    const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(fileId)}/view`, { headers: { 'x-callme-session': token } });
    const buf = await r.arrayBuffer();
    const ok = r.status === 200 && buf.byteLength === AUDIO_BYTES.length;
    rec('storage GET audio (48KB)', performance.now() - t, ok);
    if (!ok && stats.get('storage GET audio (48KB)').err <= 5) console.log(`  ! storage GET audio: ${r.status} bytes=${buf.byteLength}`);
    return ok;
  } catch (e) {
    rec('storage GET audio (48KB)', performance.now() - t, false);
    if (stats.get('storage GET audio (48KB)').err <= 5) console.log(`  ! storage GET audio: ${e.message}`);
    return false;
  }
}
// The app sends its session as a header too (Mingalarpar rate-limits header-less requests per IP as anonymous).
const bo = (token, action, extra = {}) => http('bo ' + action, BO, { method: 'POST', token, body: { action, sessionToken: token, operationKey: op(action), ...extra } });
const one = async (sql, p) => (await pool.query(sql, p)).rows[0];
const cols = async (t) => new Set((await pool.query(`SELECT column_name FROM information_schema.columns WHERE table_schema='app' AND table_name=$1`, [t])).rows.map((r) => r.column_name));
async function insert(table, row) {
  const have = await cols(table), keys = Object.keys(row).filter((k) => k !== "$id" && have.has(k));
  await pool.query(`INSERT INTO app."${table}" ("$id","$createdAt","$updatedAt",${keys.map((k) => `"${k}"`).join(',')}) VALUES ($1,now(),now(),${keys.map((_, i) => '$' + (i + 2)).join(',')}) ON CONFLICT ("$id") DO NOTHING`,
    [row.$id, ...keys.map((k) => row[k])]);
}

// ------------------------------------------------------------------ optional FCM capture sink (exact Android popup/noti gate checks)
const fcm = {
  total: 0,
  suppressed: 0,
  suppressedSamples: [],
  actions: new Map(),
  syncByOrder: new Map(),       // orderId -> Map<userId, { ts, problems, wave, action }>
  acceptedByOrder: new Map(),   // orderId -> Map<userId, { ts, ownerPhone, creatorPhone }>
  unavailByOrder: new Map(),    // orderId -> Set<userId>
  walletByUser: new Map(),      // userId -> count
  staffOrders: new Set(),
  chatTotal: 0,
  chatBell: 0,
  chatAdminEsc: 0,
};
let fcmServer = null;

function checkAndroidPopupGate(d, ts, isSequentialCustomer) {
  const problems = [];
  if (!['SYNC_ORDER', 'NEW_ORDER', 'ORDER_NEW'].includes(d.action)) problems.push(`action=${d.action}`);
  if (d.orderSnapshot !== '1') problems.push('orderSnapshot!=1');
  if (!String(d.displayOrderId || '').trim()) problems.push('blank displayOrderId');
  const status = String(d.orderStatus || '').toLowerCase();
  if (!['pending', 'available', 'active', 'new'].includes(status)) problems.push(`status=${status}`);
  if (d.orderFrozen === '1') problems.push('orderFrozen=1');
  const exp = Number(d.orderAlertExpiresAt || 0);
  if (!Number.isFinite(exp) || exp <= 0) problems.push('missing orderAlertExpiresAt');
  else if (exp <= ts) problems.push(`expired orderAlertExpiresAt (${exp - ts}ms)`);
  if (d.dispatchRevision !== '1') problems.push(`dispatchRevision=${d.dispatchRevision || 'MISSING'}`);
  if (!Number(d.offerAcceptNotBefore || 0)) problems.push('missing offerAcceptNotBefore');
  if (isSequentialCustomer && String(d.dispatchWave || '').toUpperCase() === 'D1S') {
    const offerExp = Number(d.offerExpiresAt || 0);
    if (!Number.isFinite(offerExp) || offerExp <= ts) problems.push(`missing/expired offerExpiresAt (${d.offerExpiresAt || 'MISSING'})`);
  }
  return problems;
}

if (FCM_CAPTURE) {
  fcmServer = httpMod.createServer((req, res) => {
    if (req.method === 'POST' && req.url === '/fcm') {
      let raw = '';
      req.on('data', (chunk) => { raw += chunk; });
      req.on('end', () => {
        try {
          const evt = JSON.parse(raw);
          if (evt.kind === 'suppressed') {
            fcm.suppressed++;
            if (fcm.suppressedSamples.length < 10) fcm.suppressedSamples.push({ token: evt.token, action: evt.data?.action, orderId: evt.data?.orderId });
          } else if (evt.kind === 'delivered' && evt.message) {
            const ts = evt.ts || Date.now();
            const d = evt.message.data || {};
            const act = String(d.action || d.type || 'UNKNOWN').trim();
            const uid = String(d.recipientUserId || '');
            const oid = String(d.orderId || '');
            fcm.total++;
            fcm.actions.set(act, (fcm.actions.get(act) || 0) + 1);
            if (uid === 'FMS0' && oid) fcm.staffOrders.add(oid);
            if (['SYNC_ORDER', 'NEW_ORDER', 'ORDER_NEW'].includes(act) && oid && uid) {
              let m = fcm.syncByOrder.get(oid);
              if (!m) fcm.syncByOrder.set(oid, m = new Map());
              const isSeq = d.customerPortalOrder === '1' || d.customerPortalOrder === 'true' || String(d.dispatchWave || '').toUpperCase().endsWith('S');
              if (!m.has(uid)) m.set(uid, { ts, wave: d.dispatchWave || '', action: act, problems: checkAndroidPopupGate(d, ts, isSeq) });
            } else if (act === 'ORDER_ACCEPTED' && oid && uid) {
              let m = fcm.acceptedByOrder.get(oid);
              if (!m) fcm.acceptedByOrder.set(oid, m = new Map());
              if (!m.has(uid)) m.set(uid, { ts, ownerPhone: String(d.ownerPhone || ''), creatorPhone: String(d.creatorPhone || '') });
            } else if (['ORDER_UNAVAILABLE', 'ORDER_CANCELLED', 'ORDER_CANCELED', 'ORDER_FROZEN'].includes(act) && oid && uid) {
              let s = fcm.unavailByOrder.get(oid);
              if (!s) fcm.unavailByOrder.set(oid, s = new Set());
              s.add(uid);
            } else if (act === 'WALLET_EVENT' && uid) {
              fcm.walletByUser.set(uid, (fcm.walletByUser.get(uid) || 0) + 1);
            } else if (act === 'CHAT_MESSAGE') {
              fcm.chatTotal++;
              const ctype = String(d.chatMessageType || '').trim().toLowerCase();
              if (ctype === 'chat_bell') fcm.chatBell++;
              else if (ctype === 'admin_connect_request') fcm.chatAdminEsc++;
            }
          }
        } catch { /* ignore malformed */ }
        res.writeHead(200, { 'content-type': 'application/json' });
        res.end('{"ok":true}');
      });
      return;
    }
    res.writeHead(404);
    res.end();
  });
  fcmServer.keepAliveTimeout = 60000;
  fcmServer.maxRequestsPerSocket = 0;
  await new Promise((resolve) => fcmServer.listen(9099, '0.0.0.0', resolve));
}

// ------------------------------------------------------------------ seed
async function seed() {
  if (FCM_CAPTURE) {
    // Isolate capture sink strictly to mock actors inside disposable *_test DB
    await pool.query(`UPDATE app."UserAccount" SET "fcmToken"='' WHERE "$id" NOT LIKE 'fm-%'`).catch(() => {});
    if (!MP) await pool.query(`UPDATE app."Customer" SET "fcmToken"='' WHERE "$id" NOT LIKE 'fm-%'`).catch(() => {});
  }
  const stored = await hashProof(PASS);
  const near = (i) => i >= R.pool[0] ? { lat: PICK.lat + (Math.random() - 0.5) / 100, lng: PICK.lng + (Math.random() - 0.5) / 100 } : { lat: 16.95 + Math.random() / 20, lng: 96.3 + Math.random() / 20 };
  for (let i = 0; i < N.drivers; i++) {
    const p = near(i);
    await insert('UserAccount', { $id: `fm-d-${i}`, phone: dPhone(i), passcode: stored, role: 'Driver', userId: `FM${i}`, name: `MOCK ${i}`, balance: 200000, cashWallet: 0, bannedUntil: 0, currentDeviceId: '', vehicleClass: CLASS, firstLogin: false, fcmToken: '' });
    await insert('DriverProfile', { $id: `fm-p-${i}`, phone: dPhone(i), name: `MOCK ${i}`, carNo: `FM-${i}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insert('ActiveDriverLocation', { $id: `fm-l-${i}`, phone: dPhone(i), role: 'Driver', lat: p.lat, lng: p.lng, bearing: 0, lastUpdated: Date.now(), isTracking: false });
  }
  await insert('UserAccount', { $id: 'fm-s-0', phone: '0900779000', passcode: stored, role: 'Admin', userId: 'FMS0', name: 'MOCK STAFF', balance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '', vehicleClass: CLASS, firstLogin: false, fcmToken: '' });
  for (let i = 0; i < N.customers; i++) {
    const c = { $id: `fm-c-${i}`, phone: cPhone(i), passcode: stored, role: 'Customer', userId: `FMC${i}`, customerId: `FMC${i}`, name: `MOCK C${i}`, bannedUntil: 0, currentDeviceId: '',
      walletBalance: 50000, customerTripBalance: 50000, firstLogin: false, fcmToken: '' };
    if (MP) await insert('UserAccount', { ...c, balance: 0, vehicleClass: '' }); else await insert('Customer', c);
  }
}

// ------------------------------------------------------------------ online drivers
let online = true;
const login = async (phone, dev) => (await http('login ISSUE_SESSION', BO, { method: 'POST', body: { action: 'ISSUE_SESSION', phone, passcodeProof: PASS, deviceId: dev } })).body?.result?.sessionToken;
async function pool20(n, fn) { const out = new Array(n); let k = 0; await Promise.all(Array.from({ length: 20 }, async () => { while (k < n) { const i = k++; out[i] = await fn(i); } })); return out; }
async function driverLoop(i, token) {
  let nextGps = Date.now() + Math.random() * 10000, nextBoard = Date.now() + Math.random() * 60000, nextBo = Date.now() + Math.random() * 30000;
  const acts = ['ACTIVE_USERS', 'DISPATCH_MY_OFFERS', 'ANNOUNCEMENT_LIST'];
  while (online) {
    const now = Date.now();
    if (now >= nextGps) { // app: every ~10 s while online
      nextGps = now + 10000;
      const base = i >= R.pool[0] ? PICK : { lat: 16.95, lng: 96.3 };
      await http('docs PATCH ActiveDriverLocation', `${DOCS}/ActiveDriverLocation/documents/fm-l-${i}`, { method: 'PATCH', token,
        body: { data: { lat: base.lat + (Math.random() - 0.5) / 100, lng: base.lng + (Math.random() - 0.5) / 100, bearing: Math.floor(Math.random() * 359), lastUpdated: now } } });
    }
    if (now >= nextBoard) {
      nextBoard = now + 60000;
      const q = [{ method: 'greaterThan', attribute: 'timestamp', values: [now - 48 * 3600000] }, { method: 'orderDesc', attribute: 'timestamp' }, { method: 'limit', values: [200] }];
      await http('docs list RideOrder (board)', `${DOCS}/RideOrder/documents?${q.map((x) => 'queries[]=' + encodeURIComponent(JSON.stringify(x))).join('&')}`, { token });
    }
    if (now >= nextBo) { nextBo = now + 30000; const a = acts[Math.floor(Math.random() * acts.length)]; await bo(token, a); }
    await sleep(250);
  }
}

// ------------------------------------------------------------------ flows
const flows = { app: [], manual: [], customer: [] };
const settle = async (token, uid, trip) => http('settle SETTLE_TRIP', SETTLE, { method: 'POST', token, body: { action: 'SETTLE_TRIP', deviceId: `fm-d-${uid}`, sessionToken: token, trip } });
function tripFor(id, uid, extra, cap) {
  const t = Date.now();
  const trip = { id, driverId: `FM${uid}`, driverPhone: dPhone(uid), driverName: `MOCK ${uid}`, carNo: `FM-${uid}`, startPoint: 'A', endPoint: 'B', startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11,
    distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000, startFare: cap.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2, timestamp: t, startTime: t - 300000, endTime: t,
    date: new Date().toISOString().slice(0, 10), routePath: [], isDongOrder: false, dongPrice: 0, serviceFee: 0, customServiceFee: 0, domeFee: 0, ...extra };
  trip.distanceFare = 12 * (trip.ratePerKm / 10);
  return trip;
}
const pricing = async (id) => { try { return JSON.parse((await one(`SELECT "specialPricingJson" FROM app."RideOrder" WHERE "$id"=$1`, [id]))?.specialPricingJson || '{}'); } catch { return {}; } };
async function waitStatus(id, want, ms = 30000) {
  const end = Date.now() + ms;
  for (;;) { const o = await one(`SELECT status FROM app."RideOrder" WHERE "$id"=$1`, [id]); if (o?.status === want || Date.now() > end) return o?.status; await sleep(250); }
}
async function acceptWhenAllowed(token, id, uid, customer) {
  if (customer && MP) await bo(token, 'CUSTOMER_OFFER_AUDIO_COMPLETE', { orderId: id });
  for (let k = 0; k < 80; k++) {
    const r = await bo(token, 'ACCEPT_ORDER', { orderId: id, driverName: `MOCK ${uid}`, carNo: `FM-${uid}`, acceptanceLat: PICK.lat, acceptanceLng: PICK.lng, acceptanceFixAt: Date.now() });
    if (r.body?.ok) return r;
    if (r.body?.code !== 'ACCEPT_LOCKED') return r;
    await sleep(250);
  }
  return { body: { code: 'ACCEPT_LOCK_TIMEOUT' } };
}
async function sendChatMsg(token, { channelId, senderId, senderPhone, senderRole, text }) {
  const docId = `fm-msg-${crypto.randomUUID().slice(0, 18)}`;
  return http('docs POST ChatMessage', `${DOCS}/ChatMessage/documents`, {
    method: 'POST', token,
    body: {
      documentId: docId,
      data: {
        customId: docId, chatCategory: 'private_messages', channelId,
        senderId, senderName: senderId, senderPhone, senderRole,
        text, message: text, timestamp: Date.now(), isRead: false,
        imageBase64: '', audioBase64: '', type: 'text',
      },
    },
  });
}
async function finishRide(token, id, uid, extra) {
  if (!MP) await bo(token, 'ORDER_START_PRICING_GET', { orderId: id }); // Call Me only
  const st = await bo(token, 'START_ORDER', { orderId: id });
  if (!st.body?.ok) return 'start: ' + (st.body?.code || st.status);
  const order = await one(`SELECT "appCommission","adminOrderCommission","serviceFee","visibleOrderId","orderDisplayIdV2","customerPortalOrder" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
  const trip = tripFor(id, uid, { isManualTrip: false, isAdminOrder: false, adminOrderCommission: Number(order.adminOrderCommission || 0), appCommission: Number(order.appCommission || 0),
    serviceFee: Number(order.serviceFee || 0), visibleOrderId: order.orderDisplayIdV2 || order.visibleOrderId || '', ...extra }, await pricing(id));
  trip.cost = trip.startFare + trip.distanceFare + (order.customerPortalOrder ? trip.adminOrderCommission : MP ? trip.serviceFee : Math.max(0, trip.serviceFee - 500));
  const s = await settle(token, uid, trip);
  if (!s.body?.ok) return 'settle: ' + (s.body?.code || s.body?.message || s.status);
  // Mingalarpar completes a customer order inside the trip settlement itself.
  if (!(MP && order.customerPortalOrder)) {
    const done = await bo(token, 'COMPLETE_ORDER', { orderId: id, finalCost: trip.cost });
    if (!done.body?.ok) return 'complete: ' + (done.body?.code || done.status);
  }
  return (await waitStatus(id, 'completed', 10000)) === 'completed' ? 'ok' : 'not completed';
}
async function appOrder(i, dTok) {
  const t0 = Date.now(), cr = R.creators[0] + i, acc = R.appAcc[0] + i, id = crypto.randomUUID();
  const res = { id, cr, acc, t0, step: 'post', ms: {} };
  try {
    let audioUrl = '', audioFileId = '';
    if (APP_AUDIO) {
      audioFileId = 'fm-aud-' + id.replace(/-/g, '').slice(0, 16);
      const up = await uploadAudio(dTok[cr], audioFileId);
      if (!up.ok) return Object.assign(res, { error: `audio upload: HTTP ${up.status} ${up.body?.type || up.body?.code || up.body?.message || ''}`.trim() });
      audioUrl = up.url;
      res.ms.audioUp = Date.now() - t0;
    }
    let display;
    if (!MP) { const a = await bo(dTok[cr], 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + id }); display = a.body?.result?.displayId; }
    const now = Date.now(), settings = await one(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`) || {};
    const data = { customId: id, customerPhone: '0900000997', pickupAddress: `MOCK pickup ${i}`, dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '', audioBase64: audioUrl, audioDurationMs: APP_AUDIO ? 5000 : 0,
      status: 'pending', createdBy: dPhone(cr), creatorId: `FM${cr}`, creatorName: `MOCK ${cr}`, iceOrder: false, timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0,
      appCommission: settings.appCommission ?? 300, adminOrderCommission: 0, serviceFee: 1000, customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false,
      isScheduled: false, scheduledAt: 0, alertRevision: 1, alertRequestedAt: now, alertExpiresAt: now + 120000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL',
      dispatchCenterLat: 0, dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '', dispatchHasClaim: false,
      dispatchClaimRevealAt: 0, requestedVehicleClass: CLASS, ...(display ? { orderDisplayIdV2: display, orderIdSchemeVersion: 2 } : {}) };
    const c = await bo(dTok[cr], 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData: data });
    if (!c.body?.ok) return Object.assign(res, { error: c.body?.code || c.body?.message || c.status });
    res.ms.posted = Date.now() - t0; res.step = 'offer';
    let offer = null;
    for (let k = 0; k < 180 && !offer; k++) { await sleep(500); offer = await one(`SELECT "acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, `FM${acc}`]); }
    if (!offer) return Object.assign(res, { error: 'no offer reached the driver in 90 s' });
    res.ms.offer = Date.now() - t0; res.step = 'accept';
    if (APP_AUDIO && audioFileId) {
      // Accepting driver + sample online drivers download the voice note before accept (order is still pending).
      const poolSize = R.pool[1] - R.pool[0];
      const listeners = [dTok[acc], ...Array.from({ length: AUDIO_LISTENERS }, (_, k) => dTok[R.pool[0] + ((i * AUDIO_LISTENERS + k) % poolSize)])].filter(Boolean);
      const dls = await Promise.all(listeners.map((tok) => downloadAudio(tok, audioFileId)));
      if (!dls[0]) return Object.assign(res, { error: 'audio download failed on accepting driver' });
      res.ms.audioDl = Date.now() - t0;
    }
    const a = await acceptWhenAllowed(dTok[acc], id, acc, false);
    if (!a.body?.ok) return Object.assign(res, { error: 'accept: ' + (a.body?.code || a.body?.message) });
    if ((await waitStatus(id, 'accepted', 90000)) !== 'accepted') return Object.assign(res, { error: 'claim not published in 90 s' });
    res.ms.accepted = Date.now() - t0; res.step = 'chat';
    if (CHAT_MSGS) {
      await sendChatMsg(dTok[cr], { channelId: id, senderId: `FM${cr}`, senderPhone: dPhone(cr), senderRole: 'Driver', text: `Hi drv ${i}` });
      await sendChatMsg(dTok[acc], { channelId: id, senderId: `FM${acc}`, senderPhone: dPhone(acc), senderRole: 'Driver', text: `Omw ${i}` });
      if (i % 3 === 0) await bo(dTok[cr], 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
      if (i < 3) {
        await bo(dTok[acc], 'PRIVATE_CHAT_REQUEST_ADMIN', { orderId: id });
        await bo(staffTok, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
      }
    }
    res.step = 'trip';
    const f = await finishRide(dTok[acc], id, acc, {});
    if (f !== 'ok') return Object.assign(res, { error: f });
    res.ms.completed = Date.now() - t0; res.step = 'done';
    return res;
  } catch (e) { return Object.assign(res, { error: e.message }); }
}
async function manualTrip(i, dTok) {
  const t0 = Date.now(), uid = R.manual[0] + i, id = `fm-man-${i}-${Date.now().toString(36)}`, token = dTok[uid];
  const res = { id, step: 'create', ms: {} };
  try {
    const c = await bo(token, 'CREATE_MANUAL_TRIP', { orderDocumentId: id, operationKey: 'manual:' + id, mode: 'meter', specialPriceClientVersion: 1, dongPrice: 0, driverName: `MOCK ${uid}`, carNo: `FM-${uid}` });
    if (!c.body?.ok) return Object.assign(res, { error: c.body?.code || c.body?.message || c.status });
    res.ms.created = Date.now() - t0; res.step = 'settle';
    await sleep(2000 + Math.random() * 3000); // the ride itself
    const order = await one(`SELECT "adminOrderCommission","appCommission","timestamp" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    const trip = tripFor(MP ? id : id, uid, { isManualTrip: true, isAdminOrder: true, adminOrderCommission: Number(order?.adminOrderCommission || 0), appCommission: Number(order?.appCommission || 0),
      visibleOrderId: c.body.result?.displayId || '', rideOrderId: id }, await pricing(id));
    if (MP) trip.id = `manual:FM${uid}:${order?.timestamp}`;
    trip.cost = trip.startFare + trip.distanceFare + trip.adminOrderCommission;
    const s = await settle(token, uid, trip);
    if (!s.body?.ok) return Object.assign(res, { error: 'settle: ' + (s.body?.code || s.body?.message || s.status) });
    const f = await bo(token, 'FINISH_MANUAL_TRIP', { orderId: id });
    if (!f.body?.ok) return Object.assign(res, { error: 'finish: ' + (f.body?.code || f.status) });
    res.ms.completed = Date.now() - t0; res.step = 'done';
    return res;
  } catch (e) { return Object.assign(res, { error: e.message }); }
}
// Customer orders are offered nearest-first; whichever pool driver is offered takes it (one order per driver).
const busy = new Set();
let staffTok = '';
async function customerOrder(i, cTok, dTok) {
  const t0 = Date.now(), id = crypto.randomUUID(), token = cTok[i];
  const res = { id, idx: i, t0, step: 'quote', ms: {} };
  try {
    const pt = { lat: PICK.lat + (Math.random() - 0.5) / 200, lng: PICK.lng + (Math.random() - 0.5) / 200 };
    const q = await bo(token, 'CUSTOMER_FARE_QUOTE', { orderDocumentId: id, dispatchType: 'DISTANCE', requestedVehicleClass: CLASS, pickupLat: pt.lat, pickupLng: pt.lng });
    if (!q.body?.ok) return Object.assign(res, { error: 'quote: ' + (q.body?.code || q.body?.message) });
    const now = Date.now();
    const pin = `https://maps.google.com/?q=${pt.lat.toFixed(6)},${pt.lng.toFixed(6)}`;
    const order = { customId: id, customerPhone: cPhone(i), pickupAddress: `MOCK customer ${i}`, dropoffAddress: '', pickupLat: pt.lat, pickupLng: pt.lng, mapLink: pin, pickupMapLink: pin, audioBase64: '', status: 'pending',
      timestamp: now, isDongOrder: false, dongPrice: 0, appCommission: 0, adminOrderCommission: 0, serviceFee: 0, customServiceFee: 0, domeFee: 0, excludedDriverIds: [], isLocked: false,
      isScheduled: false, scheduledAt: 0, alertRevision: 1, alertRequestedAt: now, alertExpiresAt: now + 120000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'DISTANCE',
      dispatchCenterLat: pt.lat, dispatchCenterLng: pt.lng, dispatchCenterName: `MOCK customer ${i}`, dispatchCenterSource: 'CUSTOMER_PICKUP', dispatchCenterRef: '', dispatchStartedAt: now,
      dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0, audioDurationMs: 0, customerPortalOrder: true, paymentMethod: 'CASH', customerNote: `MOCK note ${i}`, requestedVehicleClass: CLASS };
    res.step = 'book';
    const b = await bo(token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'customer-order:' + id, quoteToken: q.body.result.quoteToken || '', orderData: order });
    if (!b.body?.ok) return Object.assign(res, { error: 'book: ' + (b.body?.code || b.body?.message) });
    res.ms.booked = Date.now() - t0; res.step = 'offer';
    const end = Date.now() + 300000;
    let released = false;
    while (Date.now() < end) {
      // A start-only booking waits for Staff (staff wave); the mock Admin releases it like staff do.
      const wave = (await one(`SELECT "dispatchWave" FROM app."RideOrder" WHERE "$id"=$1`, [id]))?.dispatchWave;
      if (!released && String(wave).toUpperCase() === 'STAFF') { const rl = await bo(staffTok, 'RELEASE_CUSTOMER_STAFF_ORDER', { orderId: id }); released = rl.body?.ok === true; res.ms.released ??= Date.now() - t0; }
      const offers = (await pool.query(`SELECT "userId" FROM app."DispatchOffer" WHERE "orderId"=$1 AND upper(status) IN ('OFFERED') ORDER BY "$createdAt" DESC`, [id])).rows;
      for (const o of offers) {
        const uid = Number(String(o.userId).replace('FM', ''));
        if (!(uid >= R.pool[0] && uid < R.pool[1]) || busy.has(uid)) continue;
        busy.add(uid);
        res.ms.offer ??= Date.now() - t0;
        if (FCM_CAPTURE) {
          // Wait briefly for the driver's real FCM SYNC_ORDER popup to arrive before accepting (like a real phone)
          const fcmWaitEnd = Date.now() + 8000;
          while (!fcm.syncByOrder.get(id)?.has(`FM${uid}`) && Date.now() < fcmWaitEnd) await sleep(100);
        }
        const a = await acceptWhenAllowed(dTok[uid], id, uid, true);
        if (a.body?.ok && (await waitStatus(id, 'accepted', 90000)) === 'accepted') {
          res.ms.accepted = Date.now() - t0; res.step = 'chat'; res.driver = uid;
          if (CHAT_MSGS) {
            await sendChatMsg(token, { channelId: id, senderId: `FMC${i}`, senderPhone: cPhone(i), senderRole: 'Customer', text: `Cus hi ${i}` });
            await sendChatMsg(dTok[uid], { channelId: id, senderId: `FM${uid}`, senderPhone: dPhone(uid), senderRole: 'Driver', text: `Drv coming ${i}` });
            if (i % 3 === 0) await bo(token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
          }
          res.step = 'trip';
          const f = await finishRide(dTok[uid], id, uid, {});
          if (f !== 'ok') return Object.assign(res, { error: f });
          res.ms.completed = Date.now() - t0; res.step = 'done';
          return res;
        }
        busy.delete(uid);
        res.lastAcceptError = a.body?.code;
      }
      await sleep(1000);
    }
    return Object.assign(res, { error: `no pool driver could accept in 300 s (${res.lastAcceptError || 'no offer'})` });
  } catch (e) { return Object.assign(res, { error: e.message }); }
}

// ------------------------------------------------------------------ run
console.log(`FULL MOCK (${COMPANY}) -> ${TARGET} | ${N.drivers} drivers online, at once: ${N.app} app orders + ${N.manual} manual trips + ${N.customers} customer orders | FCM_CAPTURE=${FCM_CAPTURE ? 'ON' : 'OFF'} | CHAT_MSGS=${CHAT_MSGS ? 'ON' : 'OFF'}`);
await seed();
await fetch(METRICS + '/internal/metrics/reset', { method: 'POST' }).catch(() => {});
let t = performance.now();
const dTok = await pool20(N.drivers, (i) => login(dPhone(i), `fm-d-${i}`));
const cTok = await pool20(N.customers, (i) => login(cPhone(i), `fm-c-${i}`));
staffTok = await login('0900779000', 'fm-s-0');
if (FCM_CAPTURE) {
  await pool20(N.drivers, (i) => dTok[i] ? http('docs PATCH fcmToken', `${DOCS}/UserAccount/documents/fm-d-${i}`, { method: 'PATCH', token: dTok[i], body: { data: { fcmToken: `fcm-fm-d-${i}` } } }) : null);
  await pool20(N.customers, (i) => cTok[i] ? (MP
    ? http('docs PATCH fcmToken', `${DOCS}/UserAccount/documents/fm-c-${i}`, { method: 'PATCH', token: cTok[i], body: { data: { fcmToken: `fcm-fm-c-${i}` } } })
    : bo(cTok[i], 'CUSTOMER_FCM_TOKEN_SYNC', { fcmToken: `fcm-fm-c-${i}` })) : null);
  if (staffTok) await http('docs PATCH fcmToken', `${DOCS}/UserAccount/documents/fm-s-0`, { method: 'PATCH', token: staffTok, body: { data: { fcmToken: 'fcm-fm-s-0' } } });
}
console.log(`logins: ${dTok.filter(Boolean).length}/${N.drivers} drivers, ${cTok.filter(Boolean).length}/${N.customers} customers in ${Math.round(performance.now() - t)} ms`);
t = performance.now();
const ch = ['RideOrder', 'ChatMessage', 'ActiveDriverLocation', 'DispatchOffer'].map((c) => `databases.${DBID}.collections.${c}.documents`);
const wsThreads = await Promise.all([0, 1, 2].map((w) => new Promise((res) => {
  const worker = new Worker(new URL('./load-ws-worker.js', import.meta.url), { workerData: { tokens: dTok.filter((_, i) => i % 3 === w), wsTarget: WS_TARGET, channels: ch } });
  worker.once('message', (m) => res({ worker, ...m }));
})));
console.log(`realtime sockets open: ${wsThreads.reduce((a, r) => a + r.open, 0)}/${N.drivers} in ${Math.round(performance.now() - t)} ms`);
const loops = dTok.map((tok, i) => (tok ? driverLoop(i, tok) : null)).filter(Boolean);
const usage = [];
const sampler = setInterval(async () => { try { const m = await (await fetch(METRICS + '/internal/metrics')).json(); usage.push({ ...m.process, lag: m.eventLoopLagMs }); } catch { /* ignore */ } }, 5000);
phase = 'steady';
await sleep(15000); // drivers online and steady before the rush
const onlineNow = Number((await one(`SELECT count(*) FROM app."ActiveDriverLocation" WHERE "$id" LIKE 'fm-l-%' AND "lastUpdated" > $1`, [Date.now() - 120000])).count);
console.log(`online (fresh GPS) before the rush: ${onlineNow}/${N.drivers} (app audio=${APP_AUDIO ? '48KB m4a + ' + (AUDIO_LISTENERS + 1) + 'x downloads' : 'off'})`);
phase = 'rush';
const T0 = Date.now();
const [appRes, manRes, cusRes] = await Promise.all([
  Promise.all(Array.from({ length: N.app }, (_, i) => appOrder(i, dTok))),
  Promise.all(Array.from({ length: N.manual }, (_, i) => manualTrip(i, dTok))),
  Promise.all(Array.from({ length: N.customers }, (_, i) => customerOrder(i, cTok, dTok))),
]);
const rushSecs = (Date.now() - T0) / 1000;
if (FCM_CAPTURE) await sleep(3500); // allow trailing ORDER_UNAVAILABLE / WALLET_EVENT pushes to land
phase = 'done';
const stillOnline = Number((await one(`SELECT count(*) FROM app."ActiveDriverLocation" WHERE "$id" LIKE 'fm-l-%' AND "lastUpdated" > $1`, [Date.now() - 60000])).count);
online = false; clearInterval(sampler);
await Promise.all(loops);
const wsDone = await Promise.all(wsThreads.map((r) => new Promise((res) => { r.worker.once('message', res); r.worker.postMessage('stop'); })));
for (const r of wsThreads) r.worker.terminate();
if (fcmServer) fcmServer.close();

// ------------------------------------------------------------------ report
const report = (name, list, key) => {
  const ok = list.filter((r) => r.step === 'done'), times = ok.map((r) => r.ms[key]).sort((a, b) => a - b);
  console.log(`  ${name.padEnd(16)} ${String(ok.length).padStart(3)}/${list.length} finished   end-to-end p50 ${(pct(times, 0.5) / 1000).toFixed(1)} s  p95 ${(pct(times, 0.95) / 1000).toFixed(1)} s  max ${((times.at(-1) || 0) / 1000).toFixed(1)} s`);
  const errs = new Map(); for (const r of list.filter((x) => x.step !== 'done')) errs.set(`${r.step}: ${r.error}`, (errs.get(`${r.step}: ${r.error}`) || 0) + 1);
  for (const [e, n] of errs) console.log(`      ✗ ${n} × ${String(e).slice(0, 200)}`);
  return ok.length === list.length;
};
console.log(`\nFLOWS (all started at the same moment; rush lasted ${rushSecs.toFixed(0)} s)`);
const allOk = [report('app orders', appRes, 'completed'), report('manual trips', manRes, 'completed'), report('customer orders', cusRes, 'completed')].every(Boolean);
const accApp = appRes.filter((r) => r.ms.accepted).map((r) => r.ms.accepted).sort((a, b) => a - b), offApp = appRes.filter((r) => r.ms.offer).map((r) => r.ms.offer).sort((a, b) => a - b);
console.log(`  app order: post -> offer on the driver p50 ${(pct(offApp, 0.5) / 1000).toFixed(1)} s max ${((offApp.at(-1) || 0) / 1000).toFixed(1)} s; -> accepted p50 ${(pct(accApp, 0.5) / 1000).toFixed(1)} s max ${((accApp.at(-1) || 0) / 1000).toFixed(1)} s`);
console.log(`  drivers online: ${onlineNow} before, ${stillOnline} still online at the end of the rush; realtime events ${wsDone.reduce((a, d) => a + d.events, 0)}, socket errors ${wsDone.reduce((a, d) => a + d.errors, 0)}`);
const db = await one(`SELECT
  (SELECT count(*) FROM app."RideOrder" WHERE status='completed' AND "creatorId" LIKE 'FM%' AND coalesce("customerPortalOrder",false)=false AND coalesce("isManualTrip",false)=false) app_completed,
  (SELECT count(*) FROM app."RideOrder" WHERE status='completed' AND coalesce("customerPortalOrder",false)=true AND "createdBy" LIKE '0900778%') customer_completed,
  (SELECT count(*) FROM app."TripRecord" WHERE "driverId" LIKE 'FM%') trips,
  (SELECT count(DISTINCT "customId") FROM app."TripRecord" WHERE "driverId" LIKE 'FM%') distinct_trips,
  (SELECT count(*) FROM jobs WHERE dead_at IS NOT NULL) dead_jobs,
  (SELECT count(*) FROM jobs WHERE dead_at IS NULL AND run_at < now() - interval '1 minute') overdue_jobs`);
console.log(`  database: app orders completed ${db.app_completed}, customer orders completed ${db.customer_completed}, trip records ${db.trips} (distinct ${db.distinct_trips}), dead jobs ${db.dead_jobs}, overdue jobs ${db.overdue_jobs}`);
const charged = await one(`SELECT count(*) FILTER (WHERE balance < 200000) n FROM app."UserAccount" WHERE "$id" LIKE 'fm-d-%'`);
console.log(`  wallets: ${charged.n} mock drivers had commission deducted (manual/customer commission can be 0 by settings)`);
let total = 0, errs = 0;
console.log('\nREQUESTS (client side)');
console.log('  ' + 'operation'.padEnd(36) + 'count'.padStart(7) + '    p50    p95    max  errors');
for (const [name, s] of [...stats.entries()].sort()) {
  s.ms.sort((a, b) => a - b); total += s.ms.length; errs += s.err;
  console.log('  ' + name.padEnd(36) + String(s.ms.length).padStart(7) + [0.5, 0.95].map((p) => String(Math.round(pct(s.ms, p))).padStart(7)).join('') + String(Math.round(s.ms.at(-1) || 0)).padStart(7) + '  ' + s.err);
}
console.log(`  total ${total} requests, errors ${errs} (${(100 * errs / Math.max(1, total)).toFixed(2)}%)`);
console.log('\nUSER PERFORMANCE: STEADY (200 drivers) vs RUSH (200 drivers + burst)');
console.log('  ' + 'background operation'.padEnd(36) + '  steady p50/p95/max (ms)    rush p50/p95/max (ms)');
for (const opName of ['docs PATCH ActiveDriverLocation', 'docs list RideOrder (board)', 'bo ACTIVE_USERS', 'bo DISPATCH_MY_OFFERS', 'bo ANNOUNCEMENT_LIST']) {
  const fmt = (s) => {
    if (!s || !s.ms.length) return 'n/a'.padStart(23);
    const a = [...s.ms].sort((x, y) => x - y);
    return `${Math.round(pct(a, 0.5))}/${Math.round(pct(a, 0.95))}/${Math.round(a.at(-1) || 0)} (n=${a.length},e=${s.err})`.padStart(23);
  };
  console.log('  ' + opName.padEnd(36) + '  ' + fmt(phaseStats.steady.get(opName)) + '  ' + fmt(phaseStats.rush.get(opName)));
}
const cpu = usage.map((u) => u.cpuPercentSinceLast).filter(Number.isFinite);
if (cpu.length) console.log(`  api process CPU avg ${(cpu.reduce((a, b) => a + b, 0) / cpu.length).toFixed(0)}% max ${Math.max(...cpu).toFixed(0)}% | event loop p99 max ${Math.max(...usage.map((u) => u.lag?.p99 || 0))} ms | DB pool waiting max ${Math.max(0, ...usage.map((u) => u.pool?.waiting ?? 0))}`);
let fcmOk = true;
if (FCM_CAPTURE) {
  let appSyncHit = 0, appPopupOk = 0, appCreatorAcc = 0, appUnavail = 0, appWallet = 0;
  const appFanoutCounts = [], appFcmLat = [], appGateErrs = [];
  for (const r of appRes) {
    const syncMap = fcm.syncByOrder.get(r.id);
    appFanoutCounts.push(syncMap ? syncMap.size : 0);
    const accPush = syncMap?.get(`FM${r.acc}`);
    if (accPush) {
      appSyncHit++;
      if (accPush.problems.length === 0) appPopupOk++;
      else if (appGateErrs.length < 5) appGateErrs.push(`${r.id}: ${accPush.problems.join(',')}`);
      appFcmLat.push(Math.max(0, accPush.ts - r.t0));
    }
    if (fcm.acceptedByOrder.get(r.id)?.has(`FM${r.cr}`)) appCreatorAcc++;
    // Bystander popup dismiss arrives via ORDER_UNAVAILABLE or broadcast ORDER_ACCEPTED (excluding creator)
    const accRecipients = fcm.acceptedByOrder.get(r.id)?.size || 0;
    const unavailRecipients = fcm.unavailByOrder.get(r.id)?.size || 0;
    if (unavailRecipients > 0 || accRecipients > 1) appUnavail++;
    if ((fcm.walletByUser.get(`FM${r.acc}`) || 0) > 0) appWallet++;
  }
  let cusStaff = 0, cusDrvSync = 0, cusPopupOk = 0, cusAccHit = 0, cusOwnOk = 0;
  const cusFcmLat = [], cusGateErrs = [];
  for (const r of cusRes) {
    if (fcm.staffOrders.has(r.id)) cusStaff++;
    const syncMap = fcm.syncByOrder.get(r.id);
    const drvPush = r.driver !== undefined ? syncMap?.get(`FM${r.driver}`) : null;
    if (drvPush) {
      cusDrvSync++;
      if (drvPush.problems.length === 0) cusPopupOk++;
      else if (cusGateErrs.length < 5) cusGateErrs.push(`${r.id}: ${drvPush.problems.join(',')}`);
      cusFcmLat.push(Math.max(0, drvPush.ts - (r.t0 + (r.ms.released || r.ms.booked || 0))));
    }
    const cusAcc = fcm.acceptedByOrder.get(r.id)?.get(`FMC${r.idx}`);
    if (cusAcc) {
      cusAccHit++;
      const phone = cPhone(r.idx);
      if (cusAcc.ownerPhone === phone || cusAcc.creatorPhone === phone) cusOwnOk++;
    }
  }
  appFanoutCounts.sort((a, b) => a - b); appFcmLat.sort((a, b) => a - b); cusFcmLat.sort((a, b) => a - b);
  const actionsStr = [...fcm.actions.entries()].sort((a, b) => b[1] - a[1]).map(([k, v]) => `${k}=${v}`).join(', ');
  console.log('\nFCM & POPUP / ANIMATED ORDER VERIFICATION (under full simultaneous rush)');
  console.log(`  total captured FCM: ${fcm.total} | suppressed: ${fcm.suppressed} | by action: ${actionsStr}`);
  if (fcm.suppressedSamples.length) console.log(`  ! suppressed samples: ${JSON.stringify(fcm.suppressedSamples)}`);
  console.log(`  APP ORDERS (${appRes.length}): SYNC_ORDER to acceptor ${appSyncHit}/${appRes.length} | Android Popup Gate PASS ${appPopupOk}/${appRes.length} | post->FCM p50 ${(pct(appFcmLat, 0.5) / 1000).toFixed(1)}s p95 ${(pct(appFcmLat, 0.95) / 1000).toFixed(1)}s max ${((appFcmLat.at(-1) || 0) / 1000).toFixed(1)}s`);
  console.log(`    fleet fan-out per App Order (drivers receiving SYNC_ORDER): min ${appFanoutCounts[0] || 0}  p50 ${pct(appFanoutCounts, 0.5)}  max ${appFanoutCounts.at(-1) || 0}`);
  console.log(`    creator ORDER_ACCEPTED ${appCreatorAcc}/${appRes.length} | bystander ORDER_UNAVAILABLE dismiss ${appUnavail}/${appRes.length} | WALLET_EVENT ${appWallet}/${appRes.length}`);
  if (appGateErrs.length) console.log(`    ! app popup gate issues: ${appGateErrs.join(' ; ')}`);
  console.log(`  CUSTOMER ORDERS (${cusRes.length}): Staff alert ${cusStaff}/${cusRes.length} | Driver SYNC_ORDER ${cusDrvSync}/${cusRes.length} | Android Popup Gate PASS ${cusPopupOk}/${cusRes.length} | release->FCM p50 ${(pct(cusFcmLat, 0.5) / 1000).toFixed(1)}s max ${((cusFcmLat.at(-1) || 0) / 1000).toFixed(1)}s`);
  console.log(`    customer ORDER_ACCEPTED ${cusAccHit}/${cusRes.length} | Android ownOrder gate PASS ${cusOwnOk}/${cusRes.length}`);
  if (CHAT_MSGS) console.log(`  PRIVATE CHAT FCM: total CHAT_MESSAGE=${fcm.chatTotal} | chat_bell=${fcm.chatBell} | admin_connect_request=${fcm.chatAdminEsc}`);
  if (cusGateErrs.length) console.log(`    ! customer popup gate issues: ${cusGateErrs.join(' ; ')}`);
  fcmOk = fcm.suppressed === 0 && appPopupOk === appRes.length && appCreatorAcc === appRes.length && cusPopupOk === cusRes.length && cusOwnOk === cusRes.length;
}
console.log(allOk && fcmOk && Number(db.dead_jobs) === 0 ? '\nFULL MOCK: PASSED' : '\nFULL MOCK: FAILED (see ✗ / ! lines)');
await pool.end();
process.exit(allOk && fcmOk ? 0 : 1);
