import crypto from 'node:crypto';
// Runs the four ORIGINAL Appwrite functions (legacy/, unmodified) on Postgres.
//
//   business-ops, settlement : called by the app; one Postgres transaction per call (REPEATABLE READ),
//                              Appwrite transactions = savepoints, conflicts re-run the call.
//   push-events, order-alerts: triggered by database events exactly like on Appwrite (same event
//                              patterns, see legacy/functions.json). They sleep between steps, so they
//                              autocommit; their Appwrite transactions become real Postgres transactions.
//
// Events: every committed write produces "databases.<db>.collections.<C>.documents.<id>.<create|update|delete>".
// Matching event jobs commit with their documents and are leased/retried by the worker.
import fs from 'node:fs';
import { pool, flushEvents } from '../db.js';
import { Emulator, als } from './emulator.js';
import { setEmulator } from './registry.js';
import { buildLegacyExports } from '../../scripts/legacy-exports.js';
import {initializeFederation,interceptFederation,decorateFederationResponse} from '../federation/runtime.js';
import {selfHostedTrackingBody,decorateSelfHostedTracking} from '../geo/tracking.js';
import {resolveDriverAcceptLockKey} from '../native/active-order-guard.js';

const DB_ID = process.env.CALLMETAXI_DATABASE_ID || 'callmetaxi';
const BASE = (process.env.PUBLIC_API_URL || 'http://callme-core.internal').replace(/\/$/, '') + '/v1';
const META = JSON.parse(fs.readFileSync(new URL('../../legacy/functions.json', import.meta.url), 'utf8'));
export const FUNCTIONS = {
  'callmetaxi-v39-business-ops-v1': { dir: 'business-ops', mode: 'request' },
  'callmetaxi-trip-settlement-v1': { dir: 'settlement', mode: 'request' },
  'callmetaxi-push-events-v2': { dir: 'push-events', mode: 'auto' },
  'callmetaxi-order-alerts-v1': { dir: 'order-alerts', mode: 'auto' },
};
for (const m of META) if (FUNCTIONS[m.id]) FUNCTIONS[m.id].events = m.events || [];

let emulator = null;
let legacyApi = null;
export const legacy = () => legacyApi;
const handlers = new Map();
let nativeModule = null; // native actions (src/native), loaded on first use
const stats = { calls: 0, retries: 0, events: 0 };
export const functionStats = () => ({ ...stats });

function eventMatches(pattern, name) {
  const p = pattern.split('.'), n = name.split('.');
  return p.length === n.length && p.every((x, i) => x === '*' || x === n[i]);
}

/** Queue event-triggered functions for committed writes (the worker runs them). */
export async function queueWrites(client,writes) {
  const rows = [];
  for (const w of writes) {
    const name = `databases.${DB_ID}.collections.${w.collection}.documents.${w.doc.$id}.${w.type}`;
    for (const [fn, def] of Object.entries(FUNCTIONS)) {
      if (def.events?.some((p) => eventMatches(p, name))) rows.push([fn, name, w.doc]);
    }
  }
  if (!rows.length) return;
  stats.events += rows.length;
  await client.query(
    `INSERT INTO jobs (kind, payload) SELECT 'fn_event', jsonb_build_object('fn', f, 'event', e, 'doc', d)
       FROM unnest($1::text[], $2::text[], $3::jsonb[]) AS t(f, e, d)`,
    [rows.map((r) => r[0]), rows.map((r) => r[1]), rows.map((r) => JSON.stringify(r[2]))]);
}

