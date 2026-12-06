// Native live tracking: the 7 actions the app calls, with ORIGINAL session rules, over HTTP.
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
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
let app, em, live;
const tok = {};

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
  live = await import('../src/native/ride-location.js');
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300 });
  const user = (id, phone, userId, r, extra = {}) => em.create('UserAccount', id, { phone, passcode: sha('1234'), role: r, userId, name: id, balance: 50000, cashWallet: 0, bannedUntil: 0, ...extra });
  await user('drv1', '09111000', '1001', 'Driver', { fcmToken: 'token-drv1' });
  await user('drv2', '09222000', '1002', 'Driver');
  await user('crt1', '09333000', '1003', 'Driver');
  await user('adm1', '09444000', '1004', 'Admin');
  await em.create('Customer', 'cus1', { phone: '09555000', passcode: sha('1234'), role: 'Customer', userId: '3001', customerId: '3001', name: 'Cus', bannedUntil: 0, currentDeviceId: '' });
  await em.create('Customer', 'cus2', { phone: '09666000', passcode: sha('1234'), role: 'Customer', userId: '3002', customerId: '3002', name: 'Cus2', bannedUntil: 0, currentDeviceId: '' });
  for (const [k, phone] of [['drv1', '09111000'], ['drv2', '09222000'], ['crt1', '09333000'], ['adm1', '09444000'], ['cus1', '09555000'], ['cus2', '09666000']]) {
    const r = await fn({ action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId: 'dev-' + k });
    assert.ok(r.body.result?.sessionToken, k + ' login: ' + JSON.stringify(r.body));
    tok[k] = r.body.result.sessionToken;
  }
  const order = (id, data) => em.create('RideOrder', id, { status: 'accepted', timestamp: Date.now(), customerPhone: '09555000', pickupAddress: 'A', iceOrder: false, isManualTrip: false, distanceOver100m: false, ...data });
  await order('cpo1', { customerPortalOrder: true, creatorId: '3001', createdBy: '09555000', acceptedById: '1001', acceptedBy: '09111000' });
  await order('cpo2', { customerPortalOrder: true, creatorId: '3001', createdBy: '09555000', status: 'pending' });
  await order('reg1', { customerPortalOrder: false, creatorId: '1003', createdBy: '09333000', acceptedById: '1001', acceptedBy: '09111000' });
});
after(async () => { await app?.close(); await pool.end(); });

async function fn(payload) { const r = await app.inject({ method: 'POST', url: BO, payload }); return { status: r.statusCode, body: r.json() }; }
const as = (who, action, extra = {}) => fn({ action, sessionToken: tok[who], ...extra });
const fix = (o = {}) => ({ lat: 16.8, lng: 96.15, accuracy: 12.5, fixAt: Date.now() - 1000, ...o });

test('session rules come from the original code', async () => {
  assert.equal((await fn({ action: 'DRIVER_CUSTOMER_LOCATION_GET', sessionToken: 'nope', orderId: 'cpo1' })).body.code, 'SESSION_INVALID');
  assert.equal((await fn({ action: 'DRIVER_CUSTOMER_LOCATION_GET', orderId: 'cpo1' })).status, 400);
});

