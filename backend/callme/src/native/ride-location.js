// Live tracking (native). Seven business-ops actions the current Android app calls but the deployed
// Appwrite function never implemented (they returned ACTION_UNSUPPORTED):
//
//   Customer-portal orders (customer -> assigned driver, pickup marker):
//     CUSTOMER_LIVE_LOCATION_PUBLISH  customer, every 5 s   -> {orderId,state,published?,serverNow}
//     CUSTOMER_LIVE_LOCATION_CLEAR    customer, on stop     -> {orderId,state:"STOPPED",serverNow}
//     DRIVER_CUSTOMER_LOCATION_GET    driver, every 5 s     -> {orderId,state,point|null,serverNow}
//   Regular orders (order creator asks the accepted driver for one fresh GPS fix):
//     PRIVATE_DRIVER_LOCATION_STATE   creator/driver/staff  -> {orderId,state,serverNow,nextAllowedAt,requestedAt,messages}
//     CREATOR_DRIVER_LOCATION_REQUEST creator               -> same + duplicate; FCM data push to the driver
//     DRIVER_LOCATION_SNAPSHOT_PUBLISH driver (from that push) -> same + duplicate
//     DRIVER_LOCATION_CAPABILITY_REGISTER driver, on app foreground -> re-pushes a still-pending request
//
// Identity and session rules are the ORIGINAL ones (actorFromSession from the deployed code).
// Points live in UNLOGGED tables: one row per order, overwritten in place, never in the documents API.
// Snapshot results are returned in the state response only (no ChatMessage rows -> nothing duplicated).
import crypto from 'node:crypto';


const POINT_MAX_AGE_MS = 30_000;        // customer point shown to the driver at most this old
const CUSTOMER_FIX_MAX_AGE_MS = 15_000; // a published customer fix must be this fresh
const CUSTOMER_MAX_ACCURACY_M = 80;
const REQUEST_PENDING_MS = 15_000;      // driver has this long to answer a request
const REQUEST_COOLDOWN_MS = 60_000;     // one request per order per minute
const SNAPSHOT_FIX_MAX_AGE_MS = 10_000;
const SNAPSHOT_MAX_ACCURACY_M = 80;
const MESSAGES_KEPT = 20;

class LiveError extends Error {
  constructor(status, code, message = code) { super(message); this.status = status; this.publicCode = code; }
}
const fail = (status, code, message) => { throw new LiveError(status, code, message); };
const text = (v) => (v == null ? '' : String(v)).trim();
const lower = (v) => text(v).toLowerCase();
const role = (v) => lower(v).replaceAll(' ', '');
const RECEIVING_ROLES = new Set(['driver', 'admin', 'superadmin', 'monitor']);
const STAFF_ROLES = new Set(['superadmin', 'admin', 'monitor']);
const CLOSED_STATUSES = new Set(['completed', 'complete', 'cancelled', 'canceled', 'frozen', 'archived', 'deleted', 'expired', 'rejected']);
const PICKUP_DONE_STATUSES = new Set(['in_progress', 'started', 'driving']);

const closed = (o) => o.iceOrder === true || CLOSED_STATUSES.has(lower(o.status).replaceAll('_', ''));
const pickupStopped = (o) => o.distanceOver100m === true || PICKUP_DONE_STATUSES.has(lower(o.status));
const hasDriver = (o) => text(o.acceptedById) !== '' && text(o.acceptedBy) !== '';
const isAssignedDriver = (actor, o) => RECEIVING_ROLES.has(role(actor.role)) && hasDriver(o)
  && text(o.acceptedById) === text(actor.userId) && text(o.acceptedBy) === text(actor.phone);
// Same test the app uses to show the request button (creatorId AND createdBy).
const isCreator = (actor, o) => role(actor.role) !== 'customer' && text(actor.userId) !== ''
  && text(o.creatorId) === text(actor.userId) && text(o.createdBy) === text(actor.phone);

function orderIdOf(body) {
  const id = body.orderId;
  if (typeof id !== 'string' || !id.trim() || id.length > 128) fail(400, 'LOCATION_ORDER_REQUIRED', 'orderId is required');
  return id.trim();
}
async function loadOrder(api, orderId) {
  const order = await api.maybeGet('RideOrder', orderId);
  if (!order) fail(404, 'ORDER_NOT_FOUND', 'Order not found');
  return order;
}

