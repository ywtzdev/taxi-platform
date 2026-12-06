// Active User boost with Myanmar-time slots (native ACTIVE_USER_SETTINGS_GET / _UPDATE).
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import { pool } from '../src/db.js';
import { migrate } from '../scripts/migrate.js';
import { importExport } from '../scripts/import-appwrite.js';
import { validateSlots, amountAt } from '../src/native/active-users.js';

const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
let app; const tok = {};
before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate();
  const exp = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-exp-'));
  fs.cpSync(new URL('./fixtures/appwrite-schema', import.meta.url).pathname, path.join(exp, 'schema'), { recursive: true });
  fs.mkdirSync(path.join(exp, 'data'));
  await importExport(exp, { log: () => {} });
  await pool.query(fs.readFileSync(new URL('../migrations/011_active_user_slots.sql', import.meta.url), 'utf8'));
  process.env.STORAGE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'cm-store-'));
  const { buildApp } = await import('../src/app.js');
  app = await buildApp({ logger: false });
  const em = (await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings', 'settings', { appCommission: 500, adminOrderFee: 300, activeUserBoostEnabled: true, activeUserBoostAmount: 30 });
  for (const [id, phone, userId, role] of [['sup1', '09777000', '1007', 'SuperAdmin'], ['drv1', '09111000', '1001', 'Driver']]) {
    await em.create('UserAccount', id, { phone, passcode: sha('1234'), role, userId, name: id, balance: 0, cashWallet: 0, bannedUntil: 0 });
    const r = await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1', payload: { action: 'ISSUE_SESSION', phone, passcodeProof: sha('1234'), deviceId: 'd-' + id } });
    tok[id] = r.json().result.sessionToken;
  }
});
after(async () => { await app?.close(); await pool.end(); });
const bo = async (who, action, extra = {}) => (await app.inject({ method: 'POST', url: '/v1/fn/callmetaxi-v39-business-ops-v1', payload: { action, sessionToken: tok[who], ...extra } })).json();

test('slots: validation, overlap, past midnight, Myanmar time', () => {
  assert.throws(() => validateSlots([{ start: '25:00', end: '05:00', amount: 1 }]), /HH:mm/);
  assert.throws(() => validateSlots([{ start: '04:00', end: '06:00', amount: 1 }, { start: '05:30', end: '07:00', amount: 2 }]), /overlaps/);
  assert.throws(() => validateSlots([{ start: '04:00', end: '05:00', amount: 10000 }]), /0 to 9999/);
  const s = validateSlots([{ start: '05:00', end: '10:00', amount: 120 }, { start: '04:00', end: '05:00', amount: 100 }, { start: '22:00', end: '02:00', amount: 50 }]);
  assert.deepEqual(s.map((x) => x.start), ['04:00', '05:00', '22:00']);
  const mmt = (hhmm) => new Date(`2026-11-05T${hhmm}:00+06:30`);
  assert.equal(amountAt(7, s, mmt('04:00')), 100);
  assert.equal(amountAt(7, s, mmt('04:59')), 100);
  assert.equal(amountAt(7, s, mmt('05:00')), 120);
  assert.equal(amountAt(7, s, mmt('23:30')), 50);
  assert.equal(amountAt(7, s, mmt('01:59')), 50);
  assert.equal(amountAt(7, s, mmt('12:00')), 7, 'outside every slot: the default amount');
});

test('admin saves slots, everyone reads them; drivers cannot change them; old apps keep slots', async () => {
  let r = await bo('drv1', 'ACTIVE_USER_SETTINGS_UPDATE', { enabled: true, amount: 1, slots: [] });
  assert.equal(r.ok, false);
  r = await bo('sup1', 'ACTIVE_USER_SETTINGS_UPDATE', { enabled: true, amount: 30, slots: [{ start: '04:00', end: '05:00', amount: 100 }, { start: '05:00', end: '10:00', amount: 120 }] });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.result.slots.length, 2);
  r = await bo('drv1', 'ACTIVE_USER_SETTINGS_GET');
  assert.equal(r.result.defaultAmount, 30);
  assert.equal(r.result.slots[1].amount, 120);
  r = await bo('sup1', 'ACTIVE_USER_SETTINGS_UPDATE', { enabled: false, amount: 40 }); // an old app sends no slots
  assert.equal(r.result.slots.length, 2);
  assert.equal(r.result.enabled, false);
  r = await bo('sup1', 'ACTIVE_USER_SETTINGS_UPDATE', { enabled: true, amount: 40, slots: [{ start: '04:00', end: '06:00', amount: 1 }, { start: '05:00', end: '07:00', amount: 2 }] });
  assert.equal(r.ok, false);
  assert.equal(r.code, 'ACTIVE_USER_SLOTS_OVERLAP');
});