test('customer -> driver pickup location: publish, read, ordering, freshness, authorization, stop', async () => {
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.state, 'NO_GPS');
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1' })).body.result.state, 'NO_GPS');
  const p = fix();
  const pub = await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...p });
  assert.equal(pub.status, 200, JSON.stringify(pub.body));
  assert.deepEqual([pub.body.ok, pub.body.action, pub.body.result.state, pub.body.result.published], [true, 'CUSTOMER_LIVE_LOCATION_PUBLISH', 'SHARING', true]);
  const got = (await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result;
  assert.equal(got.state, 'SHARING'); assert.equal(got.orderId, 'cpo1');
  assert.deepEqual([got.point.lat, got.point.lng, got.point.fixAt], [p.lat, p.lng, p.fixAt]);
  // an older fix arriving late never replaces a newer one
  const late = await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix({ lat: 1, fixAt: p.fixAt - 500 }) });
  assert.equal(late.body.result.published, false);
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.point.lat, p.lat);
  // stale / inaccurate / fake fixes are rejected
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix({ fixAt: Date.now() - 60000 }) })).body.code, 'RIDE_GPS_INVALID');
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix({ accuracy: 300 }) })).body.code, 'RIDE_GPS_INVALID');
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix({ lat: 0, lng: 0 }) })).body.code, 'RIDE_GPS_INVALID');
  // only the owner customer may publish, only the assigned driver may read
  assert.equal((await as('cus2', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix() })).body.code, 'LOCATION_CUSTOMER_REQUIRED');
  assert.equal((await as('drv1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix() })).body.code, 'LOCATION_CUSTOMER_REQUIRED');
  assert.equal((await as('drv2', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.code, 'LOCATION_PARTICIPANT_REQUIRED');
  assert.equal((await as('cus1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.code, 'LOCATION_PARTICIPANT_REQUIRED');
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'reg1' })).body.code, 'LOCATION_PARTICIPANT_REQUIRED');
  // no driver yet -> WAITING; missing order -> 404
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo2', ...fix() })).body.result.state, 'WAITING');
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'zzz', ...fix() })).status, 404);
  // driver re-assigned -> the old driver's point is not shown to anyone
  await em.update('RideOrder', 'cpo1', { acceptedById: '1002', acceptedBy: '09222000' });
  assert.equal((await as('drv2', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.state, 'NO_GPS');
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.code, 'LOCATION_PARTICIPANT_REQUIRED');
  await em.update('RideOrder', 'cpo1', { acceptedById: '1001', acceptedBy: '09111000' });
  // clear -> STOPPED and the point is gone; departed -> STOPPED; completed -> CLOSED
  await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix({ fixAt: Date.now() }) });
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_CLEAR', { orderId: 'cpo1' })).body.result.state, 'STOPPED');
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.state, 'NO_GPS');
  await em.update('RideOrder', 'cpo1', { distanceOver100m: true });
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix() })).body.result.state, 'STOPPED');
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.state, 'STOPPED');
  await em.update('RideOrder', 'cpo1', { status: 'completed' });
  assert.equal((await as('cus1', 'CUSTOMER_LIVE_LOCATION_PUBLISH', { orderId: 'cpo1', ...fix() })).body.result.state, 'CLOSED');
  assert.equal((await as('drv1', 'DRIVER_CUSTOMER_LOCATION_GET', { orderId: 'cpo1' })).body.result.state, 'CLOSED');
});

