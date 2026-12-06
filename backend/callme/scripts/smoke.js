// Staging smoke test against the running API with the REAL imported data.
// Uses one dedicated test driver (phone 0900000999, userId 8999, $id smoke-driver); touches nobody else.
//   docker compose -p callme-core exec -T api node scripts/smoke.js
import crypto from 'node:crypto';
import { pool } from '../src/db.js';
import WebSocket from 'ws';

const API = process.env.SMOKE_API || 'http://127.0.0.1:8080';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PHONE = '0900000999', PASS = sha(crypto.randomBytes(8).toString('hex')), DEVICE = 'smoke-device-' + Date.now();
const results = [];
let failed = 0;

async function step(name, fn) {
  const t = performance.now();
  try { const detail = await fn(); results.push([name, 'OK', Math.round(performance.now() - t), detail ?? '']); }
  catch (e) { failed++; results.push([name, 'FAIL', Math.round(performance.now() - t), String(e.message).slice(0, 160)]); }
}
const call = async (fnId, body) => {
  const r = await fetch(`${API}/v1/fn/${fnId}`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json() };
};
const BO = 'callmetaxi-v39-business-ops-v1';
const must = async (body) => { const r = await call(BO, body); if (!r.body.ok) throw new Error(`${body.action}: ${r.status} ${r.body.code} ${r.body.message}`); return r.body.result; };

await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId")
  VALUES ('smoke-driver',now(),now(),$1,$2,'Driver','8999','SMOKE TEST',100000,0,0,'')
  ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = '', balance = 100000`, [PHONE, PASS]);
await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","hasCng")
  VALUES ('smoke-driver-profile',now(),now(),$1,'SMOKE TEST','SMOKE-1','Test',false) ON CONFLICT DO NOTHING`, [PHONE]);
await pool.query(`UPDATE app."LegacySessionV2" SET revoked = true WHERE "accountDocumentId" = 'smoke-driver'`);

let token;
await step('wrong passcode rejected', async () => { const r = await call(BO, { action: 'ISSUE_SESSION', phone: PHONE, passcodeProof: sha('wrong'), deviceId: DEVICE }); if (r.body.code !== 'AUTH_FAILED') throw new Error(JSON.stringify(r.body)); return r.body.code; });
await step('login (ISSUE_SESSION)', async () => { token = (await must({ action: 'ISSUE_SESSION', phone: PHONE, passcodeProof: PASS, deviceId: DEVICE })).sessionToken; return 'token issued'; });
await step('CAPABILITIES', async () => JSON.stringify(await must({ action: 'CAPABILITIES', sessionToken: token })));
await step('SAVED_LOCATION_LIST (real data)', async () => `${(await must({ action: 'SAVED_LOCATION_LIST', sessionToken: token })).locations.length} locations`);
await step('ACTIVE_USERS', async () => `${(await must({ action: 'ACTIVE_USERS', sessionToken: token })).activeUsers} active`);
await step('ANNOUNCEMENT_LIST (real data)', async () => `${(await must({ action: 'ANNOUNCEMENT_LIST', sessionToken: token })).announcements?.length ?? 'ok'} announcements`);
await step('REPORT_PERSONAL_CARRY (30 days)', async () => { const endAt = Date.now(); const r = await must({ action: 'REPORT_PERSONAL_CARRY', sessionToken: token, startAt: endAt - 30 * 86400000, endAt }); return `keys: ${Object.keys(r).slice(0, 5).join(',')}`; });