export async function initFunctions({ storageDir = process.env.STORAGE_DIR || '/data/storage' } = {}) {
  if (emulator) return emulator;
  process.env.APPWRITE_FUNCTION_API_ENDPOINT = BASE;
  process.env.APPWRITE_FUNCTION_PROJECT_ID = process.env.APPWRITE_FUNCTION_PROJECT_ID || 'callme-core';
  process.env.APPWRITE_FUNCTION_API_KEY = 'in-process';
  process.env.CALLMETAXI_DATABASE_ID = DB_ID;
  if (!process.env.FIREBASE_SERVICE_ACCOUNT_B64 && process.env.FIREBASE_SERVICE_ACCOUNT_FILE && fs.existsSync(process.env.FIREBASE_SERVICE_ACCOUNT_FILE)) {
    process.env.FIREBASE_SERVICE_ACCOUNT_B64 = fs.readFileSync(process.env.FIREBASE_SERVICE_ACCOUNT_FILE).toString('base64');
  }
  const { publishWrites } = await import('../public/realtime.js');
  emulator = await new Emulator({ pool, databaseId: DB_ID, storageDir, buckets: ['pickup_media_bucket', 'AppGuideUsageImageV1', 'TestOrderAudioV1'], enqueueWrites:queueWrites, onWrite: (w) => {
    // Wake-up is a hint; committed jobs are recovered by the worker safety poll.
    if(w.some(change=>Object.values(FUNCTIONS).some(def=>def.events?.some(pattern=>eventMatches(pattern,
      `databases.${DB_ID}.collections.${change.collection}.documents.${change.doc.$id}.${change.type}`)))))
      pool.query("SELECT pg_notify('jobs', '')").catch(()=>console.error('job wake-up failed; polling will recover'));
    publishWrites(w).catch((e) => console.error('realtime publish failed', e.message));
  } }).load();
  setEmulator(emulator);
  // push-events caches its recipient lists; this cheap version tells it when recipient-relevant
  // UserAccount fields (fcmToken/role/bannedUntil/phone/userId/vehicleClass) changed, avoiding
  // full-table scans and false invalidations on trip balance/connectedOrderId updates.
  const hasRecipientVer = (await pool.query(
    `SELECT 1 FROM pg_trigger WHERE tgname = 'trg_user_recipient_version' AND tgrelid = to_regclass('app."UserAccount"')`
  )).rowCount > 0;
  globalThis.__callmeUsersVersion = hasRecipientVer
    ? async () => String((await pool.query(`SELECT version FROM user_recipient_version WHERE id = 1`)).rows[0]?.version ?? '')
    : async () => (await pool.query(`SELECT count(*) || ':' || coalesce(max("$updatedAt")::text, '') AS v FROM app."UserAccount"`)).rows[0].v;
  globalThis.fetch = emulator.interceptor(BASE, globalThis.fetch);
  buildLegacyExports();
  for (const [id, def] of Object.entries(FUNCTIONS)) {
    const file = def.dir === 'business-ops' ? 'main.exports.js' : ['push-events','order-alerts'].includes(def.dir) ? 'main.runtime.js' : 'main.js';
    const mod = await import(`../../legacy/${def.dir}/${file}`);
    handlers.set(id, mod.default);
    if (def.dir === 'business-ops') legacyApi = { Api: mod.__Api, actorFromSession: mod.__actorFromSession, hooks: mod.testHooks, federationHelpers:mod.__federationHelpers };
  }
  emulator.internalExecution = async (id, execution) => {
    const fn = 'callmetaxi-push-events-v2';
    let body; try { body = typeof execution?.body === 'string' ? JSON.parse(execution.body) : execution?.body; } catch {}
    const action = body?.action;
    const asynchronous = execution?.async === true;
    const allowed = asynchronous ? action === 'AUTO_ACCEPT_TEST_ORDER_V1' : ['CREATE_TEST_ORDER_V1', 'CLEANUP_TEST_ORDER_V1'].includes(action);
    if (id !== fn || !allowed || body?.testDisclosure !== 'TEST') return {status:403,body:{message:'Internal execution denied',code:403}};
    const executionId = 'internal-' + crypto.randomUUID();
    if (asynchronous) {
      // Same transaction as the created presentation: worker can only see committed events.
      await emulator.sql("INSERT INTO jobs(kind,payload) VALUES('fn_event',$1::jsonb)", [JSON.stringify({fn,doc:body,event:'internal.presentation.accept'})]);
      return {status:201,body:{$id:executionId,status:'waiting'}};
    }
    // Reuse the native handler's session + creator allowlist checks in the caller's transaction.
    const result = await handlers.get(fn)(runtime(body, {}, () => {}));
    return {status:201,body:{$id:executionId,status:'completed',responseStatusCode:result.status,responseBody:JSON.stringify(result.body)}};
  };
  await initializeFederation({em:emulator,pool,runNative,legacy,als});
  return emulator;
}