test('creator asks driver for location: request, push, snapshot, cooldown, idempotency, authorization', async () => {
  const s0 = (await as('crt1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).body.result;
  assert.deepEqual([s0.state, s0.messages.length, s0.nextAllowedAt], ['READY', 0, 0]);
  assert.equal((await as('drv1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:x' })).body.code, 'LOCATION_CREATOR_REQUIRED');
  assert.equal((await as('drv2', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).body.code, 'LOCATION_PARTICIPANT_REQUIRED');
  assert.equal((await as('adm1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).status, 200, 'staff may view');
  assert.equal((await as('cus1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'cpo1' })).body.code, 'REGULAR_PRIVATE_CHAT_REQUIRED');

  const r1 = await as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:1' });
  assert.equal(r1.status, 200, JSON.stringify(r1.body));
  const { requestedAt } = r1.body.result;
  assert.equal(r1.body.result.state, 'PENDING'); assert.equal(r1.body.result.duplicate, false);
  assert.equal(r1.body.result.nextAllowedAt - requestedAt, 60000);
  // The push is fire-and-forget; its log entry gets its reason once the Firebase module has loaded.
  for (let i = 0; i < 100 && !(live.pushLog.at(-1)?.reason || live.pushLog.at(-1)?.sent); i++) await new Promise((r) => setTimeout(r, 20));
  const push = live.pushLog.at(-1);
  assert.deepEqual([push.orderId, push.requestedAt, push.driverUserId, push.reason], ['reg1', requestedAt, '1001', 'FIREBASE_NOT_CONFIGURED'], 'push attempted for the driver token');
  assert.equal((await as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:1' })).body.result.duplicate, true, 'same key = same request');
  assert.equal((await as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:2' })).body.code, 'LOCATION_REQUEST_COOLDOWN');

  // driver answers the push with a fresh fix
  assert.equal((await as('drv2', 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId: 'reg1', requestedAt, ...fix() })).body.code, 'LOCATION_DRIVER_REQUIRED');
  assert.equal((await as('drv1', 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId: 'reg1', requestedAt: requestedAt + 1, ...fix({ fixAt: Date.now() }) })).body.code, 'LOCATION_REQUEST_NOT_FOUND');
  assert.equal((await as('drv1', 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId: 'reg1', requestedAt, ...fix({ fixAt: requestedAt - 5000 }) })).body.code, 'LOCATION_FRESH_FIX_REQUIRED');
  const f = fix({ fixAt: Date.now(), lat: 16.81234, lng: 96.12345 });
  const pub = await as('drv1', 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId: 'reg1', requestedAt, ...f });
  assert.equal(pub.status, 200, JSON.stringify(pub.body));
  assert.equal(pub.body.result.state, 'READY');
  assert.deepEqual(pub.body.result.messages.map((m) => [m.url, m.timestamp]), [['https://maps.google.com/?q=16.81234,96.12345', f.fixAt]]);
  assert.equal((await as('drv1', 'DRIVER_LOCATION_SNAPSHOT_PUBLISH', { orderId: 'reg1', requestedAt, ...f })).body.result.duplicate, true);
  const s1 = (await as('crt1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).body.result;
  assert.equal(s1.messages.length, 1); assert.ok(s1.messages[0].id.startsWith('loc_'));
  assert.equal((await pool.query(`SELECT count(*)::int n FROM app."ChatMessage"`)).rows[0].n, 0, 'no chat rows written');

  // unanswered request -> UNAVAILABLE after 15 s
  await pool.query(`UPDATE live_location_requests SET next_allowed_at = 0`);
  const r2 = (await as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:3' })).body.result;
  assert.equal(r2.state, 'PENDING');
  // capability register re-pushes the pending request
  await new Promise((r) => setTimeout(r, 100));
  const before = live.pushLog.length;
  assert.deepEqual((await as('drv1', 'DRIVER_LOCATION_CAPABILITY_REGISTER')).body.result, { registered: true, pending: 1 });
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(live.pushLog.length, before + 1);
  await pool.query(`UPDATE live_location_requests SET expires_at = 1 WHERE state = 'PENDING'`);
  assert.equal((await as('crt1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).body.result.state, 'UNAVAILABLE');

  // concurrent requests with different keys: exactly one wins
  await pool.query(`UPDATE live_location_requests SET next_allowed_at = 0`);
  const many = await Promise.all([1, 2, 3, 4, 5].map((i) => as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'race:' + i })));
  assert.equal(many.filter((r) => r.status === 200).length, 1, JSON.stringify(many.map((r) => r.body.code)));
  assert.equal(many.filter((r) => r.body.code === 'LOCATION_REQUEST_COOLDOWN').length, 4);

  // closed order
  await em.update('RideOrder', 'reg1', { status: 'completed' });
  assert.equal((await as('crt1', 'PRIVATE_DRIVER_LOCATION_STATE', { orderId: 'reg1' })).body.result.state, 'CLOSED');
  await pool.query(`UPDATE live_location_requests SET next_allowed_at = 0`);
  assert.equal((await as('crt1', 'CREATOR_DRIVER_LOCATION_REQUEST', { orderId: 'reg1', operationKey: 'loc:9' })).body.code, 'LOCATION_REQUEST_CLOSED');
});

test('Appwrite executions endpoint routes live actions too', async () => {
  const r = await app.inject({ method: 'POST', url: '/v1/functions/callmetaxi-v39-business-ops-v1/executions',
    payload: { body: JSON.stringify({ action: 'DRIVER_LOCATION_CAPABILITY_REGISTER', sessionToken: tok.drv2 }), async: false } });
  assert.equal(r.statusCode, 201);
  assert.deepEqual(JSON.parse(r.json().responseBody), { ok: true, action: 'DRIVER_LOCATION_CAPABILITY_REGISTER', result: { registered: true, pending: 0 } });
});
