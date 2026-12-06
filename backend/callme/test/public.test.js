// Public Appwrite-compatible API: documents rules, cookie session, wallet actions, storage, realtime.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import WebSocket from 'ws';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const DOCS = '/v1/databases/callmetaxi/collections';
let app, em, base;
const cookie = {};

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
  await app.listen({ port: 0, host: '127.0.0.1' });
  base = `127.0.0.1:${app.server.address().port}`;
  em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300 });
  const user = (id, phone, userId, role, extra = {}) => em.create('UserAccount', id, { phone, passcode: sha('1234'), role, userId, name: id, balance: 1000, cashWallet: 5000, bannedUntil: 0, ...extra });
  await user('drv1', '09111000', '1001', 'Driver');
  await user('drv2', '09222000', '1002', 'Driver');
  await user('adm1', '09444000', '1004', 'Admin');
  await user('sup1', '09777000', '1007', 'SuperAdmin');
  await em.create('Customer', 'cus1', { phone: '09555000', passcode: sha('1234'), role: 'Customer', userId: '3001', customerId: '3001', name: 'Cus', bannedUntil: 0, currentDeviceId: '' });
  for (const [k, phone] of [['drv1', '09111000'], ['drv2', '09222000'], ['adm1', '09444000'], ['sup1', '09777000'], ['cus1', '09555000']]) {
    const r = await app.inject({ method: 'POST', url: '/v1/functions/callmetaxi-v39-business-ops-v1/executions',
      payload: { body: JSON.stringify({ action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId: 'dev-' + k }) } });
    const set = String(r.headers['set-cookie'] || '');
    assert.match(set, /^callme_session=[^;]+; Path=\/; .*HttpOnly; Secure/, k + ' cookie');
    cookie[k] = set.split(';')[0];
  }
  const order = (id, data) => em.create('RideOrder', id, { status: 'pending', timestamp: Date.now(), customerPhone: '09555000', pickupAddress: 'A', ...data });
  await order('o-cus', { customerPortalOrder: true, creatorId: '3001', createdBy: '09555000' });
  await order('o-drv', { customerPortalOrder: false, creatorId: '1001', createdBy: '09111000' });
});
after(async () => { await app?.close(); await pool.end(); });

const q = (method, attribute, values) => encodeURIComponent(JSON.stringify({ method, ...(attribute ? { attribute } : {}), ...(values !== undefined ? { values: [].concat(values) } : {}) }));
const req = async (who, method, url, payload) => {
  const r = await app.inject({ method, url, payload, headers: { ...(who ? { cookie: cookie[who] } : {}), 'x-appwrite-project': 'callme' } });
  return { status: r.statusCode, body: r.body ? (() => { try { return r.json(); } catch { return r.body; } })() : null, raw: r };
};
const bo = async (who, action, extra = {}) => {
  const token = decodeURIComponent(cookie[who].split('=')[1]);
  const r = await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1', payload: { action, sessionToken: token, ...extra } });
  return r.json();
};

test('UserAccount: passcode never leaves; anonymous only learns whether a phone is registered', async () => {
  const mine = await req('drv1', 'GET', `${DOCS}/UserAccount/documents?queries[]=${q('equal', 'phone', '09111000')}`);
  assert.equal(mine.status, 200);
  assert.equal(mine.body.total, 1); assert.equal(mine.body.documents[0].balance, 1000);
  assert.equal('passcode' in mine.body.documents[0], false);
  for (const k of ['$id', '$collectionId', '$databaseId', '$createdAt', '$updatedAt', '$permissions']) assert.ok(k in mine.body.documents[0], k);
  const anon = await req(null, 'GET', `${DOCS}/UserAccount/documents?queries[]=${q('equal', 'phone', '09111000')}&queries[]=${q('limit', null, 1)}`);
  assert.equal(anon.status, 200);
  assert.deepEqual(Object.keys(anon.body.documents[0]).filter((k) => !k.startsWith('$')).sort(), ['phone', 'role']);
  assert.equal((await req(null, 'GET', `${DOCS}/UserAccount/documents`)).status, 401);
  assert.equal((await req(null, 'GET', `${DOCS}/UserAccount/documents/drv1`)).status, 401);
  assert.equal((await req(null, 'GET', `${DOCS}/LegacySessionV2/documents`)).status, 401);
  assert.equal((await req('sup1', 'GET', `${DOCS}/LegacySessionV2/documents`)).body.type, 'user_unauthorized', 'sessions are never exposed');
});

