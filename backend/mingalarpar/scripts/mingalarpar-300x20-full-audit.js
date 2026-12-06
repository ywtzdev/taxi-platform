// MINGALARPAR 300-ACTIVE-DRIVERS x 20-WATCHED-DEVICES x 30-ORDERS (10 WAVES x 3 SIMULTANEOUS) FULL AUDIT
// Runs ONLY on an isolated *_test scratch database (mingalarpar_load_test) with PUSH_CAPTURE_URL=http://lt-gen:9099/fcm.
// Verifies EVERY Mingalarpar feature under live 300-driver load (no Customer side per owner request):
//   - 20 Watched Driver Devices (individual WS + FCM capture + GPS <= 1km) + 280 Background Active Drivers (> 8km) = 300 online
//   - 10 Waves x 3 Simultaneous Orders = 30 Orders (20 Global + 10 Distance D1 <= 1000m)
//   - For ALL 30 orders: verify ALL 20/20 Watched Devices hear all 3 simultaneous orders:
//       DB DispatchOffer + RT RideOrder.create (w/ Map Links) + RT DispatchOffer + FCM SYNC_ORDER
//       + Android Popup/Overlay Gate + Animated Icon Gate + 48KB M4A Audio download & bytes
//   - Accept + 19/19 Watched Bystander Popup Dismiss FCM (ORDER_UNAVAILABLE) + auto order_accepted system msg w/ GPS link
//   - Private Chat: Text + Map Link + Voice M4A + CHAT_BELL_V1 + PRIVATE_CHAT_REQUEST_ADMIN (0 driver leaks, auto-disappear)
//   - Server-Authored Auto System Messages: ORDER_SYSTEM_EVENT(arrived) + Arrival Cancel Lock + START_ORDER(auto trip_departed) + SETTLE_TRIP(auto trip_completed)
//   - Exact Kyat-for-Kyat UserAccount.balance (driver & creator), coinBalance (+100/trip), WalletHistory, TripRecord, WALLET_EVENT FCM
//   - Cancel Pending (Global & Distance) + Freeze (ORDER_FROZEN + FREEZE_NOTI Banner RT -> 20/20 devices!)
//   - Cancel Accepted (COMPENSATE_2000, DEDUCT_COMMISSIONS, NO_FEE) w/ exact Kyat checks + CANCEL_NOTI Banner RT
//   - 5 Manual Trips + exact balance, coinBalance (+100), TripRecord, cleanup & AdminCommissionAccountV2 reconciliation
//   - ActiveDriverLocation GPS (300/300 fresh + RT -> Staff), ACTIVE_USERS, DISPATCH_MY_OFFERS, ANNOUNCEMENT_LIST, Support Chat
import crypto from 'node:crypto';
import httpMod from 'node:http';
import { Worker } from 'node:worker_threads';
import WebSocket from 'ws';
import { pool } from '../src/db.js';
import { hashProof } from '../src/credentials.js';

if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) {
  throw new Error('mingalarpar-300x20-full-audit only runs on a *_test database');
}

const DBID = 'mingalarpartaxi';
const TARGET = (process.env.TARGET || 'http://lt-api:8080').replace(/\/$/, '');
const WS_TARGET = (process.env.WS_TARGET || 'http://lt-realtime:8081').replace(/\/$/, '');
const WATCHED_COUNT = 20;
const BG_COUNT = Number(process.env.BG_DRIVERS || 280); // 20 + 280 = 300 Active Drivers
const WAVES = Number(process.env.WAVES || 10);          // 10 waves x 3 simultaneous = 30 orders
const PER_WAVE = 3;
const COIN_PER_TRIP = 100;
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const SETTLE = '/v1/fn/callmetaxi-trip-settlement-v1';
const DOCS = `/v1/databases/${DBID}/collections`;
const PICK = { lat: 16.8053, lng: 96.1561 };
const CLASS = 'EV';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = sha('mp30-' + crypto.randomBytes(8).toString('hex'));
const sleep = (ms) => new Promise((r) => setTimeout(r, Math.max(0, ms)));
const op = (p) => `${p}:${crypto.randomUUID()}`;
const AUDIO_BYTES = (() => {
  const b = crypto.randomBytes(48 * 1024);
  Buffer.from([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x4d, 0x34, 0x41, 0x20, 0x00, 0x00, 0x00, 0x00, 0x4d, 0x34, 0x41, 0x20, 0x6d, 0x70, 0x34, 0x32]).copy(b, 0);
  return b;
})();

// ------------------------------------------------------------------ 1. FCM Capture Sink
const fcmAll = [];
const fcmSyncByOrder = new Map();
const fcmActions = new Map();
let fcmTotal = 0;
let fcmSuppressed = 0;
const fcmSuppressedSamples = [];
const WATCHED_UIDS = new Set();

const captureServer = httpMod.createServer((req, res) => {
  if (req.method === 'POST' && req.url === '/fcm') {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      try {
        const evt = JSON.parse(raw);
        if (evt.kind === 'suppressed') {
          fcmSuppressed++;
          if (fcmSuppressedSamples.length < 10) fcmSuppressedSamples.push({ token: evt.token, action: evt.data?.action, orderId: evt.data?.orderId });
        } else if (evt.kind === 'delivered' && evt.message) {
          const ts = evt.ts || Date.now();
          const d = evt.message.data || {};
          const act = String(d.action || d.type || 'UNKNOWN').trim();
          const uid = String(d.recipientUserId || '');
          const oid = String(d.orderId || '');
          fcmTotal++;
          fcmActions.set(act, (fcmActions.get(act) || 0) + 1);
          if (['SYNC_ORDER', 'NEW_ORDER', 'ORDER_NEW'].includes(act) && oid && uid) {
            let s = fcmSyncByOrder.get(oid);
            if (!s) fcmSyncByOrder.set(oid, s = new Set());
            s.add(uid);
          }
          if (WATCHED_UIDS.has(uid)) {
            fcmAll.push({ ts, token: evt.message.token || '', data: d, android: evt.message.android || {} });
          }
        }
      } catch { /* ignore */ }
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end('{"ok":true}');
    });
    return;
  }
  res.writeHead(404);
  res.end();
});
captureServer.keepAliveTimeout = 60000;
captureServer.maxRequestsPerSocket = 0;
await new Promise((resolve) => captureServer.listen(9099, '0.0.0.0', resolve));