/** A real, fresh GPS fix from the body, null when the body carries none, 400 when it is malformed. */
function readFix(body, now, maxAgeMs, maxAccuracy) {
  const keys = ['lat', 'lng', 'fixAt', 'accuracy'];
  if (keys.every((k) => body[k] === undefined || body[k] === null)) return null;
  const lat = Number(body.lat), lng = Number(body.lng), fixAt = Number(body.fixAt), accuracy = Number(body.accuracy);
  if (keys.some((k) => typeof body[k] !== 'number') || !Number.isFinite(lat) || !Number.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180
    || (lat === 0 && lng === 0) || !Number.isSafeInteger(fixAt) || fixAt > now + 30_000 || now - fixAt > maxAgeMs
    || !Number.isFinite(accuracy) || accuracy < 0 || accuracy > maxAccuracy) fail(400, 'RIDE_GPS_INVALID', 'Fresh real GPS required');
  return { lat, lng, fixAt, accuracy };
}

// ---------------------------------------------------------------- customer -> driver (customer orders)

async function customerPublish({ api, client }, actor, body, clear) {
  const now = Date.now(), orderId = orderIdOf(body);
  if (role(actor.role) !== 'customer') fail(403, 'LOCATION_CUSTOMER_REQUIRED', 'Customer account required');
  const order = await loadOrder(api, orderId);
  if (order.customerPortalOrder !== true || text(actor.userId) === '' || text(order.creatorId) !== text(actor.userId))
    fail(403, 'LOCATION_CUSTOMER_REQUIRED', 'Customer order required');
  const stop = closed(order) ? 'CLOSED' : (clear || pickupStopped(order)) ? 'STOPPED' : !hasDriver(order) ? 'WAITING' : null;
  if (stop) {
    await client.query('DELETE FROM live_customer_points WHERE order_id = $1', [orderId]);
    return { orderId, state: stop, serverNow: now };
  }
  const fix = readFix(body, now, CUSTOMER_FIX_MAX_AGE_MS, CUSTOMER_MAX_ACCURACY_M);
  if (!fix) return { orderId, state: 'NO_GPS', serverNow: now };
  // One row per order; a late (older) fix never replaces a newer one.
  const r = await client.query(
    `INSERT INTO live_customer_points AS p (order_id, customer_user_id, driver_user_id, lat, lng, accuracy, fix_at, received_at)
     VALUES ($1,$2,$3,$4,$5,$6,$7,$8)
     ON CONFLICT (order_id) DO UPDATE SET customer_user_id = EXCLUDED.customer_user_id, driver_user_id = EXCLUDED.driver_user_id,
       lat = EXCLUDED.lat, lng = EXCLUDED.lng, accuracy = EXCLUDED.accuracy, fix_at = EXCLUDED.fix_at, received_at = EXCLUDED.received_at
     WHERE p.fix_at < EXCLUDED.fix_at OR p.driver_user_id <> EXCLUDED.driver_user_id`,
    [orderId, text(actor.userId), text(order.acceptedById), fix.lat, fix.lng, fix.accuracy, fix.fixAt, now]);
  return { orderId, state: 'SHARING', published: r.rowCount === 1, fixAt: fix.fixAt, serverNow: now };
}

async function driverCustomerGet({ api, client }, actor, body) {
  const now = Date.now(), orderId = orderIdOf(body);
  const order = await loadOrder(api, orderId);
  if (order.customerPortalOrder !== true || !isAssignedDriver(actor, order)) fail(403, 'LOCATION_PARTICIPANT_REQUIRED', 'Assigned driver required');
  const stop = closed(order) ? 'CLOSED' : pickupStopped(order) ? 'STOPPED' : null;
  if (stop) return { orderId, state: stop, point: null, serverNow: now };
  const row = (await client.query('SELECT * FROM live_customer_points WHERE order_id = $1', [orderId])).rows[0];
  const fixAt = Number(row?.fix_at), receivedAt = Number(row?.received_at);
  const fresh = row && row.driver_user_id === text(order.acceptedById) && row.customer_user_id === text(order.creatorId)
    && now - fixAt <= POINT_MAX_AGE_MS && now - receivedAt <= POINT_MAX_AGE_MS;
  return fresh
    ? { orderId, state: 'SHARING', point: { lat: row.lat, lng: row.lng, fixAt, accuracy: row.accuracy }, serverNow: now }
    : { orderId, state: 'NO_GPS', point: null, serverNow: now };
}

// ---------------------------------------------------------------- creator <- driver snapshot (regular orders)

async function regularOrder(api, body) {
  const orderId = orderIdOf(body), order = await loadOrder(api, orderId);
  if (order.customerPortalOrder === true) fail(403, 'REGULAR_PRIVATE_CHAT_REQUIRED', 'Regular order required');
  return order;
}