const runtime = (body, headers, log) => ({
  // Appwrite injects a per-execution API key header; the functions build their client from it.
  req: { bodyJson: body, body: typeof body === 'string' ? body : JSON.stringify(body ?? {}), bodyText: JSON.stringify(body ?? {}), headers: { ...headers, 'x-appwrite-key': 'in-process' }, method: 'POST', path: '/' },
  res: { json: (b, status = 200) => ({ status, body: b }), send: (b, status = 200) => ({ status, body: b }), empty: () => ({ status: 204, body: '' }) },
  log, error: log,
});

const backoff = (attempt) => new Promise((r) => setTimeout(r, Math.random() * 15 * attempt)); // spreads conflicting retries

async function runRequest(handler, body, headers, log, maxAttempts = 10, lockFamily = null, acceptSessionToken = '') {
  for (let attempt = 1; ; attempt++) {
    const client = await pool.connect();
    let released = false, locked = false, driverLocked = false, driverLockKey = '';
    const unlockAndRelease = async () => {
      if (driverLocked && driverLockKey) {
        const k = driverLockKey;
        driverLocked = false;
        try { await client.query(`SELECT pg_advisory_unlock(hashtextextended($1, 0))`, [k]); }
        catch { client.callmeStale = true; }
      }
      if (locked) {
        locked = false;
        try { await client.query(`SELECT pg_advisory_unlock(hashtext($1))`, ['order_num:' + lockFamily]); }
        catch { client.callmeStale = true; }
      }
      if (!released) { released = true; client.release(client.callmeStale || undefined); }
    };
    const ctx = { mode: 'request', client, txs: new Map(), writes: [], failed: null, retry: false, driverAcceptLocked: '' };
    client.callmeEvents = [];
    try {
      if (acceptSessionToken) {
        driverLockKey = await resolveDriverAcceptLockKey((t, p) => client.query(t, p), acceptSessionToken);
        if (driverLockKey) {
          // Serialize same-driver ACCEPT_ORDER calls BEFORE BEGIN REPEATABLE READ so concurrent accepts see the winner immediately.
          await client.query(`SELECT pg_advisory_lock(hashtextextended($1, 0))`, [driverLockKey]);
          driverLocked = true;
          ctx.driverAcceptLocked = driverLockKey;
        }
      }
      if (lockFamily) {
        // Cross-worker serialization BEFORE BEGIN REPEATABLE READ: eliminates multi-worker 40001 rollback storms on OrderIdV2Counter.
        await client.query(`SELECT pg_advisory_lock(hashtext($1))`, ['order_num:' + lockFamily]);
        locked = true;
      }
      await client.query('BEGIN ISOLATION LEVEL REPEATABLE READ');
      const response = await als.run(ctx, () => handler(runtime(body, headers, log)));
      if (ctx.retry && attempt < maxAttempts) { stats.retries++; await client.query('ROLLBACK'); await unlockAndRelease(); await backoff(attempt); continue; }
      if (ctx.failed) { await client.query('ROLLBACK'); return response; }
      // Appwrite expired transactions that were never committed: undo those, keep the rest.
      for (const [id, state] of [...ctx.txs.entries()].reverse()) if (state === 'open') await als.run(ctx,()=>emulator.txFinish(id,false));
      await queueWrites(client,ctx.writes);
      await client.query('COMMIT');
      await flushEvents(client);
      if (ctx.writes.length) emulator.onWrite(ctx.writes);
      return response;
    } catch (e) {
      await client.query('ROLLBACK').catch(() => {});
      if ((ctx.retry || ['40001', '40P01'].includes(e.code)) && attempt < maxAttempts) { stats.retries++; await unlockAndRelease(); await backoff(attempt); continue; }
      log(e?.stack || String(e));
      return { status: 500, body: { ok: false, code: 'INTERNAL_ERROR', message: 'Operation failed' } };
    } finally { await unlockAndRelease(); }
  }
}