// ------------------------------------------------------------------ 2. Scorecard & HTTP/DB Helpers
const checks = new Map();
const httpStats = { total: 0, errors: 0, samples: [] };
function mark(cat, ok, detail = '') {
  let c = checks.get(cat);
  if (!c) checks.set(cat, c = { pass: 0, fail: 0, samples: [] });
  if (ok) c.pass++;
  else {
    c.fail++;
    if (detail && c.samples.length < 6) c.samples.push(detail);
  }
}
async function waitFor(fn, timeoutMs = 15000, stepMs = 150) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const v = await fn();
    if (v) return v;
    await sleep(stepMs);
  }
  return await fn();
}
const one = async (sql, p = []) => (await pool.query(sql, p)).rows[0];
const colsCache = new Map();
async function cols(t) {
  if (!colsCache.has(t)) {
    const rows = (await pool.query(`SELECT column_name FROM information_schema.columns WHERE table_schema='app' AND table_name=$1`, [t])).rows;
    colsCache.set(t, new Set(rows.map((r) => r.column_name)));
  }
  return colsCache.get(t);
}
async function insertRow(table, row) {
  const have = await cols(table);
  const keys = Object.keys(row).filter((k) => k !== '$id' && have.has(k));
  await pool.query(
    `INSERT INTO app."${table}" ("$id","$createdAt","$updatedAt",${keys.map((k) => `"${k}"`).join(',')})
     VALUES ($1,now(),now(),${keys.map((_, i) => '$' + (i + 2)).join(',')}) ON CONFLICT ("$id") DO NOTHING`,
    [row.$id, ...keys.map((k) => row[k])]
  );
}
async function reqJson(path, { method = 'GET', body, token, expectFail = false } = {}) {
  httpStats.total++;
  try {
    const r = await fetch(TARGET + path, {
      method,
      headers: { 'content-type': 'application/json', ...(token ? { 'x-callme-session': token } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
    const j = await r.json().catch(() => ({}));
    if (!expectFail && r.status >= 500) {
      httpStats.errors++;
      if (httpStats.samples.length < 10) httpStats.samples.push(`${method} ${path} -> ${r.status} ${JSON.stringify(j).slice(0, 140)}`);
    }
    return { status: r.status, body: j };
  } catch (e) {
    httpStats.errors++;
    if (httpStats.samples.length < 10) httpStats.samples.push(`${method} ${path} -> ${e.message}`);
    return { status: 0, body: {} };
  }
}
const bo = (token, action, extra = {}, expectFail = false) =>
  reqJson(BO, { method: 'POST', token, expectFail, body: { action, sessionToken: token, operationKey: op(action), ...extra } });
const settle = (token, deviceId, trip) =>
  reqJson(SETTLE, { method: 'POST', token, body: { action: 'SETTLE_TRIP', deviceId, sessionToken: token, trip } });

async function uploadAudio(token, fileId) {
  httpStats.total++;
  const form = new FormData();
  form.append('fileId', fileId);
  form.append('file', new Blob([AUDIO_BYTES], { type: 'audio/mp4' }), `${fileId}.m4a`);
  const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files`, {
    method: 'POST', headers: { 'x-callme-session': token }, body: form,
  });
  const j = await r.json().catch(() => ({}));
  if (r.status >= 200 && r.status < 300 && j.$id) {
    return `${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(j.$id)}/view?project=mingalarpar`;
  }
  httpStats.errors++;
  return '';
}
async function downloadAudio(token, fileId) {
  httpStats.total++;
  try {
    const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(fileId)}/view`, {
      headers: { 'x-callme-session': token },
    });
    const buf = Buffer.from(await r.arrayBuffer());
    const ok = r.status === 200 && buf.length === AUDIO_BYTES.length && buf.subarray(4, 12).toString('ascii') === 'ftypM4A ';
    if (!ok) httpStats.errors++;
    return ok;
  } catch {
    httpStats.errors++;
    return false;
  }
}

// ------------------------------------------------------------------ 3. Seed 300 Active Drivers (20 Watched + 280 Background) + 3 Creators + 1 Staff
const watched = [];
const bgDrivers = [];
const creators = [];
let staff = null;
const INITIAL_BAL = 500000;

async function seedAll() {
  await pool.query(`UPDATE app."UserAccount" SET "fcmToken" = '' WHERE "$id" NOT LIKE 'mp30-%'`);
  await pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated" = 0, role = 'offline' WHERE "$id" NOT LIKE 'mp30-%'`);

  const stored = await hashProof(PASS);
  const now = Date.now();

  // Duplicate fcmToken stale account holding W0's exact token BEFORE W0 logs in
  await insertRow('UserAccount', {
    $id: 'mp30-old-0', phone: '0900559999', passcode: stored, role: 'Driver', userId: 'MP30OLD0',
    name: 'STALE ACCOUNT', balance: 100000, coinBalance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
    vehicleClass: CLASS, firstLogin: false, fcmToken: 'fcm-mp30-w-0',
  });

  // Staff
  staff = { id: 'mp30-s-0', phone: '0900559000', userId: 'MP30S0', role: 'Admin', fcmToken: 'fcm-mp30-s-0', dev: 'dev-mp30-s-0' };
  WATCHED_UIDS.add(staff.userId);
  await insertRow('UserAccount', {
    $id: staff.id, phone: staff.phone, passcode: stored, role: 'Admin', userId: staff.userId,
    name: 'AUDIT STAFF', balance: INITIAL_BAL, coinBalance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
    vehicleClass: CLASS, firstLogin: false, fcmToken: '',
  });
  await insertRow('DriverProfile', { $id: 'mp30-ps-0', phone: staff.phone, name: 'AUDIT STAFF', carNo: 'MP30-S0', carType: CLASS, vehicleClass: CLASS, hasCng: false });

  // 3 Order Creators (far > 12km from PICK so they never enter D1..D7)
  for (let i = 0; i < 3; i++) {
    const cr = { idx: i, id: `mp30-cr-${i}`, phone: '090055800' + i, userId: `MP30CR${i}`, role: 'Driver', fcmToken: `fcm-mp30-cr-${i}`, dev: `dev-mp30-cr-${i}` };
    creators.push(cr);
    WATCHED_UIDS.add(cr.userId);
    await insertRow('UserAccount', {
      $id: cr.id, phone: cr.phone, passcode: stored, role: 'Driver', userId: cr.userId,
      name: `AUDIT CREATOR ${i}`, balance: INITIAL_BAL, coinBalance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
      vehicleClass: CLASS, firstLogin: false, fcmToken: '',
    });
    await insertRow('DriverProfile', { $id: `mp30-pcr-${i}`, phone: cr.phone, name: `AUDIT CREATOR ${i}`, carNo: `MP30-CR${i}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insertRow('ActiveDriverLocation', { $id: `mp30-lcr-${i}`, phone: cr.phone, role: 'Driver', lat: 16.96, lng: 96.32, bearing: 0, lastUpdated: now, isTracking: false });
  }

  // 20 Watched Driver Devices: ~110m-520m around PICK (all inside D1 <= 1000m!)
  for (let i = 0; i < WATCHED_COUNT; i++) {
    const angle = (2 * Math.PI * i) / WATCHED_COUNT;
    const radiusDeg = 0.001 + (i % 5) * 0.0009;
    const lat = PICK.lat + Math.cos(angle) * radiusDeg;
    const lng = PICK.lng + Math.sin(angle) * radiusDeg;
    const w = {
      idx: i, id: `mp30-w-${i}`, phone: '0900550' + String(i).padStart(3, '0'), userId: `MP30W${i}`,
      role: 'Driver', fcmToken: `fcm-mp30-w-${i}`, dev: `dev-mp30-w-${i}`, lat, lng,
    };
    watched.push(w);
    WATCHED_UIDS.add(w.userId);
    await insertRow('UserAccount', {
      $id: w.id, phone: w.phone, passcode: stored, role: 'Driver', userId: w.userId,
      name: `WATCHED DRV ${i}`, balance: INITIAL_BAL, coinBalance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
      vehicleClass: CLASS, firstLogin: false, fcmToken: '',
    });
    await insertRow('DriverProfile', { $id: `mp30-pw-${i}`, phone: w.phone, name: `WATCHED DRV ${i}`, carNo: `MW-${String(i).padStart(2, '0')}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insertRow('ActiveDriverLocation', { $id: `mp30-lw-${i}`, phone: w.phone, role: 'Driver', lat, lng, bearing: i * 18, lastUpdated: now, isTracking: false });
  }

  // 280 Background Active Drivers (> 10 km from PICK so Global hits 300+ while Distance D1..D7 hits ONLY nearby 20!)
  for (let i = 0; i < BG_COUNT; i++) {
    const lat = 16.92 + (i % 20) * 0.003;
    const lng = 96.26 + Math.floor(i / 20) * 0.004;
    const b = {
      idx: i, id: `mp30-b-${i}`, phone: '0900551' + String(i).padStart(3, '0'), userId: `MP30B${i}`,
      role: 'Driver', fcmToken: `fcm-mp30-b-${i}`, dev: `dev-mp30-b-${i}`, lat, lng,
    };
    bgDrivers.push(b);
    await insertRow('UserAccount', {
      $id: b.id, phone: b.phone, passcode: stored, role: 'Driver', userId: b.userId,
      name: `BG DRV ${i}`, balance: INITIAL_BAL, coinBalance: 0, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
      vehicleClass: CLASS, firstLogin: false, fcmToken: '',
    });
    await insertRow('DriverProfile', { $id: `mp30-pb-${i}`, phone: b.phone, name: `BG DRV ${i}`, carNo: `MB-${String(i).padStart(3, '0')}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insertRow('ActiveDriverLocation', { $id: `mp30-lb-${i}`, phone: b.phone, role: 'Driver', lat, lng, bearing: 90, lastUpdated: now, isTracking: false });
  }
}

async function poolRun(list, concurrency, fn) {
  let idx = 0;
  await Promise.all(Array.from({ length: concurrency }, async () => {
    while (idx < list.length) {
      const i = idx++;
      await fn(list[i], i);
    }
  }));
}

async function loginAndRegister(actor) {
  const r = await reqJson(BO, {
    method: 'POST',
    body: { action: 'ISSUE_SESSION', phone: actor.phone, passcodeProof: PASS, deviceId: actor.dev, allowDeviceTakeover: true },
  });
  actor.token = r.body?.result?.sessionToken || '';
  actor.sessionStartedAt = Date.now();
  if (!actor.token) throw new Error(`Login failed for ${actor.userId}: ${JSON.stringify(r.body)}`);
  const patch = await reqJson(`${DOCS}/UserAccount/documents/${actor.id}`, {
    method: 'PATCH', token: actor.token, body: { data: { fcmToken: actor.fcmToken } },
  });
  if (patch.status < 200 || patch.status >= 300) throw new Error(`FCM patch failed for ${actor.userId}: HTTP ${patch.status}`);
}

// ------------------------------------------------------------------ 4. Instrumented WebSockets for 20 Watched + 3 Creators + 1 Staff
const rtEvents = [];
const watchedSockets = [];
let watchedWsErrors = 0;
function openWatchedWs(actor, collections) {
  return new Promise((resolve, reject) => {
    const qs = collections.map((c) => 'channels[]=' + encodeURIComponent(`databases.${DBID}.collections.${c}.documents`)).join('&');
    const url = WS_TARGET.replace(/^http/, 'ws') + `/v1/realtime?project=mingalarpar&${qs}`;
    const ws = new WebSocket(url, { headers: { 'x-callme-session': actor.token } });
    let connected = false;
    ws.on('message', (buf) => {
      try {
        const msg = JSON.parse(String(buf));
        if (msg.type === 'connected' && !connected) {
          connected = true;
          watchedSockets.push(ws);
          resolve(ws);
          return;
        }
        if (msg.type === 'event' && msg.data?.payload) {
          const primary = (msg.data.events || [])[0] || '';
          const m = primary.match(/\.collections\.([^.]+)\.documents\.([^.]+)\.(create|update|delete)/);
          const col = m ? m[1] : '';
          if (col !== 'ActiveDriverLocation' || actor.userId === staff.userId) {
            rtEvents.push({
              ts: Date.now(), userId: actor.userId, collection: col,
              docId: m ? m[2] : (msg.data.payload.$id || ''),
              type: m ? m[3] : '', doc: msg.data.payload,
            });
          }
        }
      } catch { watchedWsErrors++; }
    });
    ws.on('error', (e) => { watchedWsErrors++; if (!connected) reject(e); });
    setTimeout(() => { if (!connected) reject(new Error(`WS timeout ${actor.userId}`)); }, 12000);
  });
}

// ------------------------------------------------------------------ 5. Android Popup / Overlay / SessionEventGate Parity
function sessionEventGateAccepts(actor, push) {
  const d = push.data || {};
  return d.recipientPhone === actor.phone && d.recipientUserId === actor.userId && push.ts + 15000 >= actor.sessionStartedAt;
}
function androidPopupOverlayGate(push, isDistance) {
  const d = push.data || {};
  const probs = [];
  if (!['SYNC_ORDER', 'NEW_ORDER', 'ORDER_NEW'].includes(d.action)) probs.push(`action=${d.action}`);
  if (d.orderSnapshot !== '1') probs.push('orderSnapshot!=1');
  if (!String(d.displayOrderId || '').trim()) probs.push('blank displayOrderId');
  const st = String(d.orderStatus || '').toLowerCase();
  if (!['pending', 'available', 'active', 'new'].includes(st)) probs.push(`status=${st}`);
  if (d.orderFrozen === '1') probs.push('orderFrozen=1');
  const exp = Number(d.orderAlertExpiresAt || 0);
  if (!Number.isFinite(exp) || exp <= push.ts) probs.push('missing/expired orderAlertExpiresAt');
  if (d.dispatchRevision !== '1') probs.push(`dispatchRevision=${d.dispatchRevision || 'MISSING'}`);
  if (d.offerAcceptNotBefore === undefined || d.offerAcceptNotBefore === '') probs.push('missing offerAcceptNotBefore');
  if (isDistance && String(d.dispatchWave || '').toUpperCase() !== 'D1') probs.push(`wave=${d.dispatchWave || 'MISSING'}`);
  return probs;
}

const findFcm = (pred) => fcmAll.find(pred);
const findRt = (pred) => rtEvents.find(pred);
const pricing = async (id) => {
  try { return JSON.parse((await one(`SELECT "specialPricingJson" FROM app."RideOrder" WHERE "$id"=$1`, [id]))?.specialPricingJson || '{}'); }
  catch { return {}; }
};
async function waitOrderStatus(id, want, ms = 30000) {
  return waitFor(async () => {
    const o = await one(`SELECT status, "iceOrder" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    if (want === 'frozen') return (o?.status === 'frozen' || o?.iceOrder === true || o?.status === 'cancelled') ? o : null;
    return o?.status === want ? o : null;
  }, ms, 150);
}
async function sendChat(sender, { category, channelId, text, type = 'text', audioBase64 = '' }) {
  const id = `mp30-m-${crypto.randomUUID().slice(0, 17)}`;
  const r = await reqJson(`${DOCS}/ChatMessage/documents`, {
    method: 'POST', token: sender.token,
    body: {
      documentId: id,
      data: {
        customId: id, chatCategory: category, channelId,
        senderId: sender.userId, senderName: sender.userId,
        senderPhone: sender.phone, senderRole: sender.role,
        text, message: text, timestamp: Date.now(), isRead: false,
        imageBase64: '', audioBase64, type,
      },
    },
  });
  return { id, status: r.status, body: r.body };
}
async function acceptWhenReady(driver, orderId) {
  for (let k = 0; k < 80; k++) {
    const r = await bo(driver.token, 'ACCEPT_ORDER', {
      orderId, driverName: `WATCHED DRV ${driver.idx}`, carNo: `MW-${String(driver.idx).padStart(2, '0')}`,
      acceptanceLat: driver.lat, acceptanceLng: driver.lng, acceptanceFixAt: Date.now(),
    });
    if (r.body?.ok) return r;
    if (r.body?.code !== 'ACCEPT_LOCKED') return r;
    await sleep(250);
  }
  return { body: { ok: false, code: 'ACCEPT_LOCK_TIMEOUT' } };
}
function tripFor(id, driver, extra, cap) {
  const t = Date.now();
  const trip = {
    id, driverId: driver.userId, driverPhone: driver.phone, driverName: `WATCHED DRV ${driver.idx}`, carNo: `MW-${String(driver.idx).padStart(2, '0')}`,
    startPoint: 'Pickup Yangon', endPoint: 'Dropoff Yangon', startLat: PICK.lat, startLng: PICK.lng, endLat: 16.8153, endLng: 96.1661,
    distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000, startFare: cap.effectiveStartFare ?? 0,
    waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {},
    demandFare: 0, minusDemandFare: 0, minusStops: 0, locations: 2, timestamp: t, startTime: t - 300000, endTime: t,
    date: new Date().toISOString().slice(0, 10), routePath: [], isDongOrder: false, dongPrice: 0,
    serviceFee: 0, customServiceFee: 0, domeFee: 0, ...extra,
  };
  trip.distanceFare = 12 * (trip.ratePerKm / 10);
  return trip;
}

// ------------------------------------------------------------------ 6. Background 300-Driver Active Loop
let running = true;
const bgOps = { gpsOk: 0, gpsErr: 0, boardOk: 0, boOk: 0, boErr: 0 };
async function driverBgLoop(actor, isWatched) {
  let nextGps = Date.now() + Math.random() * 10000;
  let nextBoard = Date.now() + Math.random() * 45000;
  let nextBo = Date.now() + Math.random() * 30000;
  const acts = ['ACTIVE_USERS', 'DISPATCH_MY_OFFERS', 'ANNOUNCEMENT_LIST'];
  const locId = isWatched ? `mp30-lw-${actor.idx}` : `mp30-lb-${actor.idx}`;
  while (running) {
    const now = Date.now();
    if (now >= nextGps) {
      nextGps = now + 10000;
      const jitter = isWatched ? 0.0002 : 0.002;
      const r = await reqJson(`${DOCS}/ActiveDriverLocation/documents/${locId}`, {
        method: 'PATCH', token: actor.token,
        body: { data: { lat: actor.lat + (Math.random() - 0.5) * jitter, lng: actor.lng + (Math.random() - 0.5) * jitter, bearing: Math.floor(Math.random() * 360), lastUpdated: now } },
      });
      if (r.status >= 200 && r.status < 300) bgOps.gpsOk++; else bgOps.gpsErr++;
    }
    if (!isWatched && now >= nextBoard) {
      nextBoard = now + 50000;
      const q = [{ method: 'greaterThan', attribute: 'timestamp', values: [now - 48 * 3600000] }, { method: 'orderDesc', attribute: 'timestamp' }, { method: 'limit', values: [200] }];
      const r = await reqJson(`${DOCS}/RideOrder/documents?${q.map((x) => 'queries[]=' + encodeURIComponent(JSON.stringify(x))).join('&')}`, { token: actor.token });
      if (r.status >= 200 && r.status < 300) bgOps.boardOk++; else bgOps.boErr++;
    }
    if (!isWatched && now >= nextBo) {
      nextBo = now + 30000;
      const r = await bo(actor.token, acts[Math.floor(Math.random() * acts.length)]);
      if (r.body?.ok) bgOps.boOk++; else bgOps.boErr++;
    }
    await sleep(300);
  }
}

// ------------------------------------------------------------------ 7. Single Order Full Audit (3 simultaneous per wave)
const waveMatrix = [];
let expectedTotalDriverBalanceDelta = 0;
let expectedTotalDriverCoinDelta = 0;
let expectedTotalCreatorBalanceDelta = 0;

async function runWaveOrder(w, slot, settings) {
  const orderIdx = w * PER_WAVE + slot;
  const isDistance = slot === 1;
  const dispatchType = isDistance ? 'DISTANCE' : 'GLOBAL';
  const mode = w < 8 ? 'complete'
    : w === 8 ? (slot === 2 ? 'freeze' : 'cancel_pending')
    : (slot === 0 ? 'cancel_comp2000' : slot === 1 ? 'cancel_deduct' : 'cancel_nofee');

  const creator = creators[slot];
  const acceptor = watched[(w * 3 + slot) % WATCHED_COUNT];
  const bystanders = watched.filter((d) => d.userId !== acceptor.userId);
  const id = crypto.randomUUID();
  const audioFileId = `mp30-a-${id.replace(/-/g, '').slice(0, 16)}`;
  const pickupLink = `https://maps.google.com/?q=${PICK.lat.toFixed(6)},${PICK.lng.toFixed(6)}`;
  const dropoffLink = `https://maps.google.com/?q=16.815300,96.166100`;
  const serviceFee = 1000;
  const appComm = Number(settings.appCommission ?? 0);

  // 1) Upload 48KB M4A Audio + Create Order
  const audioUrl = await uploadAudio(creator.token, audioFileId);
  mark('01-order: Audio 48KB upload ok', Boolean(audioUrl), `w=${w} s=${slot}`);

  const now = Date.now();
  const orderData = {
    customId: id, customerPhone: '0900000997',
    pickupAddress: `MP-Wave${w + 1}-S${slot + 1} ${dispatchType} Pickup`, dropoffAddress: `MP-Wave${w + 1} Dropoff`,
    mapLink: pickupLink, pickupMapLink: pickupLink, dropoffMapLink: dropoffLink,
    audioBase64: audioUrl, audioDurationMs: 2000, status: 'pending',
    createdBy: creator.phone, creatorId: creator.userId, creatorName: creator.userId,
    iceOrder: false, timestamp: now, visibleOrderId: String(orderIdx + 1).padStart(3, '0'),
    isDongOrder: false, dongPrice: 0, appCommission: appComm, adminOrderCommission: 0,
    serviceFee, customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [],
    isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1, alertRequestedAt: now,
    alertExpiresAt: now + 120000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType,
    dispatchCenterLat: isDistance ? PICK.lat : 0, dispatchCenterLng: isDistance ? PICK.lng : 0,
    dispatchCenterName: isDistance ? `MP-Wave${w + 1} Center` : '', dispatchCenterSource: isDistance ? 'PICKUP_PIN' : '', dispatchCenterRef: '',
    dispatchStartedAt: now, dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0,
    requestedVehicleClass: CLASS,
  };
  const cr = await bo(creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData });
  mark(`01-order: CREATE_ORDER (${dispatchType}) ok`, cr.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(cr.body)}`);
  if (!cr.body?.ok) return { w, slot, dispatchType, mode, heardFcm: 0, heardRt: 0, offers: 0, popupOk: 0, dismissOk: 0, fleetSync: 0, ok: false };

  // 2) VERIFY ALL 20/20 WATCHED DEVICES HEAR THIS ORDER
  const dbOffers = await waitFor(async () => {
    const rows = (await pool.query(`SELECT "userId", wave, "distanceMeters" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=ANY($2)`, [id, watched.map((d) => d.userId)])).rows;
    return rows.length === WATCHED_COUNT ? rows : null;
  }, 25000, 200) || [];
  const offerUids = new Set(dbOffers.map((r) => r.userId));
  mark(`02-20dev: DB DispatchOffer all 20/20 (${dispatchType})`, offerUids.size === WATCHED_COUNT, `w=${w} s=${slot} got=${offerUids.size}/20`);
  if (isDistance) {
    const allD1 = dbOffers.length === WATCHED_COUNT && dbOffers.every((r) => String(r.wave).toUpperCase() === 'D1' && Number(r.distanceMeters) <= 1000);
    mark('02-20dev: Distance D1 wave <=1000m all 20/20', allD1, `w=${w} s=${slot} waves=${[...new Set(dbOffers.map((r) => r.wave))].join(',')}`);
  }

  await waitFor(() => {
    const rtOrdCnt = watched.filter((d) => findRt((e) => e.userId === d.userId && e.collection === 'RideOrder' && e.docId === id && e.type === 'create')).length;
    const rtOffCnt = watched.filter((d) => findRt((e) => e.userId === d.userId && e.collection === 'DispatchOffer' && e.doc?.orderId === id)).length;
    const fcmCnt = watched.filter((d) => findFcm((f) => f.data.orderId === id && f.data.recipientUserId === d.userId && ['SYNC_ORDER', 'NEW_ORDER'].includes(f.data.action))).length;
    return (rtOrdCnt === WATCHED_COUNT && rtOffCnt === WATCHED_COUNT && fcmCnt === WATCHED_COUNT) ? true : null;
  }, 25000, 200);

  let rtOrdOk = 0, rtLinkOk = 0, rtOffOk = 0, fcmOk = 0, gateOk = 0, popupOk = 0, animOk = 0;
  for (const d of watched) {
    const rto = findRt((e) => e.userId === d.userId && e.collection === 'RideOrder' && e.docId === id && e.type === 'create');
    const rtf = findRt((e) => e.userId === d.userId && e.collection === 'DispatchOffer' && e.doc?.orderId === id);
    const fcm = findFcm((f) => f.data.orderId === id && f.data.recipientUserId === d.userId && ['SYNC_ORDER', 'NEW_ORDER'].includes(f.data.action));
    if (rto) {
      rtOrdOk++;
      if (rto.doc?.mapLink === pickupLink && rto.doc?.pickupMapLink === pickupLink && rto.doc?.dropoffMapLink === dropoffLink) rtLinkOk++;
    }
    if (rtf) rtOffOk++;
    if (fcm) {
      fcmOk++;
      if (sessionEventGateAccepts(d, fcm)) gateOk++;
      if (androidPopupOverlayGate(fcm, isDistance).length === 0) popupOk++;
      if (rto && (fcm.data.dispatchRevision === '1' || rtf)) animOk++;
    }
  }
  mark(`02-20dev: RT RideOrder.create (${dispatchType})`, rtOrdOk === WATCHED_COUNT, `w=${w} s=${slot} ${rtOrdOk}/20`);
  mark('02-20dev: Pickup/Dropoff Map Links intact in RT', rtLinkOk === WATCHED_COUNT, `w=${w} s=${slot} ${rtLinkOk}/20`);
  mark(`02-20dev: RT DispatchOffer (${dispatchType})`, rtOffOk === WATCHED_COUNT, `w=${w} s=${slot} ${rtOffOk}/20`);
  mark(`02-20dev: FCM SYNC_ORDER (${dispatchType})`, fcmOk === WATCHED_COUNT, `w=${w} s=${slot} ${fcmOk}/20`);
  mark('02-20dev: SessionEventGate acceptsPush', gateOk === WATCHED_COUNT, `w=${w} s=${slot} ${gateOk}/20`);
  mark(`02-20dev: Popup & Overlay Gate (${dispatchType})`, popupOk === WATCHED_COUNT, `w=${w} s=${slot} ${popupOk}/20`);
  mark(`02-20dev: Animated Icon Gate (${dispatchType})`, animOk === WATCHED_COUNT, `w=${w} s=${slot} ${animOk}/20`);

  const audioReaders = [acceptor, bystanders[0], bystanders[5], bystanders[12]];
  const dlResults = await Promise.all(audioReaders.map((d) => downloadAudio(d.token, audioFileId)));
  mark('03-audio: 4 watched devices download 48KB M4A ok', dlResults.every(Boolean), `w=${w} s=${slot} ok=${dlResults.filter(Boolean).length}/4`);

  if (!isDistance) {
    await waitFor(() => ((fcmSyncByOrder.get(id)?.size || 0) >= 300 ? true : null), 10000, 150);
  }
  const fleetSync = fcmSyncByOrder.get(id)?.size || 0;
  if (!isDistance) {
    mark('02-fleet: Global SYNC_ORDER fan-out >= 295/300', fleetSync >= 295, `w=${w} s=${slot} fleetSync=${fleetSync}`);
  } else {
    mark('02-fleet: Distance D1 scoped to nearby 20 (not 280 far)', fleetSync === WATCHED_COUNT, `w=${w} s=${slot} fleetSync=${fleetSync}`);
  }

  // 3) Cancel Pending / Freeze (Wave 8)
  if (mode === 'cancel_pending') {
    const c = await bo(creator.token, 'CANCEL_ORDER', { orderId: id });
    mark(`08-cancel-pending: CANCEL_ORDER (${dispatchType}) ok`, c.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(c.body)}`);
    const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === creator.userId), 12000);
    const fcmSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === staff.userId), 12000);
    mark('08-cancel-pending: FCM ORDER_CANCELLED -> creator & staff', Boolean(fcmCr && fcmSt), `w=${w} s=${slot}`);
    await waitFor(() => watched.every((d) => findFcm((f) => f.data.orderId === id && ['ORDER_CANCELLED', 'ORDER_UNAVAILABLE'].includes(f.data.action) && f.data.recipientUserId === d.userId)) ? true : null, 12000, 200);
    const disCnt = watched.filter((d) => findFcm((f) => f.data.orderId === id && ['ORDER_CANCELLED', 'ORDER_UNAVAILABLE'].includes(f.data.action) && f.data.recipientUserId === d.userId)).length;
    mark(`08-cancel-pending: Popup-dismiss FCM all 20/20 (${dispatchType})`, disCnt === WATCHED_COUNT, `w=${w} s=${slot} got=${disCnt}/20`);
    return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk: disCnt, fleetSync, ok: true };
  }

  if (mode === 'freeze') {
    const fr = await bo(creator.token, 'SET_ORDER_FREEZE', { orderId: id });
    mark('08-freeze: SET_ORDER_FREEZE ok', fr.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(fr.body)}`);
    const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_FROZEN' && f.data.recipientUserId === creator.userId), 12000);
    const fcmSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_FROZEN' && f.data.recipientUserId === staff.userId), 12000);
    mark('08-freeze: FCM ORDER_FROZEN -> creator & staff', Boolean(fcmCr && fcmSt), `w=${w} s=${slot}`);
    // Verify FREEZE_NOTI Top Banner RT reaches all 20 watched devices (policy.js banner fix!)
    await waitFor(() => watched.every((d) => findRt((e) => e.userId === d.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('FREEZE_NOTI|') && e.ts >= now)) ? true : null, 12000, 200);
    const frzBannerCnt = watched.filter((d) => findRt((e) => e.userId === d.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('FREEZE_NOTI|') && e.ts >= now)).length;
    mark('08-freeze: Top Banner RT (FREEZE_NOTI) all 20/20 watched devices', frzBannerCnt === WATCHED_COUNT, `w=${w} s=${slot} got=${frzBannerCnt}/20`);
    return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk: 20, fleetSync, ok: true };
  }

  // 4) Accept + 19/19 Watched Bystander Popup Dismiss (ORDER_UNAVAILABLE) + Auto order_accepted system msg w/ GPS link
  const acc = await acceptWhenReady(acceptor, id);
  mark(`04-accept: ACCEPT_ORDER (${dispatchType}) ok`, acc.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(acc.body)}`);
  if (!acc.body?.ok) return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk: 0, fleetSync, ok: false };
  const accRow = await waitOrderStatus(id, 'accepted', 25000);
  mark('04-accept: status=accepted published in DB', Boolean(accRow), `w=${w} s=${slot}`);

  const rtAccCr = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'accepted'), 12000);
  const fcmAccCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_ACCEPTED' && f.data.recipientUserId === creator.userId), 12000);
  const fcmAccSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_ACCEPTED' && f.data.recipientUserId === staff.userId), 12000);
  mark('04-accept: Creator RT + Creator/Staff FCM ORDER_ACCEPTED', Boolean(rtAccCr && fcmAccCr && fcmAccSt), `w=${w} s=${slot} rt=${Boolean(rtAccCr)} cr=${Boolean(fcmAccCr)} st=${Boolean(fcmAccSt)}`);

  // Call ORDER_SYSTEM_EVENT(accepted) like Android PrivateChatSystemEventCoordinator after claim publishes
  const evAcc = await bo(acceptor.token, 'ORDER_SYSTEM_EVENT', { orderId: id, event: 'accepted', acceptanceLat: acceptor.lat, acceptanceLng: acceptor.lng });
  const sysAcc = await waitFor(() => one(`SELECT text, type FROM app."ChatMessage" WHERE "channelId"=$1 AND type='order_accepted' AND "senderId"='system' LIMIT 1`, [id]), 8000);
  mark('04-accept: Auto System Msg (order_accepted + GPS Map Link)', evAcc.body?.ok === true && Boolean(sysAcc && String(sysAcc.text).includes('https://maps.google.com/?q=')), `w=${w} s=${slot} ok=${evAcc.body?.ok}`);

  await waitFor(() => bystanders.every((b) => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_UNAVAILABLE' && f.data.recipientUserId === b.userId)) ? true : null, 15000, 200);
  const dismissOk = bystanders.filter((b) => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_UNAVAILABLE' && f.data.recipientUserId === b.userId)).length;
  mark('04-accept: 19/19 Watched bystanders Popup-dismiss FCM (ORDER_UNAVAILABLE)', dismissOk === bystanders.length, `w=${w} s=${slot} ${dismissOk}/19`);

  // 5) Cancel Accepted Finance Audit (Wave 9: COMPENSATE_2000, DEDUCT_COMMISSIONS, NO_FEE)
  if (mode.startsWith('cancel_')) {
    const choice = mode === 'cancel_comp2000' ? 'COMPENSATE_2000' : mode === 'cancel_deduct' ? 'DEDUCT_COMMISSIONS' : 'NO_FEE';
    const crBefore = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [creator.id])).balance);
    const drBefore = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [acceptor.id])).balance);
    const prev = await bo(staff.token, 'STAFF_CANCEL_FINANCE_PREVIEW', { orderId: id });
    const expApp = Number(prev.body?.result?.appCommission ?? 0);
    const expAdm = Number(prev.body?.result?.adminCommission ?? 0);
    const res = await bo(staff.token, 'STAFF_CANCEL_ORDER_WITH_FINANCE', {
      orderId: id, financeChoice: choice, expectedAppCommission: expApp, expectedAdminCommission: expAdm,
    });
    mark(`09-cancel-finance: ${choice} API ok`, res.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(res.body)}`);

    const crAfter = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [creator.id])).balance);
    const drAfter = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [acceptor.id])).balance);
    const crDelta = crAfter - crBefore;
    const drDelta = drAfter - drBefore;
    if (choice === 'COMPENSATE_2000') {
      mark('09-cancel-finance: COMPENSATE_2000 exact Kyat (Cr -2000, Dr +2000)', crDelta === -2000 && drDelta === 2000, `crDelta=${crDelta} drDelta=${drDelta}`);
      expectedTotalCreatorBalanceDelta -= 2000;
      expectedTotalDriverBalanceDelta += 2000;
    } else if (choice === 'DEDUCT_COMMISSIONS') {
      const wantDed = -(expApp + expAdm);
      mark('09-cancel-finance: DEDUCT_COMMISSIONS exact Kyat', crDelta === 0 && drDelta === wantDed, `crDelta=${crDelta} drDelta=${drDelta} want=${wantDed}`);
      expectedTotalDriverBalanceDelta += wantDed;
    } else {
      mark('09-cancel-finance: NO_FEE exact Kyat (0 / 0)', crDelta === 0 && drDelta === 0, `crDelta=${crDelta} drDelta=${drDelta}`);
    }
    const fcmDrv = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === acceptor.userId), 12000);
    const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === creator.userId), 12000);
    const fcmFin = await waitFor(() => findFcm((f) => f.data.chatCategory === 'support_chats' && f.data.chatChannelId === acceptor.phone && f.data.recipientUserId === acceptor.userId && f.ts >= now), 12000);
    const rtCanDrv = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('CANCEL_NOTI|') && String(e.doc?.text || '').includes(acceptor.phone) && e.ts >= now), 12000);
    const rtCanSt = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('CANCEL_NOTI|') && e.ts >= now), 12000);
    mark('09-cancel-finance: FCM ORDER_CANCELLED + Finance Notice + CANCEL_NOTI Banner RT', Boolean(fcmDrv && fcmCr && fcmFin && rtCanDrv && rtCanSt), `w=${w} s=${slot} drv=${Boolean(fcmDrv)} cr=${Boolean(fcmCr)} fin=${Boolean(fcmFin)} rtDrv=${Boolean(rtCanDrv)} rtSt=${Boolean(rtCanSt)}`);
    return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk, fleetSync, ok: true };
  }

  // 6) Private Chat Full Suite (Text + Map Link + Voice M4A + Bell + Admin Escalation)
  const chatLinkText = `MP-W${w + 1}S${slot + 1} Pickup pin: ${pickupLink}`;
  const m1 = await sendChat(creator, { category: 'private_messages', channelId: id, text: chatLinkText });
  const rtM1 = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.docId === m1.id && e.doc?.text === chatLinkText), 12000);
  const fcmM1 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.body?.includes(pickupLink)), 12000);
  mark('05-chat: Creator->Driver Text+MapLink POST+RT+FCM', m1.status < 300 && Boolean(rtM1 && fcmM1), `w=${w} s=${slot} rt=${Boolean(rtM1)} fcm=${Boolean(fcmM1)}`);

  const m2 = await sendChat(acceptor, { category: 'private_messages', channelId: id, text: `Driver MW${acceptor.idx} coming W${w + 1}S${slot + 1}` });
  const rtM2 = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'ChatMessage' && e.docId === m2.id), 12000);
  const fcmM2 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes(`W${w + 1}S${slot + 1}`)), 12000);
  mark('05-chat: Driver->Creator Text POST+RT+FCM', m2.status < 300 && Boolean(rtM2 && fcmM2), `w=${w} s=${slot}`);

  if (slot === 0) {
    const vId = `mp30-v-${id.replace(/-/g, '').slice(0, 15)}`;
    const vUrl = await uploadAudio(creator.token, vId);
    const vm = await sendChat(creator, { category: 'private_messages', channelId: id, text: '', type: 'audio', audioBase64: vUrl });
    const rtV = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.docId === vm.id), 12000);
    const fcmV = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && (f.data.tag === `chat:${vm.id}` || f.data.body?.includes('အသံ'))), 12000);
    const dlV = vUrl ? await downloadAudio(acceptor.token, vId) : false;
    mark('05-chat-voice: Private Voice M4A POST+RT+FCM+Download', Boolean(vUrl && vm.status < 300 && rtV && fcmV && dlV), `w=${w} s=${slot} rt=${Boolean(rtV)} fcm=${Boolean(fcmV)} dl=${dlV}`);
  }

  if (slot === 1) {
    const bell = await bo(creator.token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
    const fcmBell = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.chatMessageType === 'chat_bell'), 12000);
    mark('05-chat-bell: CHAT_BELL_V1 + FCM chatMessageType=chat_bell', bell.body?.ok === true && Boolean(fcmBell), `w=${w} s=${slot}`);
  }

  const doEsc = slot === 2 && (w === 0 || w === 3 || w === 6);
  if (doEsc) {
    const esc = await bo(acceptor.token, 'PRIVATE_CHAT_REQUEST_ADMIN', { orderId: id });
    const fcmEsc = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === staff.userId && f.data.chatMessageType === 'admin_connect_request'), 12000);
    const rtNotiSt = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ChatMessage' && String(e.doc?.text || '').startsWith(`ADMIN_CHAT_REQ|${id}|`)), 8000);
    const leaked = bystanders.some((b) => findRt((e) => e.userId === b.userId && e.collection === 'ChatMessage' && String(e.doc?.text || '').startsWith(`ADMIN_CHAT_REQ|${id}|`)));
    const list1 = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
    const inList1 = Array.isArray(list1.body?.result?.escalations) && list1.body.result.escalations.some((e) => e.orderId === id);
    const stRep = await sendChat(staff, { category: 'private_messages', channelId: id, text: `MP Admin helping W${w + 1}` });
    const fcmStDrv = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.body?.includes(`MP Admin helping W${w + 1}`)), 12000);
    const fcmStCr = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes(`MP Admin helping W${w + 1}`)), 12000);
    const stBell = await bo(staff.token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
    mark('05-admin-esc: Request + Staff FCM/Noti + 0 Driver Leaks + Live Reply + Bell',
      esc.body?.ok === true && Boolean(fcmEsc && rtNotiSt && !leaked && inList1 && stRep.status < 300 && fcmStDrv && fcmStCr && stBell.body?.ok),
      `w=${w} esc=${esc.body?.ok} fcm=${Boolean(fcmEsc)} noti=${Boolean(rtNotiSt)} leaked=${leaked} inList=${inList1} rep=${Boolean(fcmStDrv && fcmStCr)} bell=${stBell.body?.ok}`);
  }

  // 7) Server-Authored Auto System Messages (ORDER_SYSTEM_EVENT arrived + Arrival Cancel Lock + START_ORDER auto trip_departed)
  const arr = await bo(acceptor.token, 'ORDER_SYSTEM_EVENT', { orderId: id, event: 'arrived' });
  const rtArr = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'ChatMessage' && e.doc?.channelId === id && e.doc?.type === 'driver_arrived'), 12000);
  const fcmArr = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes('ရောက်ရှိ')), 12000);
  mark('06-sysmsg: ORDER_SYSTEM_EVENT(arrived + GPS link) RT+FCM', arr.body?.ok === true && Boolean(rtArr && fcmArr && String(rtArr.doc?.text || '').includes('https://maps.google.com/?q=')), `w=${w} s=${slot} ok=${arr.body?.ok} rt=${Boolean(rtArr)} fcm=${Boolean(fcmArr)}`);

  if (slot === 0 && (w === 0 || w === 4)) {
    const blocked = await bo(creator.token, 'CANCEL_ORDER', { orderId: id }, true);
    mark('06-sysmsg: Cancel locked after driver_arrived', blocked.body?.ok === false && blocked.body?.code === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED', `w=${w} got=${JSON.stringify(blocked.body)}`);
  }

  const st = await bo(acceptor.token, 'START_ORDER', { orderId: id });
  mark('06-start: START_ORDER ok', st.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(st.body)}`);
  if (!st.body?.ok) return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk, fleetSync, ok: false };

  // Mingalarpar START_ORDER auto-creates trip_departed system message; Creator receives role-specific trip_departed_notice_v140 FCM!
  const rtDep = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'ChatMessage' && e.doc?.channelId === id && e.doc?.type === 'trip_departed'), 12000);
  const fcmDep = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && ['trip_departed', 'trip_departed_notice_v140'].includes(f.data.chatMessageType)), 12000);
  mark('06-sysmsg: Auto trip_departed on START_ORDER RT+FCM', Boolean(rtDep && fcmDep), `w=${w} s=${slot} rt=${Boolean(rtDep)} fcm=${Boolean(fcmDep)}`);

  // 8) Finish (SETTLE_TRIP -> auto trip_completed + status=completed) + Exact Kyat-for-Kyat UserAccount & Coin Audit!
  const drBeforeRow = await one(`SELECT balance, "coinBalance" FROM app."UserAccount" WHERE "$id"=$1`, [acceptor.id]);
  const drBefore = Number(drBeforeRow.balance);
  const drCoinBefore = Number(drBeforeRow.coinBalance || 0);
  const crBefore = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [creator.id])).balance);
  const ord = await one(`SELECT "appCommission","adminOrderCommission","serviceFee","visibleOrderId","orderDisplayIdV2" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
  const trip = tripFor(id, acceptor, {
    isManualTrip: false, isAdminOrder: false,
    adminOrderCommission: Number(ord.adminOrderCommission || 0),
    appCommission: Number(ord.appCommission || 0),
    serviceFee: Number(ord.serviceFee || 0),
    visibleOrderId: ord.orderDisplayIdV2 || ord.visibleOrderId || '',
  }, await pricing(id));
  trip.cost = trip.startFare + trip.distanceFare + trip.serviceFee;

  const settled = await settle(acceptor.token, acceptor.dev, trip);
  mark('07-finish: SETTLE_TRIP ok', settled.body?.ok === true, `w=${w} s=${slot} ${JSON.stringify(settled.body)}`);
  const doneRow = await waitOrderStatus(id, 'completed', 12000);
  mark('07-finish: RideOrder status=completed in DB', Boolean(doneRow), `w=${w} s=${slot}`);

  if (doEsc) {
    const listAfter = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
    const gone = Array.isArray(listAfter.body?.result?.escalations) && !listAfter.body.result.escalations.some((e) => e.orderId === id);
    mark('05-admin-esc: Disappears immediately on Complete', gone, `w=${w}`);
  }

  // Exact UserAccount.balance (driver & creator) + coinBalance (+100) + TripRecord + WalletHistory + auto trip_completed msg!
  const drAfterRow = await one(`SELECT balance, "coinBalance" FROM app."UserAccount" WHERE "$id"=$1`, [acceptor.id]);
  const drAfter = Number(drAfterRow.balance);
  const drCoinAfter = Number(drAfterRow.coinBalance || 0);
  const crAfter = Number((await one(`SELECT balance FROM app."UserAccount" WHERE "$id"=$1`, [creator.id])).balance);
  const wantDrDeduct = Number(ord.appCommission || 0) + Number(ord.serviceFee || 0);
  const wantCrCredit = Number(ord.serviceFee || 0);
  const tripRow = await one(`SELECT "appCommission","serviceFee",cost,"driverId" FROM app."TripRecord" WHERE "customId"=$1`, [id]);
  const whRow = await one(`SELECT amount, type FROM app."WalletHistory" WHERE "userId"=$1 AND "timestamp">=$2 ORDER BY "timestamp" DESC LIMIT 1`, [acceptor.userId, now]);
  expectedTotalDriverBalanceDelta -= wantDrDeduct;
  expectedTotalDriverCoinDelta += COIN_PER_TRIP;
  expectedTotalCreatorBalanceDelta += wantCrCredit;

  mark('07-wallet: Driver UserAccount.balance exact Kyat deduction', (drAfter - drBefore) === -wantDrDeduct, `w=${w} s=${slot} delta=${drAfter - drBefore} want=-${wantDrDeduct}`);
  mark('07-wallet: Driver UserAccount.coinBalance exact +100 reward', (drCoinAfter - drCoinBefore) === COIN_PER_TRIP, `w=${w} s=${slot} delta=${drCoinAfter - drCoinBefore}`);
  mark('07-wallet: Creator UserAccount.balance exact Kyat credit', (crAfter - crBefore) === wantCrCredit, `w=${w} s=${slot} delta=${crAfter - crBefore} want=+${wantCrCredit}`);
  mark('07-wallet: TripRecord + WalletHistory persisted accurately', Boolean(tripRow && Number(tripRow.appCommission) === Number(ord.appCommission) && Number(tripRow.cost) === trip.cost && whRow), `w=${w} s=${slot}`);

  const rtCompMsg = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'ChatMessage' && e.doc?.channelId === id && e.doc?.type === 'trip_completed'), 12000);
  const rtDone = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'completed'), 12000);
  const fcmWallet = await waitFor(() => findFcm((f) => f.data.action === 'WALLET_EVENT' && f.data.recipientUserId === acceptor.userId && f.ts >= now), 12000);
  mark('07-finish: RT completed + Auto trip_completed + WALLET_EVENT FCM', Boolean(rtDone && rtCompMsg && fcmWallet), `w=${w} s=${slot} rt=${Boolean(rtDone)} msg=${Boolean(rtCompMsg)} wal=${Boolean(fcmWallet)}`);

  return { w, slot, dispatchType, mode, heardFcm: fcmOk, heardRt: rtOrdOk, offers: offerUids.size, popupOk, dismissOk, fleetSync, ok: true };
}

// ------------------------------------------------------------------ 8. Manual Trips + Support Chat + ActiveDriver Checks
async function runManualAndSystemChecks() {
  const admAccBeforeRow = await one(`SELECT balance FROM app."AdminCommissionAccountV2" WHERE "$id"='global'`);
  const admAccBefore = Number(admAccBeforeRow?.balance || 0);
  let manualAdmSum = 0;
  for (let m = 0; m < 5; m++) {
    const drv = watched[m];
    const id = `mp30-man-${m}-${Date.now().toString(36)}`;
    const balRowBefore = await one(`SELECT balance, "coinBalance" FROM app."UserAccount" WHERE "$id"=$1`, [drv.id]);
    const balBefore = Number(balRowBefore.balance);
    const coinBefore = Number(balRowBefore.coinBalance || 0);
    const cr = await bo(drv.token, 'CREATE_MANUAL_TRIP', {
      orderDocumentId: id, operationKey: `manual:${id}`, mode: 'meter',
      specialPriceClientVersion: 1, dongPrice: 0, driverName: `WATCHED DRV ${drv.idx}`, carNo: `MW-${String(drv.idx).padStart(2, '0')}`,
    });
    mark('10-manual: CREATE_MANUAL_TRIP ok', cr.body?.ok === true, `m=${m} ${JSON.stringify(cr.body)}`);
    if (!cr.body?.ok) continue;
    const ord = await one(`SELECT "adminOrderCommission","appCommission","timestamp" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    const admC = Number(ord?.adminOrderCommission || 0);
    const appC = Number(ord?.appCommission || 0);
    const tripId = `manual:${drv.userId}:${ord?.timestamp}`;
    const trip = tripFor(tripId, drv, {
      isManualTrip: true, isAdminOrder: true, adminOrderCommission: admC, appCommission: appC,
      visibleOrderId: cr.body.result?.displayId || '', rideOrderId: id,
    }, await pricing(id));
    trip.cost = trip.startFare + trip.distanceFare + admC;
    const st = await settle(drv.token, drv.dev, trip);
    const fin = await bo(drv.token, 'FINISH_MANUAL_TRIP', { orderId: id });
    const balRowAfter = await one(`SELECT balance, "coinBalance" FROM app."UserAccount" WHERE "$id"=$1`, [drv.id]);
    const balAfter = Number(balRowAfter.balance);
    const coinAfter = Number(balRowAfter.coinBalance || 0);
    const settledTripDocId = st.body?.result?.tripDocumentId || st.body?.tripDocumentId || '';
    const tripRow = await one(`SELECT "$id" FROM app."TripRecord" WHERE "$id"=$1 OR "customId"=$2 OR "customId"=$3 LIMIT 1`, [settledTripDocId, tripId, id]);
    const gone = !(await one(`SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1`, [id]));
    expectedTotalDriverBalanceDelta -= (appC + admC);
    expectedTotalDriverCoinDelta += COIN_PER_TRIP;
    manualAdmSum += admC;
    mark('10-manual: SETTLE + FINISH + exact balance + coin +100 + TripRecord + cleanup',
      st.body?.ok === true && fin.body?.ok === true && (balAfter - balBefore) === -(appC + admC) && (coinAfter - coinBefore) === COIN_PER_TRIP && Boolean(tripRow && gone),
      `m=${m} st=${st.body?.ok} fin=${fin.body?.ok} bal=${balAfter - balBefore} coin=${coinAfter - coinBefore} trip=${Boolean(tripRow)} gone=${gone}`);
  }
  const admAccAfterRow = await one(`SELECT balance FROM app."AdminCommissionAccountV2" WHERE "$id"='global'`);
  const admAccAfter = Number(admAccAfterRow?.balance || 0);
  mark('10-manual: AdminCommissionAccountV2 (global) exact increment', (admAccAfter - admAccBefore) === manualAdmSum, `delta=${admAccAfter - admAccBefore} want=+${manualAdmSum}`);

  // Support Chat (Driver <-> Staff)
  const s1 = await sendChat(watched[0], { category: 'support_chats', channelId: watched[0].phone, text: 'MP Support ping W0' });
  const rtS1 = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ChatMessage' && e.docId === s1.id), 10000);
  const fcmS1 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatCategory === 'support_chats' && f.data.recipientUserId === staff.userId && f.data.body?.includes('MP Support ping W0')), 10000);
  const s2 = await sendChat(staff, { category: 'support_chats', channelId: watched[0].phone, text: 'MP Staff reply W0' });
  const rtS2 = await waitFor(() => findRt((e) => e.userId === watched[0].userId && e.collection === 'ChatMessage' && e.docId === s2.id), 10000);
  const fcmS2 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatCategory === 'support_chats' && f.data.recipientUserId === watched[0].userId && f.data.body?.includes('MP Staff reply W0')), 10000);
  mark('11-support: Driver<->Staff Support Chat POST+RT+FCM', s1.status < 300 && s2.status < 300 && Boolean(rtS1 && fcmS1 && rtS2 && fcmS2), 'support chat');

  // Active Driver GPS RT -> Staff + ACTIVE_USERS + DISPATCH_MY_OFFERS + ANNOUNCEMENT_LIST
  const gpsTs = Date.now();
  const gp = await reqJson(`${DOCS}/ActiveDriverLocation/documents/mp30-lw-0`, {
    method: 'PATCH', token: watched[0].token, body: { data: { lat: PICK.lat + 0.0005, lng: PICK.lng + 0.0005, bearing: 77, lastUpdated: gpsTs } },
  });
  const rtGps = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ActiveDriverLocation' && e.docId === 'mp30-lw-0' && Number(e.doc?.lastUpdated || 0) === gpsTs), 10000);
  const actU = await bo(staff.token, 'ACTIVE_USERS', {});
  const myOff = await bo(watched[0].token, 'DISPATCH_MY_OFFERS', {});
  const ann = await bo(watched[0].token, 'ANNOUNCEMENT_LIST', {});
  mark('12-gps-active: GPS PATCH + RT -> Staff + ACTIVE_USERS + OFFERS + ANNOUNCEMENT',
    gp.status < 300 && Boolean(rtGps) && actU.body?.ok === true && myOff.body?.ok === true && ann.body?.ok === true,
    `gp=${gp.status} rtGps=${Boolean(rtGps)} act=${actU.body?.ok} off=${myOff.body?.ok} ann=${ann.body?.ok}`);
}

