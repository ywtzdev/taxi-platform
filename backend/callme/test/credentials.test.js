// Passcode storage: argon2id on every write path; old raw proofs keep working until converted.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
let app, em;
const issue = async (phone, proof) => (await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1',
  payload: { action: 'ISSUE_SESSION', phone, passcodeProof: proof, deviceId: 'cred-' + phone } })).json();
const stored = async (c, id) => (await pool.query(`SELECT passcode FROM app."${c}" WHERE "$id"=$1`, [id])).rows[0].passcode;
before(async () => {
  assert.match(new URL(process.env.DATABASE_URL).pathname, /_test$/);
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await migrate();
  process.env.PUBLIC_API_ENABLED = 'true'; process.env.PUSH_DELIVERY_ENABLED = 'false';
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-store-'));
  app = await (await import('../src/app.js')).buildApp({ logger: false });
  em = (await import('../src/compat/registry.js')).getEmulator();
  const required = (c, data) => Object.assign(Object.fromEntries([...em.col(c).attrs].filter(([, a]) => a.required)
    .map(([k, a]) => [k, a.array ? [] : a.type === 'boolean' ? false : ['integer', 'double'].includes(a.type) ? Math.max(0, a.min || 0) : ''])), data);
  await em.create('UserAccount', 'u-new', required('UserAccount', { phone: '0977000001', passcode: sha('1111'), role: 'Driver', userId: '7001', balance: 5000 }));
  // a pre-migration row: raw proof written straight into the table (as imported data was)
  await em.create('UserAccount', 'u-old', required('UserAccount', { phone: '0977000002', passcode: 'x', role: 'Driver', userId: '7002', balance: 5000 }));
  await pool.query(`UPDATE app."UserAccount" SET passcode=$1 WHERE "$id"='u-old'`, [sha('2222')]);
});
after(async () => { await app?.close(); await pool.end(); });

test('writes through the emulator store argon2id, and login verifies it', async () => {
  assert.match(await stored('UserAccount', 'u-new'), /^\$argon2id\$v=19\$m=19456,t=2,p=1\$/);
  assert.equal((await issue('0977000001', sha('1111'))).ok, true);
  assert.equal((await issue('0977000001', sha('9999'))).code, 'AUTH_FAILED');
  await em.update('UserAccount', 'u-new', { passcode: sha('3333') });
  assert.match(await stored('UserAccount', 'u-new'), /^\$argon2id\$/);
  assert.equal((await issue('0977000001', sha('3333'))).ok, true);
  assert.equal((await issue('0977000001', sha('1111'))).code, 'AUTH_FAILED');
});

test('raw legacy proofs still log in, and the conversion script hardens them without changing the login', async () => {
  assert.equal(await stored('UserAccount', 'u-old'), sha('2222'));
  assert.equal((await issue('0977000002', sha('2222'))).ok, true);
  const { spawnSync } = await import('node:child_process');
  const r = spawnSync(process.execPath, ['scripts/harden-credentials.js'], { env: process.env, encoding: 'utf8' });
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.doesNotMatch(r.stdout + r.stderr, new RegExp(sha('2222')));
  assert.match(await stored('UserAccount', 'u-old'), /^\$argon2id\$/);
  assert.equal((await issue('0977000002', sha('2222'))).ok, true);
  assert.equal((await issue('0977000002', sha('0000'))).code, 'AUTH_FAILED');
});
