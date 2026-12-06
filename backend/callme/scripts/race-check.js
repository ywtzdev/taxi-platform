// Accept-race check against a scratch stack (never live): ORDERS app orders (GLOBAL dispatch, real
// worker fan-out), RACERS drivers press Accept together when the accept lock ends. For every order it
// reports each response code, latency, and the database truth afterwards (claim row, order state).
// Env: TARGET (api), DATABASE_URL (scratch *_test db), DRIVERS, ORDERS, RACERS. Uses lt-* test accounts.
import crypto from 'node:crypto';
import { pool } from '../src/db.js';
if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) throw new Error('race-check only runs on a *_test database');
const TARGET = process.env.TARGET, BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const DRIVERS = Number(process.env.DRIVERS || 60), ORDERS = Number(process.env.ORDERS || 12), RACERS = Number(process.env.RACERS || 10);
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex'), PASS = sha('race-' + Date.now());
const phone = (i) => '0986' + String(i).padStart(6, '0');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const bo = async (token, action, extra = {}) => {
  const t = performance.now();
  const r = await fetch(TARGET + BO, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ action, sessionToken: token, ...extra }) });
  const j = await r.json().catch(() => ({}));
  return { status: r.status, ok: j.ok === true, code: j.code || '', ms: Math.round(performance.now() - t), result: j.result };
};
const cleanup = async () => {
  await pool.query(`DELETE FROM app."DispatchOffer" WHERE "orderId" IN (SELECT "$id" FROM app."RideOrder" WHERE "createdBy" LIKE '0986%')`);
  await pool.query(`DELETE FROM app."DispatchClaim" WHERE "orderId" IN (SELECT "$id" FROM app."RideOrder" WHERE "createdBy" LIKE '0986%')`);
  await pool.query(`DELETE FROM app."RideOrder" WHERE "createdBy" LIKE '0986%'`);
  await pool.query(`DELETE FROM app."ActiveDriverLocation" WHERE "$id" LIKE 'rc-loc-%'`);
  await pool.query(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" LIKE 'rc-d-%'`);
  await pool.query(`DELETE FROM app."UserAccount" WHERE "$id" LIKE 'rc-d-%'`);
};
await cleanup();
await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId")
  SELECT 'rc-d-'||i, now(), now(), '0986'||lpad(i::text,6,'0'), $1, 'Driver', 'RC'||i, 'RACE '||i, 100000, 0, 0, '' FROM generate_series(0,$2-1) i`, [PASS, DRIVERS]);
await pool.query(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking")
  SELECT 'rc-loc-'||i, now(), now(), '0986'||lpad(i::text,6,'0'), 'Driver', 16.8, 96.15, 0, $2::bigint, false FROM generate_series(0,$1-1) i`, [DRIVERS, Date.now()]);
const tok = [];
for (let i = 0; i < DRIVERS; i++) tok.push((await bo('', 'ISSUE_SESSION', { phone: phone(i), passcodeProof: PASS, deviceId: 'rc-' + i })).result?.sessionToken);
const settings = (await pool.query(`SELECT "appCommission" FROM app."AppSettings" LIMIT 1`).catch(() => ({ rows: [] }))).rows[0] || {};
const summary = { orders: 0, oneWinner: 0, noWinner: 0, multi: 0, codes: {}, acceptMs: [], stuckUnassigned: 0 };
for (let n = 0; n < ORDERS; n++) {
  const creator = n % DRIVERS, id = crypto.randomUUID(), now = Date.now();
  const alloc = await bo(tok[creator], 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + id });
  const data = { customId: id, customerPhone: '0900000997', pickupAddress: 'RACE', dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
    audioBase64: '', audioDurationMs: 0, status: 'pending', createdBy: phone(creator), creatorId: 'RC' + creator, creatorName: 'RACE', iceOrder: false,
    timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 500, adminOrderCommission: 0, serviceFee: 1000,
    customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
    alertRequestedAt: now, alertExpiresAt: now + 60000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0,
    dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '',
    dispatchHasClaim: false, dispatchClaimRevealAt: 0, ...(alloc.result?.displayId ? { orderDisplayIdV2: alloc.result.displayId, orderIdSchemeVersion: 2 } : {}) };
  const c = await bo(tok[creator], 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'app-order:' + id, orderData: data });
  if (!c.ok) { console.log('create failed', c.status, c.code); continue; }
  summary.orders++;
  let lock = 0;
  for (let k = 0; k < 60 && !lock; k++) { await sleep(200); lock = Number((await pool.query(`SELECT max("acceptNotBefore") t FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId" LIKE 'RC%'`, [id])).rows[0].t || 0); }
  await sleep(Math.max(0, lock + 50 - Date.now()));
  const racers = []; while (racers.length < RACERS) { const d = Math.floor(Math.random() * DRIVERS); if (d !== creator && !racers.includes(d)) racers.push(d); }
  const res = await Promise.all(racers.map((d) => bo(tok[d], 'ACCEPT_ORDER', { orderId: id, driverName: 'RACE', carNo: 'RC-' + d, acceptanceLat: 16.8, acceptanceLng: 96.15, acceptanceFixAt: Date.now() })));
  const winners = res.filter((r) => r.ok).length;
  for (const r of res) { summary.codes[r.ok ? 'OK' : `${r.status} ${r.code}`] = (summary.codes[r.ok ? 'OK' : `${r.status} ${r.code}`] || 0) + 1; summary.acceptMs.push(r.ms); }
  await sleep(1500);
  const claims = Number((await pool.query(`SELECT count(*) FROM app."DispatchClaim" WHERE "orderId"=$1`, [id])).rows[0].count);
  const o = (await pool.query(`SELECT status,"dispatchHasClaim","acceptedById" FROM app."RideOrder" WHERE "$id"=$1`, [id])).rows[0];
  if (winners === 1) summary.oneWinner++; else if (winners === 0) summary.noWinner++; else summary.multi++;
  if (winners === 0 && claims === 0) summary.stuckUnassigned++;
  console.log(`order ${n + 1}: winners=${winners} claimRows=${claims} order=${o?.status}/${o?.dispatchHasClaim}/${o?.acceptedById || '-'} ` +
    `codes=${res.map((r) => r.ok ? 'OK' : r.code || r.status).join(',')} ms=${Math.min(...res.map((r) => r.ms))}..${Math.max(...res.map((r) => r.ms))}`);
  await bo(tok[creator], 'CANCEL_ORDER', { orderId: id });
}
const ms = summary.acceptMs.sort((a, b) => a - b), p = (q) => ms[Math.min(ms.length - 1, Math.floor(ms.length * q))];
console.log(`\nRACE SUMMARY: ${summary.orders} orders x ${RACERS} racers | exactly one winner ${summary.oneWinner}, no winner ${summary.noWinner} (of which nobody holds a claim: ${summary.stuckUnassigned}), more than one ${summary.multi}`);
console.log(`accept latency p50 ${p(0.5)} ms p95 ${p(0.95)} max ${ms.at(-1)} | responses ${JSON.stringify(summary.codes)}`);
await cleanup(); await pool.end();