// ------------------------------------------------------------------ 9. Main Orchestrator
const t0 = Date.now();
const totalDrivers = WATCHED_COUNT + BG_COUNT;
console.log(`MINGALARPAR FULL 300x20 AUDIT | ${totalDrivers} Active Drivers (${WATCHED_COUNT} Watched Devices + ${BG_COUNT} Background) | ${WAVES} Waves x ${PER_WAVE} Simultaneous = ${WAVES * PER_WAVE} Orders (Global + Distance D1)`);
await seedAll();

await loginAndRegister(staff);
for (const cr of creators) await loginAndRegister(cr);
await poolRun(watched, 10, loginAndRegister);
await poolRun(bgDrivers, 20, loginAndRegister);
console.log(`logged in ${totalDrivers} drivers + 3 creators + 1 staff in ${((Date.now() - t0) / 1000).toFixed(1)}s`);

const staleTok = await one(`SELECT "fcmToken" FROM app."UserAccount" WHERE "$id"='mp30-old-0'`);
mark('00-login: Fresh-login cleared duplicate fcmToken on stale account', !staleTok?.fcmToken, `stale="${staleTok?.fcmToken || ''}"`);

await openWatchedWs(staff, ['RideOrder', 'DispatchOffer', 'ChatMessage', 'ActiveDriverLocation']);
for (const cr of creators) await openWatchedWs(cr, ['RideOrder', 'DispatchOffer', 'ChatMessage', 'UserAccount', 'WalletHistory']);
await Promise.all(watched.map((w) => openWatchedWs(w, ['RideOrder', 'DispatchOffer', 'ChatMessage', 'UserAccount', 'WalletHistory'])));