async function runAuto(handler, body, headers, log) {
  const ctx = { mode: 'auto', client: null, txs: new Map(), writes: [], txWrites: [], failed: null, retry: false };
  try { return await als.run(ctx, () => handler(runtime(body, headers, log))); }
  finally {
    if (ctx.client) { await ctx.client.query('ROLLBACK').catch(() => {}); ctx.client.release(); } // transaction left open = expired
  }
}

/**
 * CALLME_ORDER_SERVER_CLOCK_V1: the app stamps a new order with the poster's phone clock (timestamp, alert window,
 * dispatch start). A phone whose clock is a minute or two behind made other phones treat the order as older than
 * their app start (no popup, no sound for the first order after opening the app), shortened its alert window and
 * moved the 5 s second wave. Every time of the new order is moved onto the server clock by the same offset, so
 * the durations the app chose stay exactly as they were. A scheduled time is a time the user picked: unchanged.
 */
export function serverClockOrder(body, now = Date.now()) {
  const data = body.orderData;
  if (!data || typeof data !== 'object') return body;
  const sent = Number(data.timestamp);
  if (!Number.isFinite(sent) || sent <= 0) return body;
  const shift = now - sent;
  if (Math.abs(shift) < 1500) return body; // clock is fine (or just network time)
  const moved = { ...data };
  for (const k of ['timestamp', 'alertRequestedAt', 'alertExpiresAt', 'dispatchStartedAt']) {
    const v = Number(moved[k]);
    if (Number.isFinite(v) && v > 0) moved[k] = Math.round(v + shift);
  }
  return { ...body, orderData: moved };
}

// CALLME_RIDE_GPS_LOG_V1: one line per driver and minute about the live position sent for a Customer ride
// (accepted or why refused), so "the Customer sees no car" can be traced in the api log.
const rideGpsSeen = new Map();
function rideGpsLog(body, result) {
  const b = result?.body && typeof result.body === 'object' ? result.body : {};
  const order = String(body.orderId ?? body.payload?.orderId ?? '').slice(0, 40);
  const verdict = b.ok === false ? `REFUSED ${b.code || ''} ${String(b.message || '').slice(0, 80)}` : `ok ${JSON.stringify(b.result ?? {}).slice(0, 120)}`;
  const key = `${order}|${verdict.split(' ')[0]}`, now = Date.now();
  if (now - (rideGpsSeen.get(key) || 0) < 60_000) return;
  rideGpsSeen.set(key, now);
  if (rideGpsSeen.size > 500) rideGpsSeen.clear();
  const age = body.fixAgeMs ?? body.payload?.fixAgeMs;
  console.log(`ride-gps order=${order} fixAge=${age ?? 'not sent (old app)'} -> ${result?.status} ${verdict}`);
}


