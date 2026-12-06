// DEDICATED FCM + NOTIFICATION + REALTIME + POPUP/ANIMATED END-TO-END AUDIT (60-100 continuous orders)
// Runs ONLY on an isolated *_test scratch database with PUSH_CAPTURE_URL=http://lt-gen:9099/fcm.
// Tests App Orders + Customer Orders (NO manual orders, NO active-user background load):
//   - Fresh-login same-device duplicate fcmToken takeover (verifying 0 suppressed-unbound-recipient)
//   - Order In (Create / DispatchOffer / Realtime / FCM SYNC_ORDER / Popup gate / Animated Button gate)
//   - Order Accept (Creator & Customer ORDER_ACCEPTED FCM + Customer Android ownOrder gate + Other driver Popup dismiss)
//   - Private Chat & Support Chat Messages (Creator<->Driver, Customer<->Driver, Driver/Customer<->Staff)
//   - Start / Arrived / Departed / Complete / Settle (lifecycle chatMessageType FCM + WALLET_EVENT + RT completed)
//   - Cancel Pending, Cancel Accepted (NO_FEE / COMPENSATE_2000 / DEDUCT_COMMISSIONS), Freeze/Ice
// Env: COMPANY=callme|mingalarpar, APP_ORDERS=40, CUSTOMERS=40, CONCURRENCY=4
import crypto from 'node:crypto';
import http from 'node:http';
import WebSocket from 'ws';
import { pool } from '../src/db.js';
import { hashProof } from '../src/credentials.js';

if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) {
  throw new Error('fcm-noti-audit only runs on a *_test database');
}
const COMPANY = process.env.COMPANY === 'mingalarpar' ? 'mingalarpar' : 'callme';
const MP = COMPANY === 'mingalarpar';
const DBID = MP ? 'mingalarpartaxi' : 'callmetaxi';
const TARGET = (process.env.TARGET || 'http://lt-api:8080').replace(/\/$/, '');
const WS_TARGET = (process.env.WS_TARGET || 'http://lt-realtime:8081').replace(/\/$/, '');
const APP_ORDERS = Number(process.env.APP_ORDERS || 40);
const CUSTOMER_ORDERS = Number(process.env.CUSTOMERS || 40);
const CONCURRENCY = Math.max(1, Math.min(8, Number(process.env.CONCURRENCY || 4)));

const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const SETTLE = '/v1/fn/callmetaxi-trip-settlement-v1';
const DOCS = `/v1/databases/${DBID}/collections`;
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = sha('fa-' + crypto.randomBytes(8).toString('hex'));
const sleep = (ms) => new Promise((r) => setTimeout(r, Math.max(0, ms)));
const op = (p) => `${p}:${crypto.randomUUID()}`;
const PICK = { lat: 16.8053, lng: 96.1561 };
const CLASS = 'EV';
const AUDIO_BYTES = (() => {
  const b = crypto.randomBytes(16 * 1024);
  Buffer.from([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x4d, 0x34, 0x41, 0x20, 0x00, 0x00, 0x00, 0x00, 0x4d, 0x34, 0x41, 0x20, 0x6d, 0x70, 0x34, 0x32]).copy(b, 0);
  return b;
})();