const bgCh = ['RideOrder', 'ChatMessage', 'ActiveDriverLocation', 'DispatchOffer'].map((c) => `databases.${DBID}.collections.${c}.documents`);
const bgTokens = bgDrivers.map((b) => b.token);
const wsThreads = await Promise.all([0, 1, 2].map((t) => new Promise((res) => {
  const worker = new Worker(new URL('./load-ws-worker.js', import.meta.url), {
    workerData: { tokens: bgTokens.filter((_, i) => i % 3 === t), wsTarget: WS_TARGET, channels: bgCh },
  });
  worker.once('message', (m) => res({ worker, ...m }));
})));
const bgWsOpen = wsThreads.reduce((a, r) => a + r.open, 0);
console.log(`realtime open: ${watchedSockets.length}/24 watched+staff+creators, ${bgWsOpen}/${BG_COUNT} background = ${watchedSockets.length + bgWsOpen} live WS sockets`);
mark('00-realtime: All 300+ WebSocket connections open', watchedSockets.length === 24 && bgWsOpen === BG_COUNT, `w=${watchedSockets.length} bg=${bgWsOpen}`);

const loops = [
  ...watched.map((w) => driverBgLoop(w, true)),
  ...bgDrivers.map((b) => driverBgLoop(b, false)),
];
await sleep(5000);
const onlineBefore = Number((await one(`SELECT count(*) FROM app."ActiveDriverLocation" WHERE ("$id" LIKE 'mp30-lw-%' OR "$id" LIKE 'mp30-lb-%') AND "lastUpdated" > $1`, [Date.now() - 120000])).count);
mark('00-gps: All 300/300 Active Drivers online with fresh GPS before Wave 1', onlineBefore === totalDrivers, `online=${onlineBefore}/${totalDrivers}`);