test('UserAccount writes: self fields yes, money/role no; staff hierarchy', async () => {
  assert.equal((await req('drv1', 'PATCH', `${DOCS}/UserAccount/documents/drv1`, { data: { fcmToken: 'tok-1' } })).status, 200);
  assert.equal((await req('drv1', 'PATCH', `${DOCS}/UserAccount/documents/drv1`, { data: { balance: 999999 } })).status, 401);
  assert.equal((await req('drv1', 'PATCH', `${DOCS}/UserAccount/documents/drv1`, { data: { role: 'SuperAdmin' } })).status, 401);
  assert.equal((await req('drv1', 'PATCH', `${DOCS}/UserAccount/documents/drv2`, { data: { fcmToken: 'x' } })).status, 401);
  assert.equal((await req(null, 'PATCH', `${DOCS}/UserAccount/documents/drv1`, { data: { fcmToken: 'x' } })).status, 401);
  assert.equal((await req('adm1', 'PATCH', `${DOCS}/UserAccount/documents/drv2`, { data: { balance: 2000 } })).status, 200, 'staff deposit review');
  assert.equal((await req('adm1', 'PATCH', `${DOCS}/UserAccount/documents/drv2`, { data: { role: 'SuperAdmin' } })).status, 401);
  assert.equal((await req('adm1', 'PATCH', `${DOCS}/UserAccount/documents/sup1`, { data: { bannedUntil: 1 } })).status, 401);
  assert.equal((await req('sup1', 'PATCH', `${DOCS}/UserAccount/documents/drv2`, { data: { bannedUntil: 0 } })).status, 200);
  assert.equal((await req('drv1', 'POST', `${DOCS}/UserAccount/documents`, { documentId: 'x1', data: { phone: '1', role: 'Driver', userId: '9' } })).status, 401);
});

test('customers see only their own orders; drivers see the board', async () => {
  const c = await req('cus1', 'GET', `${DOCS}/RideOrder/documents`);
  assert.deepEqual(c.body.documents.map((d) => d.$id), ['o-cus']);
  assert.equal((await req('cus1', 'GET', `${DOCS}/RideOrder/documents/o-drv`)).status, 404);
  assert.equal((await req('drv2', 'GET', `${DOCS}/RideOrder/documents`)).body.total, 2);
  assert.equal((await req('drv1', 'PATCH', `${DOCS}/RideOrder/documents/o-drv`, { data: { status: 'completed' } })).status, 401, 'orders change only through actions');
  assert.equal((await req(null, 'GET', `${DOCS}/RideOrder/documents`)).status, 401);
});

test('chat: sender must be yourself (system notices allowed for members); push trigger still queued', async () => {
  const msg = (extra) => ({ documentId: 'unique()', data: { customId: crypto.randomUUID(), chatCategory: 'support_chats', channelId: '09111000', senderId: '1001', senderName: 'drv1', senderPhone: '09111000', text: 'hi', timestamp: Date.now(), ...extra } });
  const ok = await req('drv1', 'POST', `${DOCS}/ChatMessage/documents`, msg());
  assert.equal(ok.status, 201, JSON.stringify(ok.body));
  assert.equal((await req('drv1', 'POST', `${DOCS}/ChatMessage/documents`, msg({ senderPhone: '09222000', senderId: '1002' }))).status, 401);
  assert.equal((await req('drv1', 'POST', `${DOCS}/ChatMessage/documents`, msg({ senderId: 'system', senderPhone: 'Admin' }))).status, 201);
  assert.equal((await req(null, 'POST', `${DOCS}/ChatMessage/documents`, msg())).status, 401);
  const jobs = (await pool.query(`SELECT count(*)::int n FROM jobs WHERE payload->>'event' LIKE '%ChatMessage.documents.${ok.body.$id}.create'`)).rows[0].n;
  assert.ok(jobs >= 1, 'push-events still triggered by direct writes');
});

