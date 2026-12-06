// Database console: login, documents CRUD through the emulator, passcode reset, storage list, audit, read-only SQL.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import { hash } from '@node-rs/argon2';
import pg from 'pg';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASSWORD = 'correct horse battery';
let app, cookie = '';

before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await pool.query(`DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='callme_console_ro') THEN
      CREATE ROLE callme_console_ro NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS; END IF; END $$;
    GRANT USAGE ON SCHEMA app, public TO callme_console_ro;
    GRANT SELECT ON ALL TABLES IN SCHEMA app, public TO callme_console_ro;
    GRANT callme_console_ro TO CURRENT_USER;`);
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-store-'));
  const pw = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'cm-pw-')), 'console-password');
  fs.writeFileSync(pw, await hash(PASSWORD));
  process.env.CONSOLE_PASSWORD_FILE = pw;
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  const em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300 });
  for (const [id, phone, userId, role] of [['sup1', '09777000', '1007', 'SuperAdmin'], ['drv1', '09111000', '1001', 'Driver'], ['drv2', '09222000', '1002', 'Driver']]) {
    await em.create('UserAccount', id, { phone, passcode: sha('1234'), role, userId, name: 'Name ' + id, balance: 1000, cashWallet: 0, bannedUntil: 0 });
  }
});
after(async () => { await app?.close(); await pool.end(); });

const call = (method, url, payload, headers = {}) => app.inject({ method, url, payload, headers: { cookie, 'x-console': '1', ...headers } });

test('console page and API need the password', async () => {
  assert.equal((await app.inject({ method: 'GET', url: '/console' })).statusCode, 200);
  assert.match((await app.inject({ method: 'GET', url: '/console' })).headers['content-security-policy'], /default-src 'self'/);
  assert.equal((await app.inject({ method: 'GET', url: '/console/api/overview' })).statusCode, 401);
  assert.equal((await app.inject({ method: 'POST', url: '/console/api/login', payload: { password: 'wrong' } })).statusCode, 401);
  const ok = await app.inject({ method: 'POST', url: '/console/api/login', payload: { password: PASSWORD } });
  assert.equal(ok.statusCode, 200);
  assert.match(ok.headers['set-cookie'], /HttpOnly; Secure; SameSite=Strict/);
  cookie = ok.headers['set-cookie'].split(';')[0];
  // changes need the X-Console header (cross-site forms cannot send it)
  assert.equal((await app.inject({ method: 'POST', url: '/console/api/sql', payload: { query: 'SELECT 1' }, headers: { cookie } })).statusCode, 403);
  const ov = JSON.parse((await call('GET', '/console/api/overview')).body);
  assert.ok(ov.collections.some((c) => c.id === 'UserAccount'));
});

test('list with search, filters and sort', async () => {
  let r = JSON.parse((await call('GET', '/console/api/collections/UserAccount/documents?search=09111')).body);
  assert.deepEqual(r.documents.map((d) => d.$id), ['drv1']);
  const filters = encodeURIComponent(JSON.stringify([{ attribute: 'role', method: 'equal', value: 'Driver' }, { attribute: 'balance', method: 'greaterThanEqual', value: '1000' }]));
  r = JSON.parse((await call('GET', `/console/api/collections/UserAccount/documents?filters=${filters}&sort=userId&dir=asc`)).body);
  assert.deepEqual(r.documents.map((d) => d.$id), ['drv1', 'drv2']);
  assert.equal(r.total, 2);
  const csv = await call('GET', `/console/api/collections/UserAccount/export?filters=${filters}`);
  assert.match(csv.headers['content-type'], /text\/csv/);
  assert.equal(csv.body.trim().split('\r\n').length, 3);
});