// ORDER_NUMBER_TURNS_V1: requests that take the next number from a daily order-number counter row run at most
// ORDER_NUMBER_PARALLEL (2) at once per API process (per counter family). All at once they only conflicted and
// retried the whole request; 50 at once exhausted the 10 retries (BACKEND_ERROR) and burned database CPU.
// Waiting happens here, before a database connection is taken.
const turns = new Map();
function numberFamily(functionId, body) {
  if (functionId === 'callmetaxi-trip-settlement-v1') return 'settle';
  if (functionId !== 'callmetaxi-v39-business-ops-v1' || !body || typeof body !== 'object') return null;
  const action = String(body.action || '').trim().toUpperCase();
  if (action === 'CREATE_MANUAL_TRIP') return 'manual';
  if (action === 'ALLOCATE_ORDER_ID') return 'app';
  if (action === 'CREATE_ORDER') return body.quoteToken || body.orderData?.customerPortalOrder === true ? 'customer' : 'app';
  return null;
}
const TURN_WIDTH = Math.max(1, Number(process.env.ORDER_NUMBER_PARALLEL || 1)); // 1 per family per worker keeps DB pool free and halves counter 40001 conflicts
function inTurn(key, fn) {
  if (!key) return fn();
  let q = turns.get(key); if (!q) turns.set(key, q = { running: 0, waiting: [] });
  const go = async () => { q.running++; try { return await fn(); } finally { q.running--; const next = q.waiting.shift(); if (next) next(); else if (!q.running) turns.delete(key); } };
  if (q.running < TURN_WIDTH) return go();
  return new Promise((resolve) => q.waiting.push(resolve)).then(go);
}
/** Execute a function the way Appwrite did. Returns { status, body }. */
export async function runFunction(functionId, { body = {}, headers = {}, log = () => {} } = {}) {
  if (!emulator) await initFunctions();
  const def = FUNCTIONS[functionId], handler = handlers.get(functionId);
  if (!def || !handler) return { status: 404, body: { message: 'Function with the requested ID could not be found.', code: 404, type: 'function_not_found' } };
  stats.calls++;
  const trackingBody=selfHostedTrackingBody(functionId,body)?{...body}:null;
  if(trackingBody)body={...body,includeRoute:false}; // no legacy hosted-provider fallback
  if (functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object' && body.action === 'ACCEPT_ORDER') {
    // Phones with a wrong clock: the app also sends how old its GPS fix is (measured on the phone's monotonic
    // clock, which no clock setting changes). The fix time is then taken on the server's clock, so the original
    // 2-minute freshness rule judges the real age of the fix instead of the phone's clock error.
    const age = Number(body.acceptanceFixAgeMs);
    if (Number.isFinite(age) && age >= 0 && age <= 600_000) body = { ...body, acceptanceFixAt: Date.now() - Math.round(age) };
  }
  if (functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object' && String(body.action || '').trim().toUpperCase() === 'CUSTOMER_RIDE_GPS') {
    // CALLME_SERVER_CLOCK_V1: the driver's live position for the Customer map. The fix time is taken on the server
    // clock from how old the fix is on the phone's monotonic clock (like ACCEPT_ORDER): a phone clock off by more
    // than 30 s had every position refused ("RIDE_GPS_INVALID") and the Customer never saw the car.
    const age = Number(body.payload?.fixAgeMs ?? body.fixAgeMs);
    if (Number.isFinite(age) && age >= 0 && age <= 600_000) {
      const fixAt = Date.now() - Math.round(age);
      body = body.payload && typeof body.payload === 'object' ? { ...body, payload: { ...body.payload, fixAt } } : { ...body, fixAt };
    }
  }
  if (functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object' && String(body.action || '').trim().toUpperCase() === 'CREATE_ORDER') {
    body = serverClockOrder(body);
  }
  if (functionId === 'callmetaxi-trip-settlement-v1' && body && typeof body === 'object') {
    // The original settlement trusts driverId + deviceId. The new app also sends its session token: then the
    // trip's driver must be the session's user. SETTLEMENT_REQUIRE_SESSION=true (after every phone has the new
    // app) refuses settlements without a session.
    const token = typeof body.sessionToken === 'string' ? body.sessionToken : '';
    if (token || process.env.SETTLEMENT_REQUIRE_SESSION === 'true') {
      const { actorFor } = await import('../public/session.js');
      const actor = await actorFor(token);
      const trip = body.trip || {};
      if (actor.kind === 'anon') return { status: 401, body: { ok: false, message: 'Session expired. Please log in again.' } };
      if (String(trip.driverId ?? '').trim() !== actor.userId || String(trip.driverPhone ?? '').trim() !== actor.phone) {
        return { status: 403, body: { ok: false, message: 'Trip driver does not match the signed-in account' } };
      }
    }
  }
  if (functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object') {
    const transfer=await interceptFederation({functionId,body,runNative,legacy,als,invoke:ctx=>handler(runtime(body,headers,log))});
    if(transfer)return transfer;
    const action = String(body.action || '').trim().toUpperCase();
    if (!nativeModule) nativeModule = await import('../native/index.js');
    if (action === 'PUBLIC_CUSTOMER_REGISTER' && typeof body.phone === 'string') {
      // Owner phone rule first, so a banned phone gets the ban message rather than "already registered".
      const { assertPhoneAvailable } = await import('../native/phone-bans.js');
      try { await runNative((ctx) => assertPhoneAvailable((t, p) => ctx.client.query(t, p), body.phone), { isolation: 'READ COMMITTED' }); }
      catch (e) { if (e?.publicCode) return { status: e.status, body: { ok: false, code: e.publicCode, message: e.message } }; throw e; }
    }
    if (nativeModule.NATIVE_ACTIONS.has(action)) return nativeModule.handleNative(action, body, log);
  }
  const fam = numberFamily(functionId, body);
  const acceptSessionToken = functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object' &&
    String(body.action || '').trim().toUpperCase() === 'ACCEPT_ORDER' && typeof body.sessionToken === 'string'
    ? body.sessionToken : '';
  const result = await (def.mode === 'request' ? inTurn(fam, () => runRequest(handler, body, headers, log, fam ? 20 : 10, fam, acceptSessionToken)) : runAuto(handler, body, headers, log));
  if (functionId === 'callmetaxi-v39-business-ops-v1' && body && typeof body === 'object' &&
      String(body.action || '').trim().toUpperCase() === 'CUSTOMER_RIDE_GPS') rideGpsLog(body, result);
  const decorated=await decorateFederationResponse(functionId,body,result);
  return trackingBody?decorateSelfHostedTracking(functionId,trackingBody,decorated,{runNative,legacy}):decorated;
}