const settings = await one(`SELECT "appCommission","adminOrderFee" FROM app."AppSettings" LIMIT 1`) || {};
const watchedBalSumBefore = Number((await one(`SELECT sum(balance)::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-w-%'`)).s);
const watchedCoinSumBefore = Number((await one(`SELECT sum(coalesce("coinBalance",0))::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-w-%'`)).s);
const creatorBalSumBefore = Number((await one(`SELECT sum(balance)::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-cr-%'`)).s);

for (let w = 0; w < WAVES; w++) {
  const wt0 = Date.now();
  const res = await Promise.all([0, 1, 2].map((slot) => runWaveOrder(w, slot, settings)));
  const wSec = ((Date.now() - wt0) / 1000).toFixed(1);
  waveMatrix.push({ wave: w + 1, sec: wSec, orders: res });
  const summary = res.map((r) => `${r.dispatchType[0]}:${r.mode.slice(0, 6)}(fcm=${r.heardFcm}/20,rt=${r.heardRt}/20,pop=${r.popupOk}/20,fleet=${r.fleetSync})`).join(' | ');
  console.log(`  Wave ${String(w + 1).padStart(2)}/${WAVES} (${wSec}s): ${summary}`);
}

await runManualAndSystemChecks();
await sleep(2500);

const onlineAfter = Number((await one(`SELECT count(*) FROM app."ActiveDriverLocation" WHERE ("$id" LIKE 'mp30-lw-%' OR "$id" LIKE 'mp30-lb-%') AND "lastUpdated" > $1`, [Date.now() - 60000])).count);
mark('12-gps-active: All 300/300 Active Drivers still online at end', onlineAfter === totalDrivers, `online=${onlineAfter}/${totalDrivers}`);