async function locationState(client, order, now) {
  const orderId = order.$id;
  const base = { orderId, serverNow: now, nextAllowedAt: 0, requestedAt: 0, messages: [] };
  if (!hasDriver(order)) return { ...base, state: closed(order) ? 'CLOSED' : 'WAITING' };
  const creator = text(order.creatorId), driver = text(order.acceptedById);
  const rows = (await client.query(
    `SELECT * FROM live_location_requests WHERE order_id = $1 AND creator_user_id = $2 AND driver_user_id = $3
      ORDER BY requested_at DESC LIMIT $4`, [orderId, creator, driver, MESSAGES_KEPT])).rows;
  const last = rows[0];
  // Cooldown is per order (whoever the driver is), so look at the newest request overall.
  const newest = (await client.query('SELECT next_allowed_at FROM live_location_requests WHERE order_id = $1 ORDER BY requested_at DESC LIMIT 1', [orderId])).rows[0];
  const messages = rows.filter((r) => r.state === 'READY').reverse()
    .map((r) => ({ id: 'loc_' + r.request_id.slice(0, 32), url: r.url, timestamp: Number(r.fix_at) }));
  const state = closed(order) ? 'CLOSED' : !last || last.state === 'READY' ? 'READY' : now <= Number(last.expires_at) ? 'PENDING' : 'UNAVAILABLE';
  return { ...base, state, nextAllowedAt: Number(newest?.next_allowed_at || 0), requestedAt: Number(last?.requested_at || 0), messages };
}

async function privateState({ api, client }, actor, body) {
  const order = await regularOrder(api, body);
  if (!isCreator(actor, order) && !isAssignedDriver(actor, order) && !STAFF_ROLES.has(role(actor.role)))
    fail(403, 'LOCATION_PARTICIPANT_REQUIRED', 'Private Chat access is required');
  return locationState(client, order, Date.now());
}

async function creatorRequest({ api, client, after }, actor, body) {
  const now = Date.now(), order = await regularOrder(api, body);
  if (!isCreator(actor, order)) fail(403, 'LOCATION_CREATOR_REQUIRED', 'Only the Order Creator can request the driver location');
  if (closed(order)) fail(409, 'LOCATION_REQUEST_CLOSED', 'This trip is closed');
  if (!hasDriver(order) || order.isManualTrip === true) fail(409, 'LOCATION_DRIVER_REQUIRED', 'No driver has accepted this order');
  const key = body.operationKey;
  if (typeof key !== 'string' || !key || key.length > 128) fail(400, 'LOCATION_OPERATION_REQUIRED', 'operationKey is required');
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', ['live-location:' + order.$id]);
  const id = crypto.createHash('sha256').update(JSON.stringify([text(actor.userId), order.$id, key])).digest('hex');
  const old = (await client.query('SELECT driver_user_id FROM live_location_requests WHERE request_id = $1', [id])).rows[0];
  if (old) {
    if (old.driver_user_id !== text(order.acceptedById)) fail(409, 'LOCATION_REQUEST_ASSIGNMENT_CHANGED', 'The driver changed');
    return { ...await locationState(client, order, now), duplicate: true };
  }
  const newest = (await client.query('SELECT next_allowed_at FROM live_location_requests WHERE order_id = $1 ORDER BY requested_at DESC LIMIT 1', [order.$id])).rows[0];
  if (newest && now < Number(newest.next_allowed_at)) fail(429, 'LOCATION_REQUEST_COOLDOWN', 'Please wait before asking again');
  await client.query(
    `INSERT INTO live_location_requests (request_id, order_id, creator_user_id, driver_user_id, requested_at, expires_at, next_allowed_at, state)
     VALUES ($1,$2,$3,$4,$5,$6,$7,'PENDING')`,
    [id, order.$id, text(order.creatorId), text(order.acceptedById), now, now + REQUEST_PENDING_MS, now + REQUEST_COOLDOWN_MS]);
  // Old requests of this order are history only; keep the table small.
  await client.query(`DELETE FROM live_location_requests WHERE order_id = $1 AND request_id NOT IN
    (SELECT request_id FROM live_location_requests WHERE order_id = $1 ORDER BY requested_at DESC LIMIT $2)`, [order.$id, MESSAGES_KEPT]);
  const driver = { userId: text(order.acceptedById), phone: text(order.acceptedBy) };
  after(() => pushSnapshotRequest(api, driver, order.$id, now));
  return { ...await locationState(client, order, now), duplicate: false };
}