test('registration before login: create pending only, read own status without secrets', async () => {
  const data = { phone: '09888000', passcode: sha('9'), name: 'New', carType: 'Probox', carNo: '1A-1', township: 'T', licenseNo: 'L', hasCng: false, status: 'pending', selectedRole: '', initialWallet: 0, userId: '', requestedAt: Date.now(), reviewedAt: 0, reviewedBy: '', declineReason: '', fcmToken: 'tok' };
  assert.equal((await req(null, 'POST', `${DOCS}/RegistrationRequest/documents`, { documentId: 'reg1', data: { ...data, status: 'approved' } })).status, 401);
  assert.equal((await req(null, 'POST', `${DOCS}/RegistrationRequest/documents`, { documentId: 'reg1', data: { ...data, initialWallet: 50000 } })).status, 401);
  assert.equal((await req(null, 'POST', `${DOCS}/RegistrationRequest/documents`, { documentId: 'reg1', data })).status, 201);
  const st = await req(null, 'GET', `${DOCS}/RegistrationRequest/documents?queries[]=${q('equal', 'phone', '09888000')}&queries[]=${q('limit', null, 1)}`);
  assert.equal(st.body.documents[0].status, 'pending');
  assert.equal('passcode' in st.body.documents[0], false); assert.equal('fcmToken' in st.body.documents[0], false);
  assert.equal((await req(null, 'GET', `${DOCS}/RegistrationRequest/documents`)).status, 401);
  // Staff approval copies the stored passcode into the new account: it is the argon2id hash of the proof, never the raw proof.
  const copied = (await req('adm1', 'GET', `${DOCS}/RegistrationRequest/documents`)).body.documents[0].passcode;
  assert.match(copied, /^\$argon2id\$/, 'stored hashed');
  assert.equal(await (await import('../src/credentials.js')).verifyProof(copied, sha('9')), true, 'the copied hash still verifies the applicant proof');
  assert.equal((await req(null, 'PATCH', `${DOCS}/RegistrationRequest/documents/reg1`, { data: { status: 'pending' } })).status, 401, 'only after a decline');
});