test('create, update (validated, conflict-safe), delete, all audited', async () => {
  let r = await call('POST', '/console/api/collections/UserAccount/documents', { documentId: 'new1', data: { phone: '09333000', passcode: sha('1111'), role: 'Driver', userId: '1003', name: 'New' } });
  assert.equal(r.statusCode, 201);
  r = await call('PATCH', '/console/api/collections/UserAccount/documents/new1', { data: { balance: 'lots' } });
  assert.equal(r.statusCode, 400); // schema validation, like Appwrite
  const doc = JSON.parse((await call('GET', '/console/api/collections/UserAccount/documents/new1')).body).document;
  r = await call('PATCH', '/console/api/collections/UserAccount/documents/new1', { data: { name: 'Renamed', phone: doc.phone }, expect: { name: doc.name, phone: doc.phone } });
  assert.equal(r.statusCode, 200);
  assert.equal(JSON.parse(r.body).name, 'Renamed');
  r = await call('PATCH', '/console/api/collections/UserAccount/documents/new1', { data: { name: 'Stale' }, expect: { name: doc.name } });
  assert.equal(r.statusCode, 409); // the first save changed "name" after this editor opened it
  await pool.query(`UPDATE app."UserAccount" SET "fcmToken" = 'from-the-app', "$updatedAt" = now() WHERE "$id" = 'new1'`);
  r = await call('PATCH', '/console/api/collections/UserAccount/documents/new1', { data: { name: 'Final' }, expect: { name: 'Renamed' } });
  assert.equal(r.statusCode, 200); // the app touching other fields never blocks a console save
  const audit = JSON.parse((await call('GET', '/console/api/audit?collection=UserAccount&docId=new1')).body).entries;
  assert.deepEqual(audit.map((a) => a.action), ['update', 'update', 'create']);
  assert.deepEqual(audit[1].before, { name: 'New' }); // only the changed field
  assert.equal((await call('DELETE', '/console/api/collections/UserAccount/documents/new1')).statusCode, 200);
  assert.equal((await call('GET', '/console/api/collections/UserAccount/documents/new1')).statusCode, 404);
  const bulk = JSON.parse((await call('POST', '/console/api/collections/UserAccount/bulk-delete', { ids: ['nope'] })).body);
  assert.equal(bulk.deleted, 0);
});

test('new passcode works for app sign-in', async () => {
  assert.equal((await call('POST', '/console/api/collections/UserAccount/documents/drv2/passcode', { passcode: '12' })).statusCode, 400);
  assert.equal((await call('POST', '/console/api/collections/UserAccount/documents/drv2/passcode', { passcode: '987654' })).statusCode, 200);
  const login = await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1', payload: { action: 'ISSUE_SESSION', phone: '09222000', passcodeProof: sha('987654'), deviceId: 'dev-x' } });
  assert.equal(JSON.parse(login.body).ok, true);
});

test('SQL is one read-only statement', async () => {
  let r = await call('POST', '/console/api/sql', { query: `SELECT name, role FROM app."UserAccount" WHERE role = 'SuperAdmin'` });
  assert.equal(r.statusCode, 200);
  assert.deepEqual(JSON.parse(r.body).rows, [['Name sup1', 'SuperAdmin']]);
  r = await call('POST', '/console/api/sql', { query: `UPDATE app."UserAccount" SET name = 'x'` });
  assert.equal(r.statusCode, 400);
  r = await call('POST', '/console/api/sql', { query: `COMMIT; UPDATE app."UserAccount" SET name = 'x'` });
  assert.equal(r.statusCode, 400);
  r = await call('POST', '/console/api/sql', { query: `COPY (SELECT 1) TO PROGRAM 'id'` });
  assert.equal(r.statusCode, 400);
  r = await call('POST', '/console/api/sql', { query: `SELECT pg_read_file('/etc/passwd')` });
  assert.equal(r.statusCode, 400);
  const names = (await pool.query(`SELECT DISTINCT name FROM app."UserAccount"`)).rows.map((x) => x.name);
  assert.ok(!names.includes('x'));
});