const watchedBalSumAfter = Number((await one(`SELECT sum(balance)::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-w-%'`)).s);
const watchedCoinSumAfter = Number((await one(`SELECT sum(coalesce("coinBalance",0))::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-w-%'`)).s);
const creatorBalSumAfter = Number((await one(`SELECT sum(balance)::bigint s FROM app."UserAccount" WHERE "$id" LIKE 'mp30-cr-%'`)).s);
mark('13-reconcile: Global Watched-20 UserAccount.balance delta exact Kyat',
  (watchedBalSumAfter - watchedBalSumBefore) === expectedTotalDriverBalanceDelta,
  `actual=${watchedBalSumAfter - watchedBalSumBefore} expected=${expectedTotalDriverBalanceDelta}`);
mark('13-reconcile: Global Watched-20 UserAccount.coinBalance exact (+100/trip)',
  (watchedCoinSumAfter - watchedCoinSumBefore) === expectedTotalDriverCoinDelta,
  `actual=${watchedCoinSumAfter - watchedCoinSumBefore} expected=${expectedTotalDriverCoinDelta}`);
mark('13-reconcile: Global Creator UserAccount.balance delta exact Kyat',
  (creatorBalSumAfter - creatorBalSumBefore) === expectedTotalCreatorBalanceDelta,
  `actual=${creatorBalSumAfter - creatorBalSumBefore} expected=${expectedTotalCreatorBalanceDelta}`);