// ------------------------------------------------------------------ 1. In-test FCM Capture Server
const fcmDelivered = [];
const fcmSuppressed = [];
const captureServer = http.createServer((req, res) => {
  if (req.method === 'POST' && req.url === '/fcm') {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', () => {
      try {
        const evt = JSON.parse(raw);
        if (evt.kind === 'suppressed') {
          fcmSuppressed.push(evt);
        } else if (evt.kind === 'delivered' && evt.message) {
          fcmDelivered.push({
            ts: evt.ts || Date.now(),
            messageId: evt.messageId || '',
            token: evt.message.token || '',
            data: evt.message.data || {},
            android: evt.message.android || {},
          });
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
await new Promise((resolve) => captureServer.listen(9099, '0.0.0.0', resolve));

// ------------------------------------------------------------------ 2. Metrics / Scorecard
const checks = new Map();
const issues = [];
function mark(category, ok, detail = '') {
  let c = checks.get(category);
  if (!c) checks.set(category, c = { pass: 0, fail: 0, samples: [] });
  if (ok) c.pass++;
  else {
    c.fail++;
    if (detail && c.samples.length < 5) c.samples.push(detail);
    if (issues.length < 100) issues.push(`[${category}] ${detail}`);
  }
}

async function waitFor(fn, timeoutMs = 15000, stepMs = 150) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    const val = await fn();
    if (val) return val;
    await sleep(stepMs);
  }
  return await fn();
}

// ------------------------------------------------------------------ 3. HTTP / DB Helpers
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
     VALUES ($1,now(),now(),${keys.map((_, i) => '$' + (i + 2)).join(',')})
     ON CONFLICT ("$id") DO NOTHING`,
    [row.$id, ...keys.map((k) => row[k])]
  );
}
async function reqJson(path, { method = 'GET', body, token } = {}) {
  const r = await fetch(TARGET + path, {
    method,
    headers: { 'content-type': 'application/json', ...(token ? { 'x-callme-session': token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const j = await r.json().catch(() => ({}));
  return { status: r.status, body: j };
}
const bo = (token, action, extra = {}) =>
  reqJson(BO, { method: 'POST', token, body: { action, sessionToken: token, operationKey: op(action), ...extra } });
const settle = (token, deviceId, trip) =>
  reqJson(SETTLE, { method: 'POST', token, body: { action: 'SETTLE_TRIP', deviceId, sessionToken: token, trip } });

async function uploadAudio(token, fileId) {
  const form = new FormData();
  form.append('fileId', fileId);
  form.append('file', new Blob([AUDIO_BYTES], { type: 'audio/mp4' }), `${fileId}.m4a`);
  const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files`, {
    method: 'POST', headers: { 'x-callme-session': token }, body: form,
  });
  const j = await r.json().catch(() => ({}));
  if (r.status >= 200 && r.status < 300 && j.$id) {
    return `${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(j.$id)}/view?project=${MP ? 'mingalarpar' : 'callme'}`;
  }
  return '';
}

async function downloadAudio(token, fileId) {
  try {
    const r = await fetch(`${TARGET}/v1/storage/buckets/pickup_media_bucket/files/${encodeURIComponent(fileId)}/view`, {
      headers: { 'x-callme-session': token },
    });
    const buf = Buffer.from(await r.arrayBuffer());
    return r.status === 200
      && buf.length === AUDIO_BYTES.length
      && buf.subarray(4, 12).toString('ascii') === 'ftypM4A ';
  } catch {
    return false;
  }
}

// ------------------------------------------------------------------ 4. Seed Clean Audit Actors (isolated scratch DB only)
const NUM_DRIVERS = 12;
const NUM_CREATORS = 2;
const NUM_CUSTOMERS = 6;
const drivers = [];
const creators = [];
const customers = [];
let staff = null;

async function seedActors() {
  // Silence non-audit accounts in the SCRATCH DB so only our audit fleet receives offers/pushes.
  await pool.query(`UPDATE app."UserAccount" SET "fcmToken" = '' WHERE "$id" NOT LIKE 'fa-%'`);
  if (!MP) await pool.query(`UPDATE app."Customer" SET "fcmToken" = '' WHERE "$id" NOT LIKE 'fa-%'`);
  await pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated" = 0, role = 'offline' WHERE "$id" NOT LIKE 'fa-%'`);

  const stored = await hashProof(PASS);
  const now = Date.now();

  // Seed a stale account holding fa-d-0's exact FCM token BEFORE fa-d-0 fresh-logs in (tests unique token claim!).
  await insertRow('UserAccount', {
    $id: 'fa-old-0', phone: '0900885000', passcode: stored, role: 'Driver', userId: 'FAOLD0',
    name: 'OLD ACCOUNT', balance: 200000, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
    vehicleClass: CLASS, firstLogin: false, fcmToken: 'fcm-audit-tok-d-0',
  });

  // Staff
  staff = { id: 'fa-s-0', phone: '0900889000', userId: 'FAS0', role: 'Admin', fcmToken: 'fcm-audit-tok-s-0', dev: 'fa-dev-s-0' };
  await insertRow('UserAccount', {
    $id: staff.id, phone: staff.phone, passcode: stored, role: 'Admin', userId: staff.userId,
    name: 'AUDIT STAFF', balance: 200000, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
    vehicleClass: CLASS, firstLogin: false, fcmToken: '',
  });
  await insertRow('DriverProfile', { $id: 'fa-ps-0', phone: staff.phone, name: 'AUDIT STAFF', carNo: 'FA-S0', carType: CLASS, vehicleClass: CLASS, hasCng: false });

  // Drivers (near pickup)
  for (let i = 0; i < NUM_DRIVERS; i++) {
    const d = {
      idx: i, id: `fa-d-${i}`, phone: '0900887' + String(i).padStart(3, '0'), userId: `FAD${i}`,
      role: 'Driver', fcmToken: `fcm-audit-tok-d-${i}`, dev: `fa-dev-d-${i}`, busy: false,
    };
    drivers.push(d);
    await insertRow('UserAccount', {
      $id: d.id, phone: d.phone, passcode: stored, role: 'Driver', userId: d.userId,
      name: `AUDIT DRV ${i}`, balance: 500000, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
      vehicleClass: CLASS, firstLogin: false, fcmToken: '',
    });
    await insertRow('DriverProfile', { $id: `fa-pd-${i}`, phone: d.phone, name: `AUDIT DRV ${i}`, carNo: `FA-D${i}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insertRow('ActiveDriverLocation', {
      $id: `fa-ld-${i}`, phone: d.phone, role: 'Driver',
      lat: PICK.lat + (i - 5) * 0.0004, lng: PICK.lng + (i - 5) * 0.0004, bearing: 0, lastUpdated: now, isTracking: false,
    });
  }

  // Creators (order-posting drivers)
  for (let i = 0; i < NUM_CREATORS; i++) {
    const cr = {
      idx: i, id: `fa-cr-${i}`, phone: '0900886' + String(i).padStart(3, '0'), userId: `FACR${i}`,
      role: 'Driver', fcmToken: `fcm-audit-tok-cr-${i}`, dev: `fa-dev-cr-${i}`,
    };
    creators.push(cr);
    await insertRow('UserAccount', {
      $id: cr.id, phone: cr.phone, passcode: stored, role: 'Driver', userId: cr.userId,
      name: `AUDIT CREATOR ${i}`, balance: 500000, cashWallet: 0, bannedUntil: 0, currentDeviceId: '',
      vehicleClass: CLASS, firstLogin: false, fcmToken: '',
    });
    await insertRow('DriverProfile', { $id: `fa-pcr-${i}`, phone: cr.phone, name: `AUDIT CREATOR ${i}`, carNo: `FA-CR${i}`, carType: CLASS, vehicleClass: CLASS, hasCng: false });
    await insertRow('ActiveDriverLocation', {
      $id: `fa-lcr-${i}`, phone: cr.phone, role: 'Driver',
      lat: 16.95, lng: 96.3, bearing: 0, lastUpdated: now, isTracking: false,
    });
  }

  // Customers
  for (let i = 0; i < NUM_CUSTOMERS; i++) {
    const c = {
      idx: i, id: `fa-c-${i}`, phone: '0900888' + String(i).padStart(3, '0'), userId: `FAC${i}`,
      role: 'Customer', fcmToken: `fcm-audit-tok-c-${i}`, dev: `fa-dev-c-${i}`,
    };
    customers.push(c);
    const row = {
      $id: c.id, phone: c.phone, passcode: stored, role: 'Customer', userId: c.userId, customerId: c.userId,
      name: `AUDIT CUS ${i}`, bannedUntil: 0, currentDeviceId: '',
      walletBalance: 100000, customerTripBalance: 100000, firstLogin: false, fcmToken: '',
    };
    if (MP) await insertRow('UserAccount', { ...row, balance: 0, vehicleClass: '' });
    else await insertRow('Customer', row);
  }
}

async function loginAndRegisterFcm(actor) {
  const r = await reqJson(BO, {
    method: 'POST',
    body: { action: 'ISSUE_SESSION', phone: actor.phone, passcodeProof: PASS, deviceId: actor.dev, allowDeviceTakeover: true },
  });
  actor.token = r.body?.result?.sessionToken || '';
  actor.sessionStartedAt = Date.now();
  if (!actor.token) throw new Error(`Login failed for ${actor.userId}: ${JSON.stringify(r.body)}`);
  if (actor.role === 'Customer' && !MP) {
    const sync = await bo(actor.token, 'CUSTOMER_FCM_TOKEN_SYNC', { fcmToken: actor.fcmToken });
    mark('fresh-login: Customer FCM sync', sync.body?.ok === true, `${actor.userId}: ${JSON.stringify(sync.body)}`);
  } else {
    const patch = await reqJson(`${DOCS}/UserAccount/documents/${actor.id}`, {
      method: 'PATCH', token: actor.token, body: { data: { fcmToken: actor.fcmToken } },
    });
    mark('fresh-login: UserAccount FCM sync', patch.status >= 200 && patch.status < 300, `${actor.userId}: HTTP ${patch.status} ${JSON.stringify(patch.body)}`);
  }
}

// ------------------------------------------------------------------ 5. Real WebSocket Realtime Listeners
const rtEvents = [];
let wsErrors = 0;
const sockets = [];
function openRealtime(actor, collections) {
  return new Promise((resolve, reject) => {
    const qs = collections.map((c) => 'channels[]=' + encodeURIComponent(`databases.${DBID}.collections.${c}.documents`)).join('&');
    const url = WS_TARGET.replace(/^http/, 'ws') + `/v1/realtime?project=${MP ? 'mingalarpar' : 'callme'}&${qs}`;
    const ws = new WebSocket(url, { headers: { 'x-callme-session': actor.token } });
    let connected = false;
    ws.on('message', (buf) => {
      try {
        const msg = JSON.parse(String(buf));
        if (msg.type === 'connected' && !connected) {
          connected = true;
          sockets.push(ws);
          resolve(ws);
          return;
        }
        if (msg.type === 'event' && msg.data?.payload) {
          const events = msg.data.events || [];
          const primary = events[0] || '';
          const colMatch = primary.match(/\.collections\.([^.]+)\.documents\.([^.]+)\.(create|update|delete)/);
          rtEvents.push({
            ts: Date.now(),
            userId: actor.userId,
            collection: colMatch ? colMatch[1] : '',
            docId: colMatch ? colMatch[2] : (msg.data.payload.$id || ''),
            type: colMatch ? colMatch[3] : '',
            doc: msg.data.payload,
          });
        }
      } catch { wsErrors++; }
    });
    ws.on('error', (err) => { wsErrors++; if (!connected) reject(err); });
    setTimeout(() => { if (!connected) reject(new Error(`WS connect timeout for ${actor.userId}`)); }, 10000);
  });
}

// ------------------------------------------------------------------ 6. Android Client-Gate Simulators (exact Kotlin parity)
const CUSTOMER_LIFECYCLE_ACTIONS = new Set([
  'ORDER_ACCEPTED', 'ORDER_FROZEN', 'ORDER_CANCELLED', 'ORDER_CANCELED',
  'DRIVER_ARRIVED', 'ORDER_STARTED', 'TRIP_STARTED', 'TRIP_COMPLETED',
]);

function sessionEventGateAccepts(actor, push) {
  const d = push.data || {};
  if (d.recipientPhone !== actor.phone || d.recipientUserId !== actor.userId) return false;
  return push.ts + 15000 >= actor.sessionStartedAt;
}

function androidPopupGate(push, isSequentialCustomer = false) {
  const d = push.data || {};
  const problems = [];
  if (!['SYNC_ORDER', 'NEW_ORDER', 'ORDER_NEW'].includes(d.action)) problems.push(`action=${d.action}`);
  if (d.orderSnapshot !== '1') problems.push('orderSnapshot!=1');
  if (!String(d.displayOrderId || '').trim()) problems.push('blank displayOrderId');
  const status = String(d.orderStatus || '').toLowerCase();
  if (!['pending', 'available', 'active', 'new'].includes(status)) problems.push(`status=${status}`);
  if (d.orderFrozen === '1') problems.push('orderFrozen=1');
  const exp = Number(d.orderAlertExpiresAt || 0);
  if (!Number.isFinite(exp) || exp <= 0) problems.push('missing orderAlertExpiresAt');
  else if (exp <= push.ts) problems.push(`expired orderAlertExpiresAt (${exp - push.ts}ms)`);
  if (d.dispatchRevision !== '1') problems.push(`dispatchRevision=${d.dispatchRevision || 'MISSING'}`);
  if (!Number(d.offerAcceptNotBefore || 0)) problems.push('missing offerAcceptNotBefore');
  if (isSequentialCustomer && String(d.dispatchWave || '').toUpperCase() === 'D1S') {
    const offerExp = Number(d.offerExpiresAt || 0);
    if (!Number.isFinite(offerExp) || offerExp <= push.ts) problems.push(`missing/expired offerExpiresAt (${d.offerExpiresAt || 'MISSING'})`);
  }
  return problems;
}

function androidCustomerFcmOwnOrderGate(customer, push) {
  const d = push.data || {};
  const action = String(d.action || '').trim().toUpperCase();
  if (!CUSTOMER_LIFECYCLE_ACTIONS.has(action)) return { ok: true };
  const ownerPhone = String(d.ownerPhone || '').trim();
  const creatorPhone = String(d.creatorPhone || '').trim();
  const ok = (ownerPhone && ownerPhone === customer.phone) || (creatorPhone && creatorPhone === customer.phone);
  return { ok, detail: ok ? '' : `action=${action} creatorPhone="${creatorPhone}" ownerPhone="${ownerPhone}" expected="${customer.phone}"` };
}

// ------------------------------------------------------------------ 7. Flow Helpers
const findFcm = (pred) => fcmDelivered.find(pred);
const findRt = (pred) => rtEvents.find(pred);
const pricing = async (id) => {
  try { return JSON.parse((await one(`SELECT "specialPricingJson" FROM app."RideOrder" WHERE "$id"=$1`, [id]))?.specialPricingJson || '{}'); }
  catch { return {}; }
};
async function waitOrderStatus(id, want, ms = 25000) {
  return waitFor(async () => {
    const o = await one(`SELECT status, "iceOrder" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    if (want === 'frozen') return (o?.status === 'frozen' || o?.iceOrder === true || o?.status === 'cancelled') ? o : null;
    return o?.status === want ? o : null;
  }, ms, 150);
}
async function sendChat(sender, { category, channelId, text, type = 'text', system = false, audioBase64 = '', imageBase64 = '' }) {
  const id = `fa-msg-${crypto.randomUUID().slice(0, 18)}`;
  const r = await reqJson(`${DOCS}/ChatMessage/documents`, {
    method: 'POST',
    token: sender.token,
    body: {
      documentId: id,
      data: {
        customId: id,
        chatCategory: category,
        channelId,
        senderId: system ? 'system' : sender.userId,
        senderName: system ? 'System' : sender.userId,
        senderPhone: sender.phone,
        senderRole: system ? 'System' : sender.role,
        text,
        message: text,
        timestamp: Date.now(),
        isRead: false,
        imageBase64,
        audioBase64,
        type,
      },
    },
  });
  return { id, status: r.status, body: r.body };
}
function tripFor(id, driver, extra, cap) {
  const t = Date.now();
  const trip = {
    id, driverId: driver.userId, driverPhone: driver.phone, driverName: `AUDIT DRV ${driver.idx}`, carNo: `FA-D${driver.idx}`,
    startPoint: 'A', endPoint: 'B', startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11,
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
async function acceptOrderWhenReady(driver, orderId, isCustomer) {
  if (isCustomer && MP) await bo(driver.token, 'CUSTOMER_OFFER_AUDIO_COMPLETE', { orderId });
  for (let k = 0; k < 60; k++) {
    const r = await bo(driver.token, 'ACCEPT_ORDER', {
      orderId, driverName: `AUDIT DRV ${driver.idx}`, carNo: `FA-D${driver.idx}`,
      acceptanceLat: PICK.lat, acceptanceLng: PICK.lng, acceptanceFixAt: Date.now(),
    });
    if (r.body?.ok) return r;
    if (r.body?.code !== 'ACCEPT_LOCKED') return r;
    await sleep(250);
  }
  return { body: { ok: false, code: 'ACCEPT_LOCK_TIMEOUT' } };
}
async function acquireFreeDriver() {
  for (let k = 0; k < 200; k++) {
    const d = drivers.find((x) => !x.busy);
    if (d) { d.busy = true; return d; }
    await sleep(150);
  }
  throw new Error('No free audit driver available');
}

// ------------------------------------------------------------------ 8. App Order Audit (40 continuous orders)
async function runAppOrder(i) {
  const mode = i < Math.round(APP_ORDERS * 0.6) ? 'complete'
    : i < Math.round(APP_ORDERS * 0.75) ? 'cancel_pending'
    : i < Math.round(APP_ORDERS * 0.9) ? 'cancel_accepted'
    : 'freeze';
  const creator = creators[i % creators.length];
  const acceptor = await acquireFreeDriver();
  const bystander = drivers.find((d) => d.userId !== acceptor.userId) || drivers[0];
  const id = crypto.randomUUID();
  const withAudio = i % 2 === 0;
  try {
    let audioUrl = '', audioFileId = '';
    if (withAudio) {
      audioFileId = `fa-aud-${id.replace(/-/g, '').slice(0, 16)}`;
      audioUrl = await uploadAudio(creator.token, audioFileId);
      mark('app-audio: upload 16KB M4A ok', Boolean(audioUrl), `order=${i}`);
    }
    let display = '';
    if (!MP) {
      const a = await bo(creator.token, 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + id });
      display = a.body?.result?.displayId || '';
    }
    const now = Date.now();
    const settings = await one(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`) || {};
    const orderData = {
      customId: id, customerPhone: '0900000997', pickupAddress: `Audit App ${i}`, dropoffAddress: 'Downtown',
      mapLink: '', pickupMapLink: '', dropoffMapLink: '', audioBase64: audioUrl, audioDurationMs: withAudio ? 2000 : 0,
      status: 'pending', createdBy: creator.phone, creatorId: creator.userId, creatorName: creator.userId,
      iceOrder: false, timestamp: now, visibleOrderId: String((i % 900) + 1).padStart(3, '0'),
      isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 300, adminOrderCommission: 0,
      serviceFee: 1000, customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [],
      isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1, alertRequestedAt: now,
      alertExpiresAt: now + 120000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL',
      dispatchCenterLat: 0, dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '',
      dispatchStartedAt: now, dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0,
      requestedVehicleClass: CLASS, ...(display ? { orderDisplayIdV2: display, orderIdSchemeVersion: 2 } : {}),
    };

    const cr = await bo(creator.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData });
    mark('app: CREATE_ORDER ok', cr.body?.ok === true, `order=${i} ${JSON.stringify(cr.body)}`);
    if (!cr.body?.ok) return;

    // 1) Order In: DispatchOffer + Realtime + FCM SYNC_ORDER + Popup + Animated Button
    const offer = await waitFor(() => one(`SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id, acceptor.userId]), 15000);
    mark('app: DispatchOffer created', Boolean(offer), `order=${i} driver=${acceptor.userId}`);

    const rtOrder = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'RideOrder' && e.docId === id && e.type === 'create'), 10000);
    mark('app: RT RideOrder.create -> driver', Boolean(rtOrder), `order=${i} driver=${acceptor.userId}`);

    const rtOffer = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'DispatchOffer' && e.doc?.orderId === id), 10000);
    mark('app: RT DispatchOffer -> driver', Boolean(rtOffer), `order=${i} driver=${acceptor.userId}`);

    const fcmNew = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.recipientUserId === acceptor.userId && ['SYNC_ORDER', 'NEW_ORDER'].includes(f.data.action)), 12000);
    mark('app: FCM SYNC_ORDER -> driver', Boolean(fcmNew), `order=${i} driver=${acceptor.userId}`);

    if (fcmNew) {
      mark('app: SessionEventGate acceptsPush', sessionEventGateAccepts(acceptor, fcmNew), `order=${i} data=${JSON.stringify(fcmNew.data).slice(0, 160)}`);
      const popupProblems = androidPopupGate(fcmNew, false);
      mark('app: Popup & SmartOffer FCM fields', popupProblems.length === 0, `order=${i} ${popupProblems.join(', ')}`);
      const animatedByFcmOrRt = Boolean(rtOrder) && (fcmNew.data.dispatchRevision === '1' || Boolean(rtOffer));
      mark('app: Animated Button unlocked (RT+Offer)', animatedByFcmOrRt, `order=${i} rtOrder=${Boolean(rtOrder)} fcmRev=${fcmNew.data.dispatchRevision} rtOffer=${Boolean(rtOffer)}`);
    } else {
      mark('app: Popup & SmartOffer FCM fields', false, `order=${i} no FCM push`);
      mark('app: Animated Button unlocked (RT+Offer)', Boolean(rtOrder && rtOffer), `order=${i} no FCM push`);
    }

    if (withAudio && audioFileId) {
      const [dlAcc, dlBys] = await Promise.all([
        downloadAudio(acceptor.token, audioFileId),
        downloadAudio(bystander.token, audioFileId),
      ]);
      mark('app-audio: acceptor download & M4A bytes ok', dlAcc, `order=${i} file=${audioFileId}`);
      mark('app-audio: bystander download & M4A bytes ok', dlBys, `order=${i} file=${audioFileId}`);
    }

    if (mode === 'cancel_pending') {
      const c = await bo(creator.token, 'CANCEL_ORDER', { orderId: id });
      mark('app-cancel-pending: CANCEL_ORDER ok', c.body?.ok === true, `order=${i} ${JSON.stringify(c.body)}`);
      const rtC = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'cancelled'), 10000);
      mark('app-cancel-pending: RT cancelled -> creator', Boolean(rtC), `order=${i}`);
      const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === creator.userId), 10000);
      mark('app-cancel-pending: FCM ORDER_CANCELLED -> creator', Boolean(fcmCr), `order=${i}`);
      const fcmSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === staff.userId), 10000);
      mark('app-cancel-pending: FCM ORDER_CANCELLED -> staff', Boolean(fcmSt), `order=${i}`);
      // Does offered bystander driver get popup-dismiss push?
      const fcmDismiss = await waitFor(() => findFcm((f) => f.data.orderId === id && ['ORDER_CANCELLED', 'ORDER_UNAVAILABLE'].includes(f.data.action) && f.data.recipientUserId === acceptor.userId), 4000);
      mark('app-cancel-pending: FCM popup-dismiss -> offered driver', Boolean(fcmDismiss), `order=${i} driver=${acceptor.userId} (pending cancel leaves background popup open if missing)`);
      return;
    }

    if (mode === 'freeze') {
      const fr = await bo(creator.token, 'SET_ORDER_FREEZE', { orderId: id });
      mark('app-freeze: SET_ORDER_FREEZE ok', fr.body?.ok === true, `order=${i} ${JSON.stringify(fr.body)}`);
      const wantAction = MP ? 'ORDER_FROZEN' : 'ORDER_CANCELLED';
      const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === wantAction && f.data.recipientUserId === creator.userId), 10000);
      mark(`app-freeze: FCM ${wantAction} -> creator`, Boolean(fcmCr), `order=${i}`);
      const fcmSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === wantAction && f.data.recipientUserId === staff.userId), 10000);
      mark(`app-freeze: FCM ${wantAction} -> staff`, Boolean(fcmSt), `order=${i}`);
      return;
    }

    // 2) Accept
    const acc = await acceptOrderWhenReady(acceptor, id, false);
    mark('app: ACCEPT_ORDER ok', acc.body?.ok === true, `order=${i} ${JSON.stringify(acc.body)}`);
    if (!acc.body?.ok) return;
    const acceptedRow = await waitOrderStatus(id, 'accepted', 25000);
    mark('app: status=accepted published', Boolean(acceptedRow), `order=${i}`);

    const rtAcc = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'accepted'), 10000);
    mark('app: RT accepted -> creator', Boolean(rtAcc), `order=${i}`);
    const fcmAccCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_ACCEPTED' && f.data.recipientUserId === creator.userId), 12000);
    mark('app: FCM ORDER_ACCEPTED -> creator', Boolean(fcmAccCr), `order=${i}`);
    const fcmAccSt = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_ACCEPTED' && f.data.recipientUserId === staff.userId), 12000);
    mark('app: FCM ORDER_ACCEPTED -> staff', Boolean(fcmAccSt), `order=${i}`);
    const wantDismissAction = MP ? 'ORDER_UNAVAILABLE' : 'ORDER_ACCEPTED';
    const fcmBystander = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === wantDismissAction && f.data.recipientUserId === bystander.userId), 10000);
    mark(`app: FCM ${wantDismissAction} (popup close) -> other driver`, Boolean(fcmBystander), `order=${i} bystander=${bystander.userId}`);
    if (!MP) {
      const rtBannerAcc = await waitFor(() => findRt((e) => e.userId === bystander.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').includes(`|${id}|`)), 10000);
      mark('app-banner: RT ACCEPT_NOTI_V4 -> bystander', Boolean(rtBannerAcc), `order=${i}`);
    }

    if (mode === 'cancel_accepted') {
      const choices = ['NO_FEE', 'COMPENSATE_2000', 'DEDUCT_COMMISSIONS'];
      const choice = choices[i % choices.length];
      const prev = await bo(staff.token, 'STAFF_CANCEL_FINANCE_PREVIEW', { orderId: id });
      const res = await bo(staff.token, 'STAFF_CANCEL_ORDER_WITH_FINANCE', {
        orderId: id, financeChoice: choice,
        expectedAppCommission: prev.body?.result?.appCommission ?? 0,
        expectedAdminCommission: prev.body?.result?.adminCommission ?? 0,
      });
      mark('app-cancel-accepted: STAFF_CANCEL ok', res.body?.ok === true, `order=${i} choice=${choice} ${JSON.stringify(res.body)}`);
      const fcmDrv = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === acceptor.userId), 10000);
      mark('app-cancel-accepted: FCM ORDER_CANCELLED -> driver', Boolean(fcmDrv), `order=${i}`);
      const fcmCr = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === creator.userId), 10000);
      mark('app-cancel-accepted: FCM ORDER_CANCELLED -> creator', Boolean(fcmCr), `order=${i}`);
      const fcmFin = await waitFor(() => findFcm((f) => f.data.chatCategory === 'support_chats' && f.data.chatChannelId === acceptor.phone && f.data.recipientUserId === acceptor.userId && f.ts >= now), 10000);
      mark('app-cancel-accepted: FCM finance notice -> driver', Boolean(fcmFin), `order=${i} choice=${choice}`);
      const rtBannerCancel = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('CANCEL_NOTI|') && e.ts >= now), 10000);
      mark('app-banner: RT CANCEL_NOTI -> staff', Boolean(rtBannerCancel), `order=${i}`);
      const rtBannerCancelDrv = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.doc?.chatCategory === 'system_notifications' && String(e.doc?.text || '').startsWith('CANCEL_NOTI|') && String(e.doc?.text || '').includes(acceptor.phone) && e.ts >= now), 10000);
      mark('app-banner: RT CANCEL_NOTI -> accepted driver', Boolean(rtBannerCancelDrv), `order=${i}`);
      return;
    }

    // 3) Private Chat (Creator <-> Driver text, voice audio, chat_bell, Admin Connect escalation)
    const msg1 = await sendChat(creator, { category: 'private_messages', channelId: id, text: `Hello driver ${i}` });
    mark('app-chat: Creator->Driver POST ok', msg1.status >= 200 && msg1.status < 300, `order=${i} HTTP ${msg1.status}`);
    const rtM1 = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.docId === msg1.id), 10000);
    mark('app-chat: RT Creator->Driver', Boolean(rtM1), `order=${i}`);
    const fcmM1 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.body?.includes(`Hello driver ${i}`)), 10000);
    mark('app-chat: FCM Creator->Driver', Boolean(fcmM1), `order=${i}`);

    const msg2 = await sendChat(acceptor, { category: 'private_messages', channelId: id, text: `On my way ${i}` });
    mark('app-chat: Driver->Creator POST ok', msg2.status >= 200 && msg2.status < 300, `order=${i} HTTP ${msg2.status}`);
    const rtM2 = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'ChatMessage' && e.docId === msg2.id), 10000);
    mark('app-chat: RT Driver->Creator', Boolean(rtM2), `order=${i}`);
    const fcmM2 = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes(`On my way ${i}`)), 10000);
    mark('app-chat: FCM Driver->Creator', Boolean(fcmM2), `order=${i}`);

    if (i % 3 === 0) {
      const chatAudId = `fa-caud-${id.replace(/-/g, '').slice(0, 15)}`;
      const chatAudUrl = await uploadAudio(creator.token, chatAudId);
      const vMsg = await sendChat(creator, { category: 'private_messages', channelId: id, text: '', type: 'audio', audioBase64: chatAudUrl });
      mark('app-chat-audio: Voice POST ok', Boolean(chatAudUrl) && vMsg.status >= 200 && vMsg.status < 300, `order=${i} HTTP ${vMsg.status}`);
      const rtV = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.docId === vMsg.id), 10000);
      mark('app-chat-audio: RT Voice -> driver', Boolean(rtV), `order=${i}`);
      const fcmV = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.chatDocumentId === vMsg.id && f.data.recipientUserId === acceptor.userId), 10000);
      mark('app-chat-audio: FCM Voice -> driver', Boolean(fcmV), `order=${i}`);
      const dlV = chatAudUrl ? await downloadAudio(acceptor.token, chatAudId) : false;
      mark('app-chat-audio: Driver download & M4A bytes ok', dlV, `order=${i}`);
    }

    if (i % 2 === 0) {
      const bell = await bo(creator.token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
      mark('app-chat-bell: CHAT_BELL_V1 ok', bell.body?.ok === true, `order=${i} ${JSON.stringify(bell.body)}`);
      const fcmBell = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.chatMessageType === 'chat_bell'), 10000);
      mark('app-chat-bell: FCM chatMessageType=chat_bell -> driver', Boolean(fcmBell), `order=${i}`);
    }

    const testEscalation = i < 2;
    if (testEscalation) {
      const esc = await bo(acceptor.token, 'PRIVATE_CHAT_REQUEST_ADMIN', { orderId: id });
      mark('app-admin-chat: PRIVATE_CHAT_REQUEST_ADMIN ok', esc.body?.ok === true && esc.body?.result?.alreadyRequested === false, `order=${i} ${JSON.stringify(esc.body)}`);
      const fcmEsc = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === staff.userId && f.data.chatMessageType === 'admin_connect_request'), 10000);
      mark('app-admin-chat: FCM admin_connect_request -> staff', Boolean(fcmEsc), `order=${i}`);
      const notiDoc = await waitFor(() => one(`SELECT "$id" FROM app."ChatMessage" WHERE "chatCategory"='system_notifications' AND text LIKE $1`, [`ADMIN_CHAT_REQ|${id}|%`]), 5000);
      mark('app-admin-chat: Notification Center ADMIN_CHAT_REQ saved', Boolean(notiDoc), `order=${i}`);
      const rtAdminNotiStaff = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ChatMessage' && String(e.doc?.text || '').startsWith(`ADMIN_CHAT_REQ|${id}|`)), 5000);
      mark('app-admin-chat: RT ADMIN_CHAT_REQ -> staff', Boolean(rtAdminNotiStaff), `order=${i}`);
      const leakedToBystander = Boolean(findRt((e) => e.userId === bystander.userId && e.collection === 'ChatMessage' && String(e.doc?.text || '').startsWith(`ADMIN_CHAT_REQ|${id}|`)));
      mark('app-admin-chat: ADMIN_CHAT_REQ hidden from drivers', !leakedToBystander, `order=${i} leaked to ${bystander.userId}`);
      const list1 = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
      const inList1 = Array.isArray(list1.body?.result?.escalations) && list1.body.result.escalations.some((e) => e.orderId === id);
      mark('app-admin-chat: Staff sees active escalation', inList1, `order=${i}`);
      const stReply = await sendChat(staff, { category: 'private_messages', channelId: id, text: `Admin live reply ${i}` });
      mark('app-admin-chat: Staff live reply POST ok', stReply.status >= 200 && stReply.status < 300, `order=${i} HTTP ${stReply.status}`);
      const rtStDrv = await waitFor(() => findRt((e) => e.userId === acceptor.userId && e.collection === 'ChatMessage' && e.docId === stReply.id), 10000);
      const fcmStDrv = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === acceptor.userId && f.data.body?.includes(`Admin live reply ${i}`)), 10000);
      const fcmStCr = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes(`Admin live reply ${i}`)), 10000);
      mark('app-admin-chat: Staff reply RT+FCM -> driver & creator', Boolean(rtStDrv && fcmStDrv && fcmStCr), `order=${i} rt=${Boolean(rtStDrv)} drv=${Boolean(fcmStDrv)} cr=${Boolean(fcmStCr)}`);
      const stBell = await bo(staff.token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
      mark('app-admin-chat: Staff CHAT_BELL_V1 in Private Chat ok', stBell.body?.ok === true, `order=${i} ${JSON.stringify(stBell.body)}`);
    }

    // 4) Driver Arrived + Arrival Cancel Lock + Start + Departed + Settle + Complete
    if (!MP) {
      const arr = await sendChat(acceptor, { category: 'private_messages', channelId: id, text: `ရောက်ရှိပါပြီ ${i}`, type: 'driver_arrived', system: true });
      const fcmArr = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.chatMessageType === 'driver_arrived'), 10000);
      mark('app-lifecycle: FCM chatMessageType=driver_arrived -> creator', Boolean(arr.status < 300 && fcmArr), `order=${i}`);
      if (i === 0) {
        const blocked = await bo(creator.token, 'CANCEL_ORDER', { orderId: id });
        mark('app-lifecycle: Cancel locked after driver_arrived', blocked.body?.ok === false && blocked.body?.code === 'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED', `order=${i} ${JSON.stringify(blocked.body)}`);
      }
      await bo(acceptor.token, 'ORDER_START_PRICING_GET', { orderId: id });
    }
    const st = await bo(acceptor.token, 'START_ORDER', { orderId: id });
    mark('app: START_ORDER ok', st.body?.ok === true, `order=${i} ${JSON.stringify(st.body)}`);
    if (!st.body?.ok) return;

    // Lifecycle private chat message (trip_departed)
    if (!MP) {
      const dep = await sendChat(acceptor, { category: 'private_messages', channelId: id, text: `စတင်ထွက်ခွာပါပြီ ${i}`, type: 'trip_departed', system: true });
      const fcmDep = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === creator.userId && f.data.body?.includes(`စတင်ထွက်ခွာပါပြီ ${i}`)), 10000);
      mark('app-lifecycle: FCM trip_departed -> creator', Boolean(fcmDep), `order=${i}`);
      mark('app-lifecycle: FCM chatMessageType=trip_departed preserved', fcmDep?.data?.chatMessageType === 'trip_departed', `order=${i} got="${fcmDep?.data?.chatMessageType || ''}"`);
    }

    const ord = await one(`SELECT "appCommission","adminOrderCommission","serviceFee","visibleOrderId","orderDisplayIdV2","customerPortalOrder" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    const trip = tripFor(id, acceptor, {
      isManualTrip: false, isAdminOrder: false,
      adminOrderCommission: Number(ord.adminOrderCommission || 0),
      appCommission: Number(ord.appCommission || 0),
      serviceFee: Number(ord.serviceFee || 0),
      visibleOrderId: ord.orderDisplayIdV2 || ord.visibleOrderId || '',
    }, await pricing(id));
    trip.cost = trip.startFare + trip.distanceFare + (MP ? trip.serviceFee : Math.max(0, trip.serviceFee - 500));
    const settled = await settle(acceptor.token, acceptor.dev, trip);
    mark('app: SETTLE_TRIP ok', settled.body?.ok === true, `order=${i} ${JSON.stringify(settled.body)}`);
    const done = await bo(acceptor.token, 'COMPLETE_ORDER', { orderId: id, finalCost: trip.cost });
    mark('app: COMPLETE_ORDER ok', done.body?.ok === true, `order=${i} ${JSON.stringify(done.body)}`);
    if (testEscalation) {
      const listAfter = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
      const gone = Array.isArray(listAfter.body?.result?.escalations) && !listAfter.body.result.escalations.some((e) => e.orderId === id);
      mark('app-admin-chat: Escalation disappears on Complete', gone, `order=${i}`);
    }
    const rtDone = await waitFor(() => findRt((e) => e.userId === creator.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'completed'), 10000);
    mark('app: RT completed -> creator', Boolean(rtDone), `order=${i}`);
    const fcmWallet = await waitFor(() => findFcm((f) => f.data.action === 'WALLET_EVENT' && f.data.recipientUserId === acceptor.userId && f.ts >= now), 10000);
    mark('app: FCM WALLET_EVENT -> driver', Boolean(fcmWallet), `order=${i}`);
  } finally {
    acceptor.busy = false;
  }
}

// ------------------------------------------------------------------ 9. Customer Order Audit (40 continuous orders)
async function runCustomerOrder(i) {
  const mode = i < Math.round(CUSTOMER_ORDERS * 0.6) ? 'complete'
    : i < Math.round(CUSTOMER_ORDERS * 0.8) ? 'cancel_pending'
    : 'cancel_accepted';
  const customer = customers[i % customers.length];
  const id = crypto.randomUUID();
  let assignedDriver = null;
  try {
    const pt = { lat: PICK.lat + ((i % 5) - 2) * 0.0003, lng: PICK.lng + ((i % 5) - 2) * 0.0003 };
    const q = await bo(customer.token, 'CUSTOMER_FARE_QUOTE', {
      orderDocumentId: id, dispatchType: 'DISTANCE', requestedVehicleClass: CLASS, pickupLat: pt.lat, pickupLng: pt.lng,
    });
    mark('cus: CUSTOMER_FARE_QUOTE ok', q.body?.ok === true, `cusOrder=${i} ${JSON.stringify(q.body)}`);
    if (!q.body?.ok) return;

    const now = Date.now();
    const pin = `https://maps.google.com/?q=${pt.lat.toFixed(6)},${pt.lng.toFixed(6)}`;
    const orderData = {
      customId: id, customerPhone: customer.phone, pickupAddress: `Audit Cus ${i}`, dropoffAddress: '',
      pickupLat: pt.lat, pickupLng: pt.lng, mapLink: pin, pickupMapLink: pin, audioBase64: '', status: 'pending',
      timestamp: now, isDongOrder: false, dongPrice: 0, appCommission: 0, adminOrderCommission: 0, serviceFee: 0,
      customServiceFee: 0, domeFee: 0, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0,
      alertRevision: 1, alertRequestedAt: now, alertExpiresAt: now + 120000, scheduledReminderSentAt: 0,
      dispatchRevision: 1, dispatchType: 'DISTANCE', dispatchCenterLat: pt.lat, dispatchCenterLng: pt.lng,
      dispatchCenterName: `Audit Cus ${i}`, dispatchCenterSource: 'CUSTOMER_PICKUP', dispatchCenterRef: '',
      dispatchStartedAt: now, dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0,
      audioDurationMs: 0, customerPortalOrder: true, paymentMethod: 'CASH', customerNote: `Audit note ${i}`,
      requestedVehicleClass: CLASS,
    };
    const b = await bo(customer.token, 'CREATE_ORDER', {
      orderDocumentId: id, operationKey: 'customer-order:' + id, quoteToken: q.body.result.quoteToken || '', orderData,
    });
    mark('cus: CREATE_ORDER ok', b.body?.ok === true, `cusOrder=${i} ${JSON.stringify(b.body)}`);
    if (!b.body?.ok) return;

    // Wait for Staff wave release (Call Me start-only) and offered driver
    let released = false;
    const offer = await waitFor(async () => {
      if (!MP && !released) {
        const w = (await one(`SELECT "dispatchWave" FROM app."RideOrder" WHERE "$id"=$1`, [id]))?.dispatchWave;
        if (String(w).toUpperCase() === 'STAFF') {
          const rl = await bo(staff.token, 'RELEASE_CUSTOMER_STAFF_ORDER', { orderId: id });
          released = rl.body?.ok === true;
        }
      }
      const rows = (await pool.query(`SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1 AND upper(status)='OFFERED' ORDER BY "$createdAt" DESC`, [id])).rows;
      for (const row of rows) {
        const drv = drivers.find((d) => d.userId === row.userId && !d.busy);
        if (drv) { drv.busy = true; assignedDriver = drv; return row; }
      }
      return null;
    }, 30000, 250);
    mark('cus: DispatchOffer -> driver', Boolean(offer && assignedDriver), `cusOrder=${i}`);
    if (!offer || !assignedDriver) return;

    const rtOffer = await waitFor(() => findRt((e) => e.userId === assignedDriver.userId && e.collection === 'DispatchOffer' && e.doc?.orderId === id), 10000);
    mark('cus: RT DispatchOffer -> driver', Boolean(rtOffer), `cusOrder=${i} driver=${assignedDriver.userId}`);

    const fcmOffer = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.recipientUserId === assignedDriver.userId && ['SYNC_ORDER', 'NEW_ORDER'].includes(f.data.action)), 12000);
    mark('cus: FCM SYNC_ORDER -> driver', Boolean(fcmOffer), `cusOrder=${i} driver=${assignedDriver.userId}`);
    if (fcmOffer) {
      mark('cus: SessionEventGate acceptsPush', sessionEventGateAccepts(assignedDriver, fcmOffer), `cusOrder=${i}`);
      const probs = androidPopupGate(fcmOffer, true);
      mark('cus: Popup & Sequential Offer FCM fields', probs.length === 0, `cusOrder=${i} ${probs.join(', ')}`);
    } else {
      mark('cus: Popup & Sequential Offer FCM fields', false, `cusOrder=${i} no FCM push`);
    }

    if (mode === 'cancel_pending') {
      const c = await bo(customer.token, 'CANCEL_ORDER', { orderId: id });
      mark('cus-cancel-pending: CANCEL_ORDER ok', c.body?.ok === true, `cusOrder=${i} ${JSON.stringify(c.body)}`);
      const rtC = await waitFor(() => findRt((e) => e.userId === customer.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'cancelled'), 10000);
      mark('cus-cancel-pending: RT cancelled -> customer', Boolean(rtC), `cusOrder=${i}`);
      const fcmCus = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === customer.userId), 10000);
      mark('cus-cancel-pending: FCM ORDER_CANCELLED -> customer', Boolean(fcmCus), `cusOrder=${i}`);
      if (fcmCus) {
        const g = androidCustomerFcmOwnOrderGate(customer, fcmCus);
        mark('cus-cancel-pending: Android Customer FcmService ownOrder gate', g.ok, `cusOrder=${i} ${g.detail}`);
      } else {
        mark('cus-cancel-pending: Android Customer FcmService ownOrder gate', false, `cusOrder=${i} no FCM`);
      }
      const fcmDismiss = await waitFor(() => findFcm((f) => f.data.orderId === id && ['ORDER_CANCELLED', 'ORDER_UNAVAILABLE'].includes(f.data.action) && f.data.recipientUserId === assignedDriver.userId), 4000);
      mark('cus-cancel-pending: FCM popup-dismiss -> offered driver', Boolean(fcmDismiss), `cusOrder=${i} driver=${assignedDriver.userId}`);
      return;
    }

    // 2) Driver accepts Customer order
    const acc = await acceptOrderWhenReady(assignedDriver, id, true);
    mark('cus: ACCEPT_ORDER ok', acc.body?.ok === true, `cusOrder=${i} ${JSON.stringify(acc.body)}`);
    if (!acc.body?.ok) return;
    const acceptedRow = await waitOrderStatus(id, 'accepted', 25000);
    mark('cus: status=accepted published', Boolean(acceptedRow), `cusOrder=${i}`);

    const rtCusAcc = await waitFor(() => findRt((e) => e.userId === customer.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'accepted'), 10000);
    mark('cus: RT accepted -> customer', Boolean(rtCusAcc), `cusOrder=${i}`);

    const fcmCusAcc = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_ACCEPTED' && f.data.recipientUserId === customer.userId), 10000);
    mark('cus: FCM ORDER_ACCEPTED -> customer', Boolean(fcmCusAcc), `cusOrder=${i} customer=${customer.userId}`);
    if (fcmCusAcc) {
      const g = androidCustomerFcmOwnOrderGate(customer, fcmCusAcc);
      mark('cus: Android Customer FcmService ORDER_ACCEPTED ownOrder gate', g.ok, `cusOrder=${i} ${g.detail}`);
    } else {
      mark('cus: Android Customer FcmService ORDER_ACCEPTED ownOrder gate', false, `cusOrder=${i} no FCM ORDER_ACCEPTED sent to customer`);
    }

    if (mode === 'cancel_accepted') {
      const choice = i % 2 === 0 ? 'NO_FEE' : 'COMPENSATE_2000';
      const prev = await bo(staff.token, 'STAFF_CANCEL_FINANCE_PREVIEW', { orderId: id });
      const res = await bo(staff.token, 'STAFF_CANCEL_ORDER_WITH_FINANCE', {
        orderId: id, financeChoice: choice,
        expectedAppCommission: prev.body?.result?.appCommission ?? 0,
        expectedAdminCommission: prev.body?.result?.adminCommission ?? 0,
      });
      mark('cus-cancel-accepted: STAFF_CANCEL ok', res.body?.ok === true, `cusOrder=${i} ${JSON.stringify(res.body)}`);
      const fcmCus = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === customer.userId), 10000);
      mark('cus-cancel-accepted: FCM ORDER_CANCELLED -> customer', Boolean(fcmCus), `cusOrder=${i}`);
      if (fcmCus) {
        const g = androidCustomerFcmOwnOrderGate(customer, fcmCus);
        mark('cus-cancel-accepted: Android Customer FcmService ownOrder gate', g.ok, `cusOrder=${i} ${g.detail}`);
      } else {
        mark('cus-cancel-accepted: Android Customer FcmService ownOrder gate', false, `cusOrder=${i} no FCM`);
      }
      const fcmDrv = await waitFor(() => findFcm((f) => f.data.orderId === id && f.data.action === 'ORDER_CANCELLED' && f.data.recipientUserId === assignedDriver.userId), 10000);
      mark('cus-cancel-accepted: FCM ORDER_CANCELLED -> driver', Boolean(fcmDrv), `cusOrder=${i}`);
      return;
    }

    // 3) Private Chat (Customer <-> Driver)
    const cMsg = await sendChat(customer, { category: 'private_messages', channelId: id, text: `Cus waiting ${i}` });
    mark('cus-chat: Customer->Driver POST ok', cMsg.status >= 200 && cMsg.status < 300, `cusOrder=${i} HTTP ${cMsg.status}`);
    const rtCM = await waitFor(() => findRt((e) => e.userId === assignedDriver.userId && e.collection === 'ChatMessage' && e.docId === cMsg.id), 10000);
    mark('cus-chat: RT Customer->Driver', Boolean(rtCM), `cusOrder=${i}`);
    const fcmCM = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === assignedDriver.userId && f.data.body?.includes(`Cus waiting ${i}`)), 10000);
    mark('cus-chat: FCM Customer->Driver', Boolean(fcmCM), `cusOrder=${i}`);

    const dMsg = await sendChat(assignedDriver, { category: 'private_messages', channelId: id, text: `Driver coming ${i}` });
    mark('cus-chat: Driver->Customer POST ok', dMsg.status >= 200 && dMsg.status < 300, `cusOrder=${i} HTTP ${dMsg.status}`);
    const rtDM = await waitFor(() => findRt((e) => e.userId === customer.userId && e.collection === 'ChatMessage' && e.docId === dMsg.id), 10000);
    mark('cus-chat: RT Driver->Customer', Boolean(rtDM), `cusOrder=${i}`);
    const fcmDM = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === customer.userId && f.data.body?.includes(`Driver coming ${i}`)), 10000);
    mark('cus-chat: FCM Driver->Customer', Boolean(fcmDM), `cusOrder=${i}`);

    if (i % 2 === 0) {
      const cBell = await bo(customer.token, 'CHAT_BELL_V1', { chatCategory: 'private_messages', channelId: id });
      mark('cus-chat-bell: CHAT_BELL_V1 ok', cBell.body?.ok === true, `cusOrder=${i} ${JSON.stringify(cBell.body)}`);
      const fcmCBell = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === assignedDriver.userId && f.data.chatMessageType === 'chat_bell'), 10000);
      mark('cus-chat-bell: FCM chatMessageType=chat_bell -> driver', Boolean(fcmCBell), `cusOrder=${i}`);
    }

    const cusEscalation = i === 0;
    if (cusEscalation) {
      const cEsc = await bo(customer.token, 'PRIVATE_CHAT_REQUEST_ADMIN', { orderId: id });
      mark('cus-admin-chat: Customer PRIVATE_CHAT_REQUEST_ADMIN ok', cEsc.body?.ok === true && cEsc.body?.result?.alreadyRequested === false, `cusOrder=${i} ${JSON.stringify(cEsc.body)}`);
      const fcmCEsc = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === staff.userId && f.data.chatMessageType === 'admin_connect_request'), 10000);
      mark('cus-admin-chat: FCM admin_connect_request -> staff', Boolean(fcmCEsc), `cusOrder=${i}`);
      const cList1 = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
      mark('cus-admin-chat: Staff sees active escalation', Array.isArray(cList1.body?.result?.escalations) && cList1.body.result.escalations.some((e) => e.orderId === id), `cusOrder=${i}`);
      const stRep = await sendChat(staff, { category: 'private_messages', channelId: id, text: `Admin helping cus ${i}` });
      const fcmStCus = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === customer.userId && f.data.body?.includes(`Admin helping cus ${i}`)), 10000);
      mark('cus-admin-chat: Staff live reply FCM -> customer', stRep.status < 300 && Boolean(fcmStCus), `cusOrder=${i}`);
    }

    // 4) Arrived + Start + Settle + Complete
    if (!MP) {
      const cArr = await sendChat(assignedDriver, { category: 'private_messages', channelId: id, text: `ရောက်ရှိပါပြီ cus ${i}`, type: 'driver_arrived', system: true });
      const fcmCArr = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatChannelId === id && f.data.recipientUserId === customer.userId && f.data.chatMessageType === 'driver_arrived'), 10000);
      mark('cus-lifecycle: FCM chatMessageType=driver_arrived -> customer', cArr.status < 300 && Boolean(fcmCArr), `cusOrder=${i}`);
      await bo(assignedDriver.token, 'ORDER_START_PRICING_GET', { orderId: id });
    }
    const st = await bo(assignedDriver.token, 'START_ORDER', { orderId: id });
    mark('cus: START_ORDER ok', st.body?.ok === true, `cusOrder=${i} ${JSON.stringify(st.body)}`);
    if (!st.body?.ok) return;

    const ord = await one(`SELECT "appCommission","adminOrderCommission","serviceFee","visibleOrderId","orderDisplayIdV2","customerPortalOrder" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    const trip = tripFor(id, assignedDriver, {
      isManualTrip: false, isAdminOrder: false,
      adminOrderCommission: Number(ord.adminOrderCommission || 0),
      appCommission: Number(ord.appCommission || 0),
      serviceFee: Number(ord.serviceFee || 0),
      visibleOrderId: ord.orderDisplayIdV2 || ord.visibleOrderId || '',
    }, await pricing(id));
    trip.cost = trip.startFare + trip.distanceFare + trip.adminOrderCommission;
    const settled = await settle(assignedDriver.token, assignedDriver.dev, trip);
    mark('cus: SETTLE_TRIP ok', settled.body?.ok === true, `cusOrder=${i} ${JSON.stringify(settled.body)}`);
    if (!MP) {
      const done = await bo(assignedDriver.token, 'COMPLETE_ORDER', { orderId: id, finalCost: trip.cost });
      mark('cus: COMPLETE_ORDER ok', done.body?.ok === true, `cusOrder=${i} ${JSON.stringify(done.body)}`);
    }
    const doneRow = await waitOrderStatus(id, 'completed', 10000);
    mark('cus: status=completed in DB', Boolean(doneRow), `cusOrder=${i}`);
    if (cusEscalation) {
      const cListAfter = await bo(staff.token, 'LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS', {});
      mark('cus-admin-chat: Escalation disappears on Complete', Array.isArray(cListAfter.body?.result?.escalations) && !cListAfter.body.result.escalations.some((e) => e.orderId === id), `cusOrder=${i}`);
    }
    const rtDone = await waitFor(() => findRt((e) => e.userId === customer.userId && e.collection === 'RideOrder' && e.docId === id && e.doc?.status === 'completed'), 10000);
    mark('cus: RT completed -> customer', Boolean(rtDone), `cusOrder=${i}`);
  } finally {
    if (assignedDriver) assignedDriver.busy = false;
  }
}

// ------------------------------------------------------------------ 10. Support Chat Audit
async function runSupportChats() {
  const pairs = [
    { label: 'Driver->Staff', from: drivers[0], to: staff, channelId: drivers[0].phone, text: 'Support drv->staff 1' },
    { label: 'Staff->Driver', from: staff, to: drivers[0], channelId: drivers[0].phone, text: 'Support staff->drv 1' },
    { label: 'Customer->Staff', from: customers[0], to: staff, channelId: customers[0].phone, text: 'Support cus->staff 1' },
    { label: 'Staff->Customer', from: staff, to: customers[0], channelId: customers[0].phone, text: 'Support staff->cus 1' },
  ];
  for (const p of pairs) {
    const m = await sendChat(p.from, { category: 'support_chats', channelId: p.channelId, text: p.text });
    mark(`support-chat: ${p.label} POST`, m.status >= 200 && m.status < 300, `HTTP ${m.status}`);
    const rt = await waitFor(() => findRt((e) => e.userId === p.to.userId && e.collection === 'ChatMessage' && e.docId === m.id), 10000);
    mark(`support-chat: ${p.label} RT`, Boolean(rt), `to=${p.to.userId}`);
    const fcm = await waitFor(() => findFcm((f) => f.data.action === 'CHAT_MESSAGE' && f.data.chatCategory === 'support_chats' && f.data.recipientUserId === p.to.userId && f.data.body?.includes(p.text)), 10000);
    mark(`support-chat: ${p.label} FCM`, Boolean(fcm), `to=${p.to.userId}`);
  }
}

// ------------------------------------------------------------------ 10b. Active Driver + Manual Orders + Announcements Audit
async function runActiveManualAndNotiChecks() {
  // Active Driver GPS update -> Realtime fan-out + ACTIVE_USERS + DISPATCH_MY_OFFERS
  const d0 = drivers[0];
  const gpsTs = Date.now();
  const patchGps = await reqJson(`${DOCS}/ActiveDriverLocation/documents/fa-ld-0`, {
    method: 'PATCH', token: d0.token,
    body: { data: { lat: PICK.lat + 0.0007, lng: PICK.lng + 0.0007, bearing: 123, lastUpdated: gpsTs } },
  });
  mark('active-driver: PATCH ActiveDriverLocation ok', patchGps.status >= 200 && patchGps.status < 300, `HTTP ${patchGps.status}`);
  const rtGps = await waitFor(() => findRt((e) => e.userId === staff.userId && e.collection === 'ActiveDriverLocation' && e.docId === 'fa-ld-0' && Number(e.doc?.lastUpdated || 0) === gpsTs), 10000);
  mark('active-driver: RT ActiveDriverLocation -> staff', Boolean(rtGps), `ts=${gpsTs}`);
  const actUsers = await bo(staff.token, 'ACTIVE_USERS', {});
  mark('active-driver: ACTIVE_USERS ok', actUsers.body?.ok === true, JSON.stringify(actUsers.body));
  const myOffers = await bo(d0.token, 'DISPATCH_MY_OFFERS', {});
  mark('active-driver: DISPATCH_MY_OFFERS ok', myOffers.body?.ok === true, JSON.stringify(myOffers.body));

  // Announcement / Notification Center Banner source
  const ann = await bo(d0.token, 'ANNOUNCEMENT_LIST', {});
  mark('noti-center: ANNOUNCEMENT_LIST ok', ann.body?.ok === true, JSON.stringify(ann.body));

  // Manual Orders (5 complete lifecycles: CREATE_MANUAL_TRIP -> SETTLE_TRIP -> FINISH_MANUAL_TRIP)
  for (let m = 0; m < 5; m++) {
    const drv = drivers[m % drivers.length];
    const id = `fa-man-${m}-${Date.now().toString(36)}`;
    const cr = await bo(drv.token, 'CREATE_MANUAL_TRIP', {
      orderDocumentId: id, operationKey: `manual:${id}`, mode: 'meter',
      specialPriceClientVersion: 1, dongPrice: 0, driverName: `AUDIT DRV ${drv.idx}`, carNo: `FA-D${drv.idx}`,
    });
    mark('manual: CREATE_MANUAL_TRIP ok', cr.body?.ok === true, `m=${m} ${JSON.stringify(cr.body)}`);
    if (!cr.body?.ok) continue;
    const ord = await one(`SELECT "adminOrderCommission","appCommission","timestamp" FROM app."RideOrder" WHERE "$id"=$1`, [id]);
    const trip = tripFor(MP ? `manual:${drv.userId}:${ord?.timestamp}` : id, drv, {
      isManualTrip: true, isAdminOrder: true,
      adminOrderCommission: Number(ord?.adminOrderCommission || 0),
      appCommission: Number(ord?.appCommission || 0),
      visibleOrderId: cr.body.result?.displayId || '',
      rideOrderId: id,
    }, await pricing(id));
    trip.cost = trip.startFare + trip.distanceFare + trip.adminOrderCommission;
    const st = await settle(drv.token, drv.dev, trip);
    mark('manual: SETTLE_TRIP ok', st.body?.ok === true, `m=${m} ${JSON.stringify(st.body)}`);
    const fin = await bo(drv.token, 'FINISH_MANUAL_TRIP', { orderId: id });
    mark('manual: FINISH_MANUAL_TRIP ok', fin.body?.ok === true, `m=${m} ${JSON.stringify(fin.body)}`);
    const tripRow = await one(`SELECT "$id" FROM app."TripRecord" WHERE "customId"=$1`, [trip.id]);
    const orderGone = !(await one(`SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1`, [id]));
    mark('manual: TripRecord persisted & temp RideOrder cleaned', Boolean(tripRow && orderGone), `m=${m} trip=${Boolean(tripRow)} gone=${orderGone}`);
  }
}

// ------------------------------------------------------------------ 11. Main Runner
const t0 = Date.now();
console.log(`FCM + NOTI + REALTIME AUDIT (${COMPANY}) | ${APP_ORDERS} App Orders + ${CUSTOMER_ORDERS} Customer Orders = ${APP_ORDERS + CUSTOMER_ORDERS} continuous orders (concurrency=${CONCURRENCY})`);
await seedActors();
await loginAndRegisterFcm(staff);
for (const d of drivers) await loginAndRegisterFcm(d);
for (const cr of creators) await loginAndRegisterFcm(cr);
for (const c of customers) await loginAndRegisterFcm(c);

// Verify same-device fresh login cleared fa-old-0's duplicate fcmToken!
const oldTokenRow = await one(`SELECT "fcmToken" FROM app."UserAccount" WHERE "$id"='fa-old-0'`);
mark('fresh-login: duplicate fcmToken cleared on old account', !oldTokenRow?.fcmToken, `fa-old-0 still has token="${oldTokenRow?.fcmToken || ''}"`);

// Open Realtime sockets for all audit actors
await openRealtime(staff, ['RideOrder', 'DispatchOffer', 'ChatMessage', 'ActiveDriverLocation']);
for (const d of drivers) await openRealtime(d, ['RideOrder', 'DispatchOffer', 'ChatMessage']);
for (const cr of creators) await openRealtime(cr, ['RideOrder', 'DispatchOffer', 'ChatMessage']);
for (const c of customers) await openRealtime(c, ['RideOrder', 'ChatMessage']);
console.log(`actors ready: 1 staff, ${drivers.length} drivers, ${creators.length} creators, ${customers.length} customers | WS sockets open=${sockets.length}, errors=${wsErrors}`);

// Keep GPS fresh while test runs (every 25s, tiny cost)
const gpsTimer = setInterval(async () => {
  const now = Date.now();
  await pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated" = $1, "$updatedAt" = now() WHERE "$id" LIKE 'fa-l%'`, [now]).catch(() => {});
}, 25000);