const orderId = 'smoke-' + Date.now().toString(36);
let order, displayId;
await step('CREATE_MANUAL_TRIP', async () => {
  displayId = (await must({ action: 'CREATE_MANUAL_TRIP', sessionToken: token, orderDocumentId: orderId, operationKey: 'op-' + orderId + '-smoke',
    mode: 'meter', specialPriceClientVersion: 1, dongPrice: 0, driverName: 'SMOKE TEST', carNo: 'SMOKE-1' })).displayId;
  order = (await pool.query(`SELECT * FROM app."RideOrder" WHERE "$id" = $1`, [orderId])).rows[0];
  return displayId;
});
const settle = async () => {
  const cap = JSON.parse(order.specialPricingJson || '{}'), now = Date.now();
  const trip = { id: orderId, driverId: '8999', driverPhone: PHONE, driverName: 'SMOKE TEST', carNo: 'SMOKE-1', startPoint: 'A', endPoint: 'B',
    startLat: 16.8, startLng: 96.1, endLat: 16.81, endLng: 96.11, distance: 1.25, distanceSteps100m: 12, ratePerKm: cap.ratePerKm ?? 1000,
    startFare: cap.effectiveStartFare ?? 0, waitingSeconds: 0, waitingRatePerMinute: cap.waitingRatePerMinute ?? 150, waitingFare: 0,
    extraLines: [], totalExtraChargesFare: 0, extraChargesMap: {}, extraChargesRemovedMap: {}, demandFare: 0, minusDemandFare: 0, minusStops: 0,
    locations: 2, timestamp: now, startTime: now - 300000, endTime: now, date: new Date().toISOString().slice(0, 10), routePath: [],
    isManualTrip: true, isAdminOrder: true, isDongOrder: false, dongPrice: 0, adminOrderCommission: order.adminOrderCommission ?? 0,
    appCommission: order.appCommission ?? 0, serviceFee: 0, customServiceFee: 0, domeFee: 0, visibleOrderId: displayId };
  trip.distanceFare = 12 * (trip.ratePerKm / 10);
  trip.cost = trip.startFare + trip.distanceFare + trip.adminOrderCommission;
  const r = await call('callmetaxi-trip-settlement-v1', { action: 'SETTLE_TRIP', deviceId: DEVICE, trip });
  if (!r.body.ok) throw new Error(`${r.status} ${r.body.message}`);
  return r.body;
};
let balanceAfter;
await step('SETTLE_TRIP (money)', async () => {
  const before = Number((await pool.query(`SELECT balance FROM app."UserAccount" WHERE "$id"='smoke-driver'`)).rows[0].balance);
  const r = await settle();
  balanceAfter = Number((await pool.query(`SELECT balance FROM app."UserAccount" WHERE "$id"='smoke-driver'`)).rows[0].balance);
  return `cost ${r.cost}, driver wallet ${before} -> ${balanceAfter}`;
});
await step('SETTLE_TRIP retry = no double charge', async () => {
  const r = await settle();
  const b = Number((await pool.query(`SELECT balance FROM app."UserAccount" WHERE "$id"='smoke-driver'`)).rows[0].balance);
  if (!r.duplicate || b !== balanceAfter) throw new Error(`duplicate=${r.duplicate} balance ${b}`);
  return 'duplicate, balance unchanged';
});
await step('FINISH_MANUAL_TRIP', async () => { await must({ action: 'FINISH_MANUAL_TRIP', sessionToken: token, orderId }); return 'ok'; });
// ---- live tracking (test accounts only: smoke-driver 8999, smoke-creator 8998, smoke-customer S8999)
await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId")
  VALUES ('smoke-creator',now(),now(),'0900000998',$1,'Driver','8998','SMOKE CREATOR',0,0,0,'')
  ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = ''`, [PASS]);
await pool.query(`INSERT INTO app."Customer" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId","customerId",name,"bannedUntil","currentDeviceId")
  VALUES ('smoke-customer',now(),now(),'0900000997',$1,'Customer','S8999','S8999','SMOKE CUSTOMER',0,'')
  ON CONFLICT ("$id") DO UPDATE SET passcode = EXCLUDED.passcode, "currentDeviceId" = ''`, [PASS]);
await pool.query(`UPDATE app."LegacySessionV2" SET revoked = true WHERE "accountDocumentId" = 'smoke-creator'`);
await pool.query(`UPDATE app."CustomerSession" SET revoked = true WHERE "accountDocumentId" = 'smoke-customer'`);
const liveIds = ['smoke-live-c-' + Date.now().toString(36), 'smoke-live-r-' + Date.now().toString(36)];
await pool.query(`INSERT INTO app."RideOrder" ("$id","$createdAt","$updatedAt","customerPhone","pickupAddress",status,timestamp,"customerPortalOrder","creatorId","createdBy","acceptedById","acceptedBy","iceOrder","distanceOver100m","isManualTrip")
  VALUES ($1,now(),now(),'0900000997','SMOKE','accepted',$3,true,'S8999','0900000997','8999',$4,false,false,false),
         ($2,now(),now(),'0900000997','SMOKE','accepted',$3,false,'8998','0900000998','8999',$4,false,false,false)`, [liveIds[0], liveIds[1], Date.now(), PHONE]);
let ctok, rtok;
await step('live: login customer + creator', async () => {
  ctok = (await must({ action: 'ISSUE_SESSION', phone: '0900000997', passcodeProof: PASS, deviceId: DEVICE + '-c' })).sessionToken;
  rtok = (await must({ action: 'ISSUE_SESSION', phone: '0900000998', passcodeProof: PASS, deviceId: DEVICE + '-r' })).sessionToken;
  return 'ok';
});
const fixNow = () => ({ lat: 16.8, lng: 96.15, accuracy: 10, fixAt: Date.now() - 500 });
await step('live: CUSTOMER_LIVE_LOCATION_PUBLISH', async () => { const r = await must({ action: 'CUSTOMER_LIVE_LOCATION_PUBLISH', sessionToken: ctok, orderId: liveIds[0], ...fixNow() }); if (r.state !== 'SHARING') throw new Error(r.state); return r.state; });
await step('live: DRIVER_CUSTOMER_LOCATION_GET x50', async () => {
  const ms = [];
  for (let i = 0; i < 50; i++) { const t = performance.now(); const r = await must({ action: 'DRIVER_CUSTOMER_LOCATION_GET', sessionToken: token, orderId: liveIds[0] }); ms.push(performance.now() - t); if (r.state !== 'SHARING' || !r.point) throw new Error(r.state); }
  ms.sort((a, b) => a - b); return `SHARING, p50 ${Math.round(ms[25])} ms, p95 ${Math.round(ms[47])} ms`;
});
await step('live: CUSTOMER_LIVE_LOCATION_CLEAR', async () => (await must({ action: 'CUSTOMER_LIVE_LOCATION_CLEAR', sessionToken: ctok, orderId: liveIds[0] })).state);
let reqAt;
await step('live: CREATOR_DRIVER_LOCATION_REQUEST', async () => { const r = await must({ action: 'CREATOR_DRIVER_LOCATION_REQUEST', sessionToken: rtok, orderId: liveIds[1], operationKey: 'loc:' + DEVICE }); reqAt = r.requestedAt; if (r.state !== 'PENDING') throw new Error(r.state); return r.state; });
await step('live: request cooldown (60 s)', async () => { const r = await call(BO, { action: 'CREATOR_DRIVER_LOCATION_REQUEST', sessionToken: rtok, orderId: liveIds[1], operationKey: 'loc2:' + DEVICE }); if (r.body.code !== 'LOCATION_REQUEST_COOLDOWN') throw new Error(JSON.stringify(r.body)); return r.body.code; });
await step('live: DRIVER_LOCATION_SNAPSHOT_PUBLISH', async () => { const r = await must({ action: 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', sessionToken: token, orderId: liveIds[1], requestedAt: reqAt, ...fixNow(), fixAt: Date.now() }); if (r.state !== 'READY' || r.messages.length !== 1) throw new Error(JSON.stringify(r)); return r.messages[0].url; });
await step('live: PRIVATE_DRIVER_LOCATION_STATE', async () => { const r = await must({ action: 'PRIVATE_DRIVER_LOCATION_STATE', sessionToken: rtok, orderId: liveIds[1] }); return `${r.state}, ${r.messages.length} message`; });
await step('live: DRIVER_LOCATION_CAPABILITY_REGISTER', async () => JSON.stringify(await must({ action: 'DRIVER_LOCATION_CAPABILITY_REGISTER', sessionToken: token })));
await pool.query(`DELETE FROM app."RideOrder" WHERE "$id" = ANY($1)`, [liveIds]);
await pool.query(`DELETE FROM live_location_requests WHERE order_id = ANY($1)`, [liveIds]);
await pool.query(`DELETE FROM live_customer_points WHERE order_id = ANY($1)`, [liveIds]);
await pool.query(`UPDATE app."LegacySessionV2" SET revoked = true WHERE "accountDocumentId" = 'smoke-creator'`);
await pool.query(`UPDATE app."CustomerSession" SET revoked = true WHERE "accountDocumentId" = 'smoke-customer'`);

// ---- public Appwrite-compatible API (what the new app build uses directly)
const PUB = process.env.SMOKE_PUBLIC || 'https://callme.kaitykoko.net';
const DOCS = '/v1/databases/callmetaxi/collections';
const qq = (o) => encodeURIComponent(JSON.stringify(o));
const pub = async (path, { method = 'GET', body, auth = true, base = API } = {}) => {
  const r = await fetch(base + path, { method, headers: { 'content-type': 'application/json', 'x-appwrite-project': 'callme', ...(auth ? { cookie: 'callme_session=' + encodeURIComponent(token) } : {}) }, body: body ? JSON.stringify(body) : undefined });
  const t = await r.text(); let j; try { j = JSON.parse(t); } catch { j = t; }
  return { status: r.status, body: j };
};
await step('docs: anonymous phone check (no secrets)', async () => {
  const r = await pub(`${DOCS}/UserAccount/documents?queries[]=${qq({ method: 'equal', attribute: 'phone', values: [PHONE] })}&queries[]=${qq({ method: 'limit', values: [1] })}`, { auth: false });
  const keys = Object.keys(r.body.documents?.[0] || {}).filter((k) => !k.startsWith('$'));
  if (r.status !== 200 || keys.sort().join() !== 'phone,role') throw new Error(JSON.stringify(r.body).slice(0, 150)); return keys.join(',');
});
await step('docs: anonymous list refused', async () => { const r = await pub(`${DOCS}/UserAccount/documents`, { auth: false }); if (r.status !== 401) throw new Error(String(r.status)); return '401'; });
await step('docs: own account, passcode hidden', async () => {
  const r = await pub(`${DOCS}/UserAccount/documents/smoke-driver`);
  if (r.status !== 200 || 'passcode' in r.body || r.body.phone !== PHONE) throw new Error(JSON.stringify(r.body).slice(0, 150)); return `balance ${r.body.balance}`;
});
await step('docs: RideOrder list x20 (real data)', async () => {
  const ms = []; let n = 0;
  for (let i = 0; i < 20; i++) { const t = performance.now(); const r = await pub(`${DOCS}/RideOrder/documents?queries[]=${qq({ method: 'orderDesc', attribute: 'timestamp' })}&queries[]=${qq({ method: 'limit', values: [50] })}`); ms.push(performance.now() - t); if (r.status !== 200) throw new Error(String(r.status)); n = r.body.total; }
  ms.sort((a, b) => a - b); return `total ${n}, p50 ${Math.round(ms[10])} ms, p95 ${Math.round(ms[18])} ms`;
});
await step('docs: self fcmToken update ok', async () => { const r = await pub(`${DOCS}/UserAccount/documents/smoke-driver`, { method: 'PATCH', body: { data: { fcmToken: '' } } }); if (r.status !== 200) throw new Error(JSON.stringify(r.body)); return '200'; });
await step('docs: self balance write refused', async () => { const r = await pub(`${DOCS}/UserAccount/documents/smoke-driver`, { method: 'PATCH', body: { data: { balance: 99999999 } } }); if (r.status !== 401) throw new Error(String(r.status)); return '401'; });
await step('docs: sessions never exposed', async () => { const r = await pub(`${DOCS}/LegacySessionV2/documents`); if (r.status !== 401) throw new Error(String(r.status)); return '401'; });
await step('storage: imported file via ' + PUB, async () => {
  const f = (await pool.query(`SELECT bucket, id, size FROM app."_files" ORDER BY created_at DESC LIMIT 1`)).rows[0];
  if (!f) return 'no files imported yet';
  const r = await fetch(`${PUB}/v1/storage/buckets/${f.bucket}/files/${f.id}/view?project=callme`);
  const b = Buffer.from(await r.arrayBuffer());
  if (r.status !== 200 || b.length !== Number(f.size)) throw new Error(`${r.status} ${b.length}/${f.size}`);
  return `${r.headers.get('content-type')}, ${b.length} bytes`;
});
await step('realtime via ' + PUB.replace('https', 'wss') + ' (Caddy)', async () => {
  const chan = 'databases.callmetaxi.collections.ChatMessage.documents';
  const ws = new WebSocket(`${PUB.replace(/^http/, 'ws')}/v1/realtime?project=callme&channels[]=${encodeURIComponent(chan)}`, { headers: { cookie: 'callme_session=' + encodeURIComponent(token) } });
  const id = 'smoke-rt-' + Date.now().toString(36);
  try {
    await new Promise((res, rej) => { ws.once('message', (m) => JSON.parse(String(m)).type === 'connected' ? res() : rej(new Error(String(m)))); ws.once('error', rej); setTimeout(() => rej(new Error('connect timeout')), 8000); });
    const t = performance.now();
    const got = new Promise((res, rej) => { ws.on('message', (m) => { const j = JSON.parse(String(m)); if (j.data?.payload?.$id === id) res(j); }); setTimeout(() => rej(new Error('no event in 5 s')), 5000); });
    const c = await pub(`${DOCS}/ChatMessage/documents`, { method: 'POST', body: { documentId: id, data: { customId: id, chatCategory: 'smoke_test', channelId: PHONE, senderId: '8999', senderName: 'SMOKE TEST', senderPhone: PHONE, text: 'smoke', timestamp: Date.now() } } });
    if (c.status !== 201) throw new Error(JSON.stringify(c.body).slice(0, 150));
    const ev = await got;
    return `event in ${Math.round(performance.now() - t)} ms (${ev.data.events.find((e) => e.endsWith('.create'))?.split('.').slice(-1)[0]})`;
  } finally { ws.close(); await pool.query(`DELETE FROM app."ChatMessage" WHERE "$id" = $1`, [id]); await pool.query(`DELETE FROM jobs WHERE payload->>'event' LIKE $1`, ['%' + id + '%']); }
});

await step('LOGOUT_SESSION', async () => { await must({ action: 'LOGOUT_SESSION', sessionToken: token }); return 'ok'; });
await step('old session refused', async () => { const r = await call(BO, { action: 'CAPABILITIES', sessionToken: token }); if (r.body.ok) throw new Error('still valid'); return r.body.code; });

console.log('\nSMOKE TEST (staging, real data, test driver 8999)');
for (const [n, s, ms, d] of results) console.log(`  ${s === 'OK' ? '✔' : '✘'} ${n.padEnd(38)} ${String(ms).padStart(5)} ms  ${d}`);
console.log(failed ? `\n${failed} FAILED` : '\nALL PASSED');
await pool.end();
process.exit(failed ? 1 : 0);