running = false;
await Promise.all(loops);
const bgWsDone = await Promise.all(wsThreads.map((r) => new Promise((res) => { r.worker.once('message', res); r.worker.postMessage('stop'); })));
for (const r of wsThreads) r.worker.terminate();
for (const ws of watchedSockets) try { ws.close(); } catch {}
captureServer.close();

// ------------------------------------------------------------------ 10. Final Detailed Report
const totalSecs = ((Date.now() - t0) / 1000).toFixed(1);
const bgWsEvents = bgWsDone.reduce((a, d) => a + d.events, 0);
const bgWsErrs = bgWsDone.reduce((a, d) => a + d.errors, 0);
const dbJobs = await one(`SELECT count(*) FILTER (WHERE dead_at IS NOT NULL) dead, count(*) FILTER (WHERE dead_at IS NULL AND run_at < now() - interval '1 minute') overdue FROM jobs`);

console.log(`\n=== MINGALARPAR 300x20 FULL PROCESS AUDIT SCORECARD (${WAVES} Waves x 3 Simultaneous = ${WAVES * PER_WAVE} Orders + 5 Manual in ${totalSecs}s) ===`);
console.log(`Active Drivers: ${onlineBefore}/${totalDrivers} before -> ${onlineAfter}/${totalDrivers} after | GPS PATCH ok=${bgOps.gpsOk} err=${bgOps.gpsErr} | HTTP total=${httpStats.total} 5xx/net_err=${httpStats.errors}`);
console.log(`Realtime: watched_events=${rtEvents.length} (ws_err=${watchedWsErrors}) | bg280_events=${bgWsEvents} (ws_err=${bgWsErrs})`);
console.log(`FCM Captured: total=${fcmTotal} | suppressed=${fcmSuppressed} | by action: ${[...fcmActions.entries()].sort((a, b) => b[1] - a[1]).map(([k, v]) => `${k}=${v}`).join(', ')}`);
if (fcmSuppressedSamples.length) console.log('  ! Suppressed samples:', JSON.stringify(fcmSuppressedSamples));
console.log(`Wallet Global Truth: Watched-20 balance delta=${watchedBalSumAfter - watchedBalSumBefore} Ks (expected ${expectedTotalDriverBalanceDelta} Ks) | coinBalance delta=+${watchedCoinSumAfter - watchedCoinSumBefore} (expected +${expectedTotalDriverCoinDelta}) | Creator balance delta=${creatorBalSumAfter - creatorBalSumBefore} Ks (expected ${expectedTotalCreatorBalanceDelta} Ks)`);