test('redeem codes: generate debits cash wallet, apply credits once, races credit once, direct writes refused', async () => {
  assert.equal((await req('drv1', 'POST', `${DOCS}/RedeemCode/documents`, { documentId: 'unique()', data: { code: 'X', amount: 100, status: 'active', createdBy: '09111000', timestamp: 1 } })).status, 401);
  const g = await bo('drv1', 'DRIVER_REDEEM_GENERATE', { amount: 1500, operationKey: 'k1' });
  assert.equal(g.ok, true, JSON.stringify(g)); assert.match(g.result.code, /^TAXI-[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  assert.equal((await bo('drv1', 'DRIVER_REDEEM_GENERATE', { amount: 1500, operationKey: 'k1' })).result.duplicate, true);
  assert.equal((await em.get('UserAccount', 'drv1')).cashWallet, 3500);
  assert.equal((await bo('drv1', 'DRIVER_REDEEM_GENERATE', { amount: 999999, operationKey: 'k2' })).code, 'CASH_WALLET_INSUFFICIENT');
  // driver2 can look the code up by exact value (the app does) but not list others' codes
  assert.equal((await req('drv2', 'GET', `${DOCS}/RedeemCode/documents?queries[]=${q('equal', 'code', g.result.code)}`)).body.documents.length, 1);
  assert.equal((await req('drv2', 'GET', `${DOCS}/RedeemCode/documents`)).body.documents.length, 0);
  const before = (await em.get('UserAccount', 'drv2')).balance;
  const races = await Promise.all([1, 2, 3, 4].map(() => bo('drv2', 'DRIVER_REDEEM_APPLY', { code: g.result.code.toLowerCase() })));
  assert.equal(races.filter((r) => r.ok).length, 1, JSON.stringify(races.map((r) => r.code)));
  assert.ok(races.filter((r) => !r.ok).every((r) => r.code === 'REDEEM_CODE_USED'));
  assert.equal((await em.get('UserAccount', 'drv2')).balance, before + 1500);
  assert.equal((await em.list('WalletHistory', [])).docs.filter((d) => d.userId === '1002' && d.type === 'redeem_code').length, 1);
  assert.equal((await bo('drv2', 'DRIVER_REDEEM_APPLY', { code: 'NOPE' })).code, 'REDEEM_CODE_NOT_FOUND');
  assert.equal((await bo('cus1', 'DRIVER_REDEEM_APPLY', { code: g.result.code })).code, 'DRIVER_ACCOUNT_REQUIRED');
});

test('storage: upload (plain + chunked), public view, anonymous limits, delete by members', async () => {
  const upload = async (who, bytes, type, headers = {}, id = 'unique()') => {
    const form = new FormData(); form.append('fileId', id); form.append('file', new Blob([bytes], { type }), 'a.bin');
    const r = new Request('http://x/', { method: 'POST', body: form });
    const payload = Buffer.from(await r.arrayBuffer());
    const res = await app.inject({ method: 'POST', url: '/v1/storage/buckets/pickup_media_bucket/files', payload, headers: { 'content-type': r.headers.get('content-type'), ...(who ? { cookie: cookie[who] } : {}), ...headers } });
    return { status: res.statusCode, body: res.json() };
  };
  const img = crypto.randomBytes(2000);
  const up = await upload('drv1', img, 'image/jpeg');
  assert.equal(up.status, 201, JSON.stringify(up.body));
  const view = await app.inject({ method: 'GET', url: `/v1/storage/buckets/pickup_media_bucket/files/${up.body.$id}/view?project=callme` });
  assert.equal(view.statusCode, 200); assert.equal(view.headers['content-type'], 'image/jpeg'); assert.ok(Buffer.from(view.rawPayload).equals(img));
  assert.equal((await upload(null, Buffer.from('x'), 'application/x-sh')).status, 400, 'anonymous: audio/image only');
  assert.equal((await upload(null, Buffer.from('voice'), 'audio/mp4')).status, 201);
  { // Android recording without a content type: the .m4a name decides (was "File extension not allowed")
    const form = new FormData(); form.append('fileId', 'unique()'); form.append('file', new Blob([Buffer.from('voice2')], { type: 'application/octet-stream' }), 'rec_123.m4a');
    const r = new Request('http://x/', { method: 'POST', body: form });
    const res = await app.inject({ method: 'POST', url: '/v1/storage/buckets/pickup_media_bucket/files', payload: Buffer.from(await r.arrayBuffer()), headers: { 'content-type': r.headers.get('content-type') } });
    assert.equal(res.statusCode, 201, res.body);
    const v = await app.inject({ method: 'GET', url: `/v1/storage/buckets/pickup_media_bucket/files/${res.json().$id}/view` });
    assert.equal(v.headers['content-type'], 'audio/mp4');
  }
  // chunked (SDK > 5 MB): two chunks
  const big = crypto.randomBytes(3000), id = 'chunked1';
  const c1 = await upload('drv1', big.subarray(0, 2000), 'audio/mp4', { 'content-range': 'bytes 0-1999/3000' }, id);
  assert.equal(c1.status, 201);
  const c2 = await upload('drv1', big.subarray(2000), 'audio/mp4', { 'content-range': 'bytes 2000-2999/3000', 'x-appwrite-id': id }, id);
  assert.equal(c2.status, 201, JSON.stringify(c2.body)); assert.equal(c2.body.sizeOriginal, 3000);
  const got = await app.inject({ method: 'GET', url: `/v1/storage/buckets/pickup_media_bucket/files/${id}/view` });
  assert.ok(Buffer.from(got.rawPayload).equals(big));
  assert.equal((await req(null, 'DELETE', `/v1/storage/buckets/pickup_media_bucket/files/${id}`)).status, 401);
  assert.equal((await req('drv2', 'DELETE', `/v1/storage/buckets/pickup_media_bucket/files/${id}`)).status, 401, 'non-owner cannot delete another driver file');
  assert.equal((await req('drv1', 'DELETE', `/v1/storage/buckets/pickup_media_bucket/files/${id}`)).status, 204);
  assert.equal((await req('adm1', 'DELETE', `/v1/storage/buckets/pickup_media_bucket/files/${up.body.$id}`)).status, 204, 'staff can delete any file');
  assert.equal((await app.inject({ method: 'GET', url: `/v1/storage/buckets/nope/files/${up.body.$id}/view` })).statusCode, 404);
  // Pre-registered buckets (TestOrderAudioV1, AppGuideUsageImageV1) work across all workers even when initially empty.
  const testAudioForm = new FormData(); testAudioForm.append('fileId', 'ta1'); testAudioForm.append('file', new Blob([Buffer.from('fakeaudio')], { type: 'audio/mp4' }), 'ta1.m4a');
  const testAudioReq = new Request('http://x/', { method: 'POST', body: testAudioForm });
  const taUp = await app.inject({ method: 'POST', url: '/v1/storage/buckets/TestOrderAudioV1/files', payload: Buffer.from(await testAudioReq.arrayBuffer()), headers: { 'content-type': testAudioReq.headers.get('content-type'), cookie: cookie.adm1 } });
  assert.equal(taUp.statusCode, 201, taUp.body);
  assert.equal((await app.inject({ method: 'GET', url: '/v1/storage/buckets/TestOrderAudioV1/files/ta1/view' })).statusCode, 200);
});

test('ACL hardening: non-staff cannot read others private account, profile, trip or support chat fields', async () => {
  const otherAcc = await req('drv1', 'GET', `${DOCS}/UserAccount/documents/drv2`);
  assert.equal(otherAcc.status, 200);
  assert.equal(otherAcc.body.role, 'Driver');
  for (const secret of ['passcode', 'fcmToken', 'currentDeviceId', 'balance', 'cashWallet', 'bannedUntil']) {
    assert.equal(secret in otherAcc.body, false, `other UserAccount must hide ${secret}`);
  }
  await em.create('DriverProfile', 'dp-drv2', { phone: '09222000', name: 'D2', carType: 'Probox', carNo: '1A-2', township: 'SecretTown', licenseNo: 'LIC-999' });
  const otherProf = await req('drv1', 'GET', `${DOCS}/DriverProfile/documents/dp-drv2`);
  assert.equal(otherProf.status, 200);
  assert.equal(otherProf.body.carNo, '1A-2');
  assert.equal('licenseNo' in otherProf.body, false);
  assert.equal('township' in otherProf.body, false);
  const staffProf = await req('adm1', 'GET', `${DOCS}/DriverProfile/documents/dp-drv2`);
  assert.equal(staffProf.body.licenseNo, 'LIC-999');
  await em.create('TripRecord', 'tr-drv1', { driverId: '1001', driverPhone: '09111000', timestamp: Date.now() });
  await em.create('TripRecord', 'tr-drv2', { driverId: '1002', driverPhone: '09222000', timestamp: Date.now() });
  assert.deepEqual((await req('drv1', 'GET', `${DOCS}/TripRecord/documents`)).body.documents.map((d) => d.$id), ['tr-drv1']);
  assert.equal((await req('drv1', 'GET', `${DOCS}/TripRecord/documents/tr-drv2`)).status, 404);
  assert.equal((await req('adm1', 'GET', `${DOCS}/TripRecord/documents`)).body.documents.length, 2);
  await em.create('ChatMessage', 'cm-sup-drv1', { customId: 'cm-sup-drv1', chatCategory: 'support_chats', channelId: '09111000', senderId: '1001', senderName: 'drv1', senderPhone: '09111000', text: 'private help', timestamp: Date.now() });
  assert.equal((await req('drv2', 'GET', `${DOCS}/ChatMessage/documents/cm-sup-drv1`)).status, 404);
  assert.equal((await req('drv1', 'GET', `${DOCS}/ChatMessage/documents/cm-sup-drv1`)).status, 200);
  assert.equal((await req('adm1', 'GET', `${DOCS}/ChatMessage/documents/cm-sup-drv1`)).status, 200);
});

test('X-Callme-Session header works and is mirrored into the SDK cookie jar (for realtime)', async () => {
  const token = decodeURIComponent(cookie.drv1.split('=')[1]);
  const r = await app.inject({ method: 'GET', url: `${DOCS}/UserAccount/documents/drv1`, headers: { 'x-callme-session': token } });
  assert.equal(r.statusCode, 200);
  assert.equal(String(r.headers['set-cookie']).split(';')[0], cookie.drv1);
  const again = await app.inject({ method: 'GET', url: `${DOCS}/UserAccount/documents/drv1`, headers: { 'x-callme-session': token, cookie: cookie.drv1 } });
  assert.equal(again.headers['set-cookie'], undefined, 'no cookie churn');
  const bad = await app.inject({ method: 'GET', url: `${DOCS}/UserAccount/documents/drv1`, headers: { 'x-callme-session': 'bogus' } });
  assert.equal(bad.statusCode, 401); assert.equal(bad.headers['set-cookie'], undefined);
});

test('realtime: Appwrite protocol, only readable documents, passcode stripped, logout cookie cleared', async () => {
  const open = (who, channels) => new Promise((resolve, reject) => {
    const qs = channels.map((c) => 'channels[]=' + encodeURIComponent(c)).join('&');
    const ws = new WebSocket(`ws://${base}/v1/realtime?project=callme&${qs}`, { headers: who ? { cookie: cookie[who] } : {} });
    const got = [];
    ws.on('message', (m) => { const j = JSON.parse(String(m)); if (j.type === 'connected') resolve({ ws, got }); else got.push(j); });
    ws.on('error', reject);
  });
  const chat = 'databases.callmetaxi.collections.ChatMessage.documents', users = 'databases.callmetaxi.collections.UserAccount.documents';
  const d = await open('drv2', [chat, users]);
  const adm = await open('adm1', [chat]);
  const a = await open(null, [chat, users]);
  const cu = await open('cus1', [chat]);
  await req('drv1', 'POST', `${DOCS}/ChatMessage/documents`, { documentId: 'rt-sup', data: { customId: 'c-sup', chatCategory: 'support_chats', channelId: '09111000', senderId: '1001', senderName: 'drv1', senderPhone: '09111000', text: 'private', timestamp: Date.now() } });
  await req('drv1', 'POST', `${DOCS}/ChatMessage/documents`, { documentId: 'rt1', data: { customId: 'c', chatCategory: 'public_messages', channelId: 'public', senderId: '1001', senderName: 'drv1', senderPhone: '09111000', text: 'hello', timestamp: Date.now() } });
  await req('drv1', 'PATCH', `${DOCS}/UserAccount/documents/drv1`, { data: { fcmToken: 'tok-2' } });
  await new Promise((r) => setTimeout(r, 300));
  assert.equal(d.got.find((m) => m.data.payload.$id === 'rt-sup'), undefined, 'driver must not receive another driver support chat');
  assert.ok(adm.got.find((m) => m.data.payload.$id === 'rt-sup'), 'staff receives support chat');
  const ev = d.got.find((m) => m.data.payload.$id === 'rt1');
  assert.ok(ev, JSON.stringify(d.got));
  assert.equal(ev.type, 'event');
  assert.ok(ev.data.events.includes('databases.callmetaxi.collections.ChatMessage.documents.rt1.create'));
  assert.ok(ev.data.events.some((e) => e.endsWith('.create')));
  assert.ok(ev.data.channels.includes(chat)); assert.equal(typeof ev.data.timestamp, 'string');
  const u = d.got.find((m) => m.data.payload.$id === 'drv1');
  assert.ok(u && !('passcode' in u.data.payload) && !('fcmToken' in u.data.payload) && !('balance' in u.data.payload), 'user event hides sensitive fields');
  assert.equal(a.got.length, 0, 'anonymous socket gets nothing private');
  assert.equal(cu.got.length, 0, 'customer does not see driver chats');
  for (const s of [d, adm, a, cu]) s.ws.close();
  // logout clears the cookie
  const token = decodeURIComponent(cookie.drv2.split('=')[1]);
  const lo = await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1', payload: { action: 'LOGOUT_SESSION', sessionToken: token }, headers: { cookie: cookie.drv2 } });
  assert.match(String(lo.headers['set-cookie']), /callme_session=; Path=\/; Max-Age=0/);
  assert.equal((await req('drv2', 'GET', `${DOCS}/RideOrder/documents`)).status, 401, 'old session = anonymous');
});

test('list cache: hits are exact, every write (and rollback) is respected', async () => {
  assert.ok(em.cached.has('SavedLocation'), 'trigger installed by the importer');
  const loc = (name) => ({ name, latitude: 16.8, longitude: 96.1, mapLink: 'https://maps.google.com/?q=16.8,96.1', createdByUserId: '1', updatedByUserId: '1', createdAtMs: 1, updatedAtMs: 1, enabled: true, featured: false });
  const list = async () => (await bo('drv1', 'SAVED_LOCATION_LIST')).result.locations.map((l) => l.name).sort();
  await em.create('SavedLocation', 'sl1', loc('A'));
  assert.deepEqual(await list(), ['A']);
  assert.deepEqual(await list(), ['A'], 'cached');
  await em.create('SavedLocation', 'sl2', loc('B'));
  assert.deepEqual(await list(), ['A', 'B'], 'insert invalidates');
  await pool.query(`UPDATE app."SavedLocation" SET name = 'C' WHERE "$id" = 'sl2'`);
  assert.deepEqual(await list(), ['A', 'C'], 'even a raw SQL update invalidates');
  const c = await pool.connect();
  await c.query('BEGIN'); await c.query(`DELETE FROM app."SavedLocation" WHERE "$id" = 'sl1'`); await c.query('ROLLBACK'); c.release();
  assert.deepEqual(await list(), ['A', 'C'], 'rolled-back write changes nothing');
  await pool.query(`DELETE FROM app."SavedLocation"`);
  assert.deepEqual(await list(), []);
  const r = await bo('drv1', 'SAVED_LOCATION_LIST'); r.result.locations.push('x');
  assert.deepEqual(await list(), [], 'callers cannot corrupt the cache');
});

test('driver positions from a phone with a wrong clock get the server time', async () => {
  const tenMinutesAgo = Date.now() - 600_000;
  const r = await req('drv1', 'POST', `${DOCS}/ActiveDriverLocation/documents`, { documentId: 'loc-drv1', data: { phone: '09111000', lat: 16.8, lng: 96.15, lastUpdated: tenMinutesAgo } });
  assert.equal(r.status, 201, JSON.stringify(r.body));
  assert.ok(Math.abs(r.body.lastUpdated - Date.now()) < 5000, 'wrong clock replaced');
  const ok = Date.now() - 3000; // a correct clock is kept exactly
  const u = await req('drv1', 'PATCH', `${DOCS}/ActiveDriverLocation/documents/loc-drv1`, { data: { lastUpdated: ok } });
  assert.equal(u.body.lastUpdated, ok);
  const ahead = await req('drv1', 'PATCH', `${DOCS}/ActiveDriverLocation/documents/loc-drv1`, { data: { lastUpdated: Date.now() + 20_000 } });
  assert.ok(ahead.body.lastUpdated <= Date.now(), 'a fix time in the future becomes the server time');
});