// Interleave App & Customer orders continuously with bounded concurrency
const queue = [];
const maxLen = Math.max(APP_ORDERS, CUSTOMER_ORDERS);
for (let i = 0; i < maxLen; i++) {
  if (i < APP_ORDERS) queue.push({ kind: 'app', i });
  if (i < CUSTOMER_ORDERS) queue.push({ kind: 'cus', i });
}
let nextIdx = 0;
await Promise.all(Array.from({ length: CONCURRENCY }, async () => {
  while (true) {
    const pos = nextIdx++;
    if (pos >= queue.length) return;
    const item = queue[pos];
    if (item.kind === 'app') await runAppOrder(item.i);
    else await runCustomerOrder(item.i);
  }
}));
await runSupportChats();
await runActiveManualAndNotiChecks();
await sleep(2000);
clearInterval(gpsTimer);

// ------------------------------------------------------------------ 12. Scorecard Report
const secs = ((Date.now() - t0) / 1000).toFixed(1);
console.log(`\n=== FCM + NOTI + REALTIME SCORECARD (${COMPANY.toUpperCase()}, ${APP_ORDERS} App + ${CUSTOMER_ORDERS} Customer = ${APP_ORDERS + CUSTOMER_ORDERS} orders in ${secs}s) ===`);
console.log(`Captured FCM delivered: ${fcmDelivered.length} | Suppressed (unbound/duplicate): ${fcmSuppressed.length} | Realtime events: ${rtEvents.length} | WS errors: ${wsErrors}`);
const actionCounts = new Map();
for (const f of fcmDelivered) actionCounts.set(f.data.action || '(blank)', (actionCounts.get(f.data.action || '(blank)') || 0) + 1);
console.log('FCM by action:', [...actionCounts.entries()].sort().map(([k, v]) => `${k}=${v}`).join(', '));
if (fcmSuppressed.length > 0) {
  console.log('Suppressed samples:', fcmSuppressed.slice(0, 5).map((s) => `${s.data?.action}@${s.token}`).join('; '));
}