const allOrdersFlat = waveMatrix.flatMap((w) => w.orders);
const totalDeviceSlots = allOrdersFlat.length * WATCHED_COUNT;
const heardFcmSlots = allOrdersFlat.reduce((a, r) => a + r.heardFcm, 0);
const heardRtSlots = allOrdersFlat.reduce((a, r) => a + r.heardRt, 0);
const popupSlots = allOrdersFlat.reduce((a, r) => a + r.popupOk, 0);
console.log(`\n20-DEVICE ORDER RECEPTION MATRIX (30 orders x 20 watched devices = ${totalDeviceSlots} device-order slots):`);
console.log(`  FCM SYNC_ORDER received : ${heardFcmSlots}/${totalDeviceSlots} (${(heardFcmSlots * 100 / totalDeviceSlots).toFixed(2)}%)`);
console.log(`  RT RideOrder received   : ${heardRtSlots}/${totalDeviceSlots} (${(heardRtSlots * 100 / totalDeviceSlots).toFixed(2)}%)`);
console.log(`  Android Popup/Overlay OK: ${popupSlots}/${totalDeviceSlots} (${(popupSlots * 100 / totalDeviceSlots).toFixed(2)}%)`);

console.log('\n  ' + 'check'.padEnd(66) + '  pass   fail  rate');
let totalFail = 0;
for (const [name, c] of [...checks.entries()].sort()) {
  const tot = c.pass + c.fail;
  const pct = tot ? ((c.pass * 100) / tot).toFixed(1) : '0.0';
  const flag = c.fail > 0 ? '  <-- FAIL' : '';
  console.log('  ' + name.padEnd(66) + String(c.pass).padStart(6) + String(c.fail).padStart(7) + `  ${pct.padStart(5)}%${flag}`);
  if (c.fail > 0) {
    totalFail += c.fail;
    for (const s of c.samples) console.log(`      ✗ ${s}`);
  }
}
console.log(`\nDB jobs: dead=${dbJobs.dead}, overdue=${dbJobs.overdue}`);
const passed = totalFail === 0 && fcmSuppressed === 0 && watchedWsErrors === 0 && bgWsErrs === 0 && httpStats.errors === 0 && Number(dbJobs.dead) === 0;
console.log(passed ? '\nMINGALARPAR 300x20 FULL AUDIT: ALL PASSED' : `\nMINGALARPAR 300x20 FULL AUDIT: FOUND ${totalFail} CHECK FAILURES, ${fcmSuppressed} SUPPRESSED, ${httpStats.errors} HTTP ERR`);

await pool.end();
process.exit(passed ? 0 : 1);