async function snapshotPublish({ api, client }, actor, body) {
  const now = Date.now(), order = await regularOrder(api, body);
  if (!isAssignedDriver(actor, order)) fail(403, 'LOCATION_DRIVER_REQUIRED', 'Assigned driver required');
  if (closed(order)) fail(409, 'LOCATION_REQUEST_CLOSED', 'This trip is closed');
  const requestedAt = Number(body.requestedAt);
  if (!Number.isSafeInteger(requestedAt) || requestedAt <= 0) fail(400, 'LOCATION_REQUEST_TIMESTAMP_REQUIRED', 'requestedAt is required');
  const req = (await client.query(
    `SELECT * FROM live_location_requests WHERE order_id = $1 AND driver_user_id = $2 AND creator_user_id = $3 AND requested_at = $4 FOR UPDATE`,
    [order.$id, text(actor.userId), text(order.creatorId), requestedAt])).rows[0];
  if (!req) fail(403, 'LOCATION_REQUEST_NOT_FOUND', 'No such location request');
  if (req.state === 'READY') return { ...await locationState(client, order, now), duplicate: true };
  const fix = readFix(body, now, SNAPSHOT_FIX_MAX_AGE_MS, SNAPSHOT_MAX_ACCURACY_M);
  if (!fix || now > Number(req.expires_at) || fix.fixAt < requestedAt) fail(409, 'LOCATION_FRESH_FIX_REQUIRED', 'A fresh GPS fix is required');
  const url = `https://maps.google.com/?q=${fix.lat},${fix.lng}`;
  await client.query(`UPDATE live_location_requests SET state = 'READY', url = $2, fix_at = $3 WHERE request_id = $1`, [req.request_id, url, fix.fixAt]);
  return { ...await locationState(client, order, now), duplicate: false };
}

async function capabilityRegister({ api, client, after }, actor) {
  const now = Date.now();
  if (!RECEIVING_ROLES.has(role(actor.role))) return { registered: false };
  await client.query(`INSERT INTO live_driver_capability (user_id, registered_at) VALUES ($1,$2)
    ON CONFLICT (user_id) DO UPDATE SET registered_at = EXCLUDED.registered_at`, [text(actor.userId), now]);
  // A request whose push was missed (app was closed / token changed) is pushed again now.
  const pending = (await client.query(`SELECT order_id, requested_at FROM live_location_requests
    WHERE driver_user_id = $1 AND state = 'PENDING' AND expires_at > $2`, [text(actor.userId), now])).rows;
  const driver = { userId: text(actor.userId), phone: text(actor.phone) };
  for (const p of pending) after(() => pushSnapshotRequest(api, driver, p.order_id, Number(p.requested_at)));
  return { registered: true, pending: pending.length };
}

// ---------------------------------------------------------------- FCM

let messaging = null;
async function fcm() {
  if(messaging!==null)return messaging;
  // Firebase that is not initialised throws here; record it as "not configured" instead of losing the reason.
  try{messaging=(await import('../notifications.js')).getMessaging();}catch{return null;}
  return messaging;
}
export const pushLog = [];   // last pushes (tests / diagnostics), bounded

/** Data push the app routes to DriverSnapshotService (FcmService: action DRIVER_LOCATION_SNAPSHOT_V1). */
async function pushSnapshotRequest(api, driver, orderId, requestedAt) {
  const rows = await api.list('UserAccount', [JSON.stringify({ method: 'equal', attribute: 'userId', values: [driver.userId] }),
    JSON.stringify({ method: 'select', values: ['userId', 'phone', 'fcmToken'] }), JSON.stringify({ method: 'limit', values: [2] })]);
  const account = rows.documents?.length === 1 ? rows.documents[0] : null;
  const token = text(account?.fcmToken);
  const entry = { orderId, requestedAt, driverUserId: driver.userId, sent: false, reason: '' };
  pushLog.push(entry); if (pushLog.length > 50) pushLog.shift();
  if (!token || text(account.phone) !== driver.phone) { entry.reason = 'NO_TOKEN'; return; }
  if (process.env.PUSH_DELIVERY_ENABLED === 'false') { entry.reason = 'DELIVERY_DISABLED'; return; }
  const m = await fcm();
  if (!m) { entry.reason = 'FIREBASE_NOT_CONFIGURED'; return; }
  try {
    await m.send({ token, data: { action: 'DRIVER_LOCATION_SNAPSHOT_V1', orderId, requestedAt: String(requestedAt),
      recipientPhone: driver.phone, recipientUserId: driver.userId }, android: { priority: 'high', ttl: REQUEST_PENDING_MS } });
    entry.sent = true;
  } catch (e) { entry.reason = e?.code || 'FCM_ERROR'; console.error('live-location push failed', e?.code || e?.message); }
}

// ---------------------------------------------------------------- entry point

export const LIVE_HANDLERS = {
  CUSTOMER_LIVE_LOCATION_PUBLISH: (ctx, a, b) => customerPublish(ctx, a, b, false),
  CUSTOMER_LIVE_LOCATION_CLEAR: (ctx, a, b) => customerPublish(ctx, a, b, true),
  DRIVER_CUSTOMER_LOCATION_GET: driverCustomerGet,
  PRIVATE_DRIVER_LOCATION_STATE: privateState,
  CREATOR_DRIVER_LOCATION_REQUEST: creatorRequest,
  DRIVER_LOCATION_SNAPSHOT_PUBLISH: snapshotPublish,
  DRIVER_LOCATION_CAPABILITY_REGISTER: capabilityRegister,
};