/**
 * Run new (native) code inside the same request transaction model as the original functions,
 * with an original-code Api instance so session rules stay identical.
 */
export async function runNative(fn, { maxAttempts = 10, isolation = 'REPEATABLE READ' } = {}) {
  if (!emulator) await initFunctions();
  for (let attempt = 1; ; attempt++) {
    const client = await pool.connect();
    let released = false;
    const ctx = { mode: 'request', client, txs: new Map(), writes: [], failed: null, retry: false };
    client.callmeEvents = [];
    try {
      await client.query(`BEGIN ISOLATION LEVEL ${isolation === 'READ COMMITTED' ? 'READ COMMITTED' : 'REPEATABLE READ'}`);
      const api = new legacyApi.Api({ endpoint: BASE, project: process.env.APPWRITE_FUNCTION_PROJECT_ID, key: 'in-process' });
      const after = [];
      const result = await als.run(ctx, () => fn({ api, client, em: emulator, after: (f) => after.push(f) }));
      if (ctx.failed) throw ctx.failed;
      await queueWrites(client,ctx.writes);
      await client.query('COMMIT');
      await flushEvents(client);
      if (ctx.writes.length) emulator.onWrite(ctx.writes);
      for (const f of after) Promise.resolve().then(f).catch((e) => console.error('after-commit', e.message));
      return result;
    } catch (e) {
      await client.query('ROLLBACK').catch(() => {});
      if ((ctx.retry || ['40001', '40P01'].includes(e.code)) && attempt < maxAttempts) { stats.retries++; client.release(client.callmeStale || undefined); released = true; await backoff(attempt); continue; }
      throw e;
    } finally { if (!released) client.release(client.callmeStale || undefined); }
  }
}

/** Worker: run one queued database event. */
export async function runEventJob(payload, log = console.error) {
  return runFunction(payload.fn, { body: payload.doc, headers: { 'x-appwrite-trigger': 'event', 'x-appwrite-event': payload.event }, log });
}