console.log('\n  ' + 'check'.padEnd(56) + '  pass   fail  rate');
let totalFail = 0;
for (const [name, c] of [...checks.entries()].sort()) {
  const tot = c.pass + c.fail;
  const pct = tot ? ((c.pass * 100) / tot).toFixed(1) : '0.0';
  const flag = c.fail > 0 ? '  <-- FAIL' : '';
  console.log('  ' + name.padEnd(56) + String(c.pass).padStart(6) + String(c.fail).padStart(7) + `  ${pct.padStart(5)}%${flag}`);
  if (c.fail > 0) {
    totalFail += c.fail;
    for (const s of c.samples) console.log(`      ✗ ${s}`);
  }
}
const dbJobs = await one(`SELECT count(*) FILTER (WHERE dead_at IS NOT NULL) dead, count(*) FILTER (WHERE dead_at IS NULL AND run_at < now() - interval '1 minute') overdue FROM jobs`);
console.log(`\nDB jobs: dead=${dbJobs.dead}, overdue=${dbJobs.overdue}`);
console.log(totalFail === 0 && fcmSuppressed.length === 0 && Number(dbJobs.dead) === 0 ? '\nFCM/NOTI AUDIT: ALL PASSED' : `\nFCM/NOTI AUDIT: FOUND ${totalFail} CHECK FAILURES, ${fcmSuppressed.length} SUPPRESSED`);

for (const ws of sockets) try { ws.close(); } catch {}
captureServer.close();
await pool.end();
process.exit(totalFail === 0 && fcmSuppressed.length === 0 ? 0 : 1);