test('storage list and logout', async () => {
  const r = JSON.parse((await call('GET', '/console/api/storage/pickup_media_bucket')).body);
  assert.equal(r.total, 0);
  await call('POST', '/console/api/logout');
  assert.equal((await call('GET', '/console/api/overview')).statusCode, 401);
});

test('edits from other tools (Adminer, psql) are announced to the apps; our own are not doubled', async () => {
  const url = process.env.DATABASE_URL;
  const listen = new pg.Client({ connectionString: url, application_name: 'callme-core-test-listener' });
  await listen.connect();
  const got = [];
  listen.on('notification', (n) => { if (n.channel === 'rt') got.push(JSON.parse(n.payload)); });
  await listen.query('LISTEN rt');
  const adminer = new pg.Client({ connectionString: url, application_name: 'adminer' });
  await adminer.connect();
  await adminer.query(`UPDATE app."UserAccount" SET name = 'Edited in Adminer' WHERE "$id" = 'drv1'`);
  await pool.query(`UPDATE app."UserAccount" SET name = 'Edited by callme-core' WHERE "$id" = 'drv1'`); // pool = callme-core
  await new Promise((r) => setTimeout(r, 300));
  await adminer.end(); await listen.end();
  const external = got.filter((m) => m.ref === 'drv1');
  assert.deepEqual(external, [{ c: 'UserAccount', t: 'update', ref: 'drv1' }]);
});

test('schema cleanup (migration 009) removes only what no code uses', async () => {
  const p = pool;
  await p.query(fs.readFileSync(new URL('../migrations/009_schema_cleanup.sql', import.meta.url), 'utf8'));
  const cols = (await p.query(`SELECT column_name FROM information_schema.columns WHERE table_schema = 'app' AND table_name = 'Customer'`)).rows.map((r) => r.column_name);
  for (const gone of ['gender', 'email', 'accountStatus', 'defaultPaymentMethod', 'lastLoginAt', 'legacyCustomerAccountId']) assert.ok(!cols.includes(gone), gone);
  for (const kept of ['phone', 'passcode', 'walletBalance', 'legacyUserAccountId', 'currentDeviceId']) assert.ok(cols.includes(kept), kept);
  const s = (await p.query(`SELECT schema FROM app."_schema" WHERE collection = 'Customer'`)).rows[0].schema;
  assert.ok(!s.attributes.some((a) => a.key === 'email'));
  assert.equal((await p.query(`SELECT to_regclass('app."RideLocationPrivateV1"') t`)).rows[0].t, null);
  assert.equal((await p.query(`SELECT to_regclass('app."RideOrder_idx_visible_id"') t`)).rows[0].t, null);
  assert.ok((await p.query(`SELECT to_regclass('app."RideOrder_idx_status_time"') t`)).rows[0].t, 'used indexes stay');
});

test('console sessions live in the database (any API process accepts them); logout and throttling', async () => {
  const ok = await app.inject({ method: 'POST', url: '/console/api/login', payload: { password: PASSWORD } });
  assert.equal(ok.statusCode, 200);
  cookie = ok.headers['set-cookie'].split(';')[0];
  const token = cookie.split('=').slice(1).join('=');
  const rows = (await pool.query('SELECT token_hash FROM console_session')).rows.map((r) => r.token_hash);
  assert.ok(rows.includes(sha(token)) && !rows.includes(token), 'only the token hash is stored');
  assert.equal(JSON.parse((await call('GET', '/console/api/me')).body).authed, true);
  await call('POST', '/console/api/logout');
  assert.equal(JSON.parse((await call('GET', '/console/api/me')).body).authed, false);
  assert.equal((await call('GET', '/console/api/overview')).statusCode, 401);
  for (let i = 0; i < 5; i++) assert.equal((await app.inject({ method: 'POST', url: '/console/api/login', payload: { password: 'wrong' + i } })).statusCode, 401);
  assert.equal((await app.inject({ method: 'POST', url: '/console/api/login', payload: { password: PASSWORD } })).statusCode, 429);
});
