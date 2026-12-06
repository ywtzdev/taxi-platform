// Database console: an Appwrite-console-like UI for the callme-core database, served by the API at /console.
//
//   * Login with one console password (argon2 hash in CONSOLE_PASSWORD_FILE, default /run/callme/console-password;
//     set it with scripts/console-password.js). No file = console switched off (404).
//   * Document changes go through the same emulator the app and the functions use, so they are validated
//     against the collection schema and fire realtime + database events exactly like an app write
//     (Appwrite's console behaves the same way).
//   * Every change is recorded in console_audit (who/when/before/after).
//   * SQL tab: one read-only statement per run, as a role that can only SELECT, on its own connection.
import fs from 'node:fs/promises';
import crypto from 'node:crypto';
import path from 'node:path';
import pg from 'pg';
import { verify } from '@node-rs/argon2';
import {consolePublicPath,consoleCookieName,readOnlyConsole,readOnlyRouteAllowed,redactConsoleValue} from './read-only.js';
import { config } from '../config.js';
import { pool } from '../db.js';
import { getEmulator } from '../compat/registry.js';
import { EmulatorError } from '../compat/emulator.js';

const PASSWORD_FILE = process.env.CONSOLE_PASSWORD_FILE || '/run/callme/console-password';
const COOKIE = consoleCookieName();
const PUBLIC_PATH=consolePublicPath();
const SESSION_MS = 12 * 3600_000;
const RO_ROLE = process.env.CONSOLE_SQL_ROLE || 'callme_console_ro';
if(!/^[a-z][a-z0-9_]{0,62}$/.test(RO_ROLE))throw Error('Invalid console SQL role');
const UI_DIR = new URL('./ui/', import.meta.url).pathname;
// Sessions (SHA-256 of the cookie token) and failed-login counts live in the database (console_session,
// console_audit), so every API process (API_WORKERS) and a restart see the same sign-ins and limits.
const tokenHash = (t) => crypto.createHash('sha256').update(t).digest('hex');
const qi = (s) => '"' + String(s).replace(/"/g, '""') + '"';
const ACCOUNT_COLLECTIONS = new Set(['UserAccount', 'Customer']);

async function passwordHash() {
  try { return (await fs.readFile(PASSWORD_FILE, 'utf8')).trim(); } catch { return ''; }
}
function cookieOf(req) {
  for (const part of String(req.headers.cookie || '').split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === COOKIE) return v.join('=');
  }
  return '';
}
async function sessionOf(req) {
  const t = cookieOf(req);
  if (!t || t.length > 128) return null;
  const r = await pool.query('SELECT ip FROM console_session WHERE token_hash=$1 AND expires_at>now()', [tokenHash(t)]);
  return r.rows[0] || null;
}
const setCookie = (token, maxAge) => `${COOKIE}=${token}; Path=${PUBLIC_PATH}; Max-Age=${maxAge}; HttpOnly; Secure; SameSite=Strict`;

async function audit(req, action, collection = '', docId = '', before = null, after = null) {
  await pool.query('INSERT INTO console_audit (ip, action, collection, doc_id, before, after) VALUES ($1,$2,$3,$4,$5,$6)',
    [req.ip || '', action, collection, docId, before, after]).catch((e) => req.log.error(e, 'console audit failed'));
}

function send(reply, e, req) {
  if (e instanceof EmulatorError) return reply.code(e.status).send({ message: e.message, type: e.type });
  if (e?.statusCode) return reply.code(e.statusCode).send({ message: e.message });
  if (e?.code === '23505') return reply.code(409).send({ message: 'A document with this ID (or unique value) already exists.' });
  if (e?.code && /^[0-9A-Z]{5}$/.test(e.code)) return reply.code(400).send({ message: e.message, code: e.code });
  req.log.error(e);
  return reply.code(500).send({ message: 'Server error: ' + (e?.message || e) });
}
const bad = (message, statusCode = 400) => Object.assign(new Error(message), { statusCode });

// Filters from the UI: [{attribute, method, value}] -> emulator queries (values typed by the schema).
function toQueries(em, c, filters, search) {
  const { attrs } = em.col(c);
  const typed = (k, raw) => {
    const a = attrs.get(k), t = a?.type;
    if (k.startsWith('$')) return String(raw);
    if (t === 'integer' || t === 'bigint') { const n = Number(raw); if (!Number.isInteger(n)) throw bad(`${k} needs a whole number`); return n; }
    if (t === 'double' || t === 'float') { const n = Number(raw); if (!Number.isFinite(n)) throw bad(`${k} needs a number`); return n; }
    if (t === 'boolean') return raw === true || String(raw).toLowerCase() === 'true';
    return String(raw);
  };
  const out = [];
  for (const f of filters || []) {
    if (!f?.attribute || !f?.method) continue;
    const m = f.method, k = f.attribute;
    if (m === 'isNull' || m === 'isNotNull') out.push({ method: m, attribute: k, values: [] });
    else if (m === 'between') out.push({ method: m, attribute: k, values: [typed(k, f.value), typed(k, f.value2)] });
    else if (['equal', 'notEqual', 'lessThan', 'lessThanEqual', 'greaterThan', 'greaterThanEqual', 'startsWith', 'endsWith', 'contains'].includes(m)) {
      const values = m === 'equal' ? String(f.value).split(',').map((x) => typed(k, x.trim())) : [typed(k, f.value)];
      out.push({ method: m, attribute: k, values });
    } else throw bad('Unknown filter ' + m);
  }
  const q = String(search || '').trim();
  if (q) {
    const ors = [{ method: 'search', attribute: '$id', values: [q] }];
    for (const [k, a] of attrs) if (a.type === 'string' && !a.array && (a.size || 0) <= 100_000) ors.push({ method: 'search', attribute: k, values: [q] });
    out.push({ method: 'or', values: ors });
  }
  return out;
}

async function sqlReadOnly(text) {
  const c = new pg.Client({ connectionString: config.databaseUrl, statement_timeout: 10_000 });
  await c.connect();
  try {
    // Roles/grants are provisioned by migration tooling, never by this web process.
    await c.query('BEGIN READ ONLY');
    await c.query(`SET LOCAL ROLE ${RO_ROLE}`);
    await c.query("SET LOCAL statement_timeout = '8s'");
    const t0 = performance.now();
    // Extended protocol = exactly one statement (no "COMMIT; ..." tricks).
    const r = await c.query({ text, values: [], queryMode: 'extended', rowMode: 'array' });
    const ms = Math.round(performance.now() - t0);
    const rows = (r.rows || []).slice(0, 1000);
    return { columns: (r.fields || []).map((f) => f.name), rows, rowCount: r.rowCount ?? rows.length, truncated: (r.rows || []).length > 1000, ms, command: r.command };
  } finally { await c.query('ROLLBACK').catch(() => {}); await c.end().catch(() => {}); }
}

export async function registerConsole(app) {
  const em = () => getEmulator();

  // ------------------------------------------------------------------ page + assets
  const security = (reply) => reply
    .header('content-security-policy', "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
    .header('x-frame-options', 'DENY').header('referrer-policy', 'no-referrer').header('x-content-type-options', 'nosniff')
    .header('cache-control', 'no-store');
  const asset = (file, type) => async (req, reply) => {
    if (!(await passwordHash())) return reply.code(404).send('Not found');
    security(reply).type(type);
    const chosen=readOnlyConsole()?({'index.html':'readonly.html','app.js':'readonly.js','app.css':'readonly.css'}[file]||file):file;
    let bytes=await fs.readFile(path.join(UI_DIR,chosen));
    if(file==='index.html')bytes=Buffer.from(bytes.toString().replaceAll('/console/',PUBLIC_PATH+'/').replace('Call Me Console',process.env.FEDERATION_TENANT==='mingalarpar'?'Mingalarpar Console':'Call Me Console'));
    return reply.send(bytes);
  };
  app.get('/console', asset('index.html', 'text/html; charset=utf-8'));
  app.get('/console/', asset('index.html', 'text/html; charset=utf-8'));
  app.get('/console/app.js', asset('app.js', 'text/javascript; charset=utf-8'));
  app.get('/console/app.css', asset('app.css', 'text/css; charset=utf-8'));

  // ------------------------------------------------------------------ auth
  app.post('/console/api/login', async (req, reply) => {
    security(reply);
    const hash = await passwordHash();
    if (!hash) return reply.code(404).send({ message: 'Console is not configured' });
    const now = Date.now(), ip = req.ip || '';
    // Same limits as before: 5 wrong passwords per IP since its last sign-in, 30 overall, within 15 minutes.
    const { rows: [f] } = await pool.query(`SELECT
        count(*) FILTER (WHERE ip=$1 AND at > coalesce((SELECT max(at) FROM console_audit WHERE action='login' AND ip=$1), '-infinity')) AS mine,
        count(*) AS total
      FROM console_audit WHERE action='login.failed' AND at > now() - interval '15 minutes'`, [ip]);
    if (Number(f.mine) >= 5 || Number(f.total) >= 30) return reply.code(429).send({ message: 'Too many wrong passwords. Wait 15 minutes.' });
    const password = String(req.body?.password || '');
    let ok = false;
    try { ok = password.length > 0 && password.length < 200 && await verify(hash, password); } catch { ok = false; }
    if (!ok) {
      await audit(req, 'login.failed');
      await new Promise((r) => setTimeout(r, 400));
      return reply.code(401).send({ message: 'Wrong password' });
    }
    const token = crypto.randomBytes(32).toString('base64url');
    await pool.query('DELETE FROM console_session WHERE expires_at < now()');
    await pool.query('INSERT INTO console_session(token_hash, ip, expires_at) VALUES ($1, $2, $3)', [tokenHash(token), ip, new Date(now + SESSION_MS)]);
    await audit(req, 'login');
    return reply.header('set-cookie', setCookie(token, SESSION_MS / 1000)).send({ ok: true });
  });

  // Everything else under /console/api needs a session; changes also need the X-Console header (blocks
  // cross-site form posts together with SameSite=Strict).
  app.addHook('onRequest', async (req, reply) => {
    if (!req.url.startsWith('/console/api/') || req.url.startsWith('/console/api/login') || req.url === '/console/api/me') return;
    security(reply);
    if (!(await passwordHash())) return reply.code(404).send({ message: 'Not found' });
    if (!(await sessionOf(req))) return reply.code(401).send({ message: 'Please sign in' });
    if (req.method !== 'GET' && req.headers['x-console'] !== '1') return reply.code(403).send({ message: 'Missing X-Console header' });
    if(readOnlyConsole()&&!readOnlyRouteAllowed(req.method,req.url))return reply.code(403).send({message:'This database dashboard is read-only'});
  });

  app.post('/console/api/logout', async (req, reply) => {
    const t = cookieOf(req);
    if (t) await pool.query('DELETE FROM console_session WHERE token_hash=$1', [tokenHash(t)]);
    return reply.header('set-cookie', setCookie('', 0)).send({ ok: true });
  });
  app.get('/console/api/me', async (req, reply) => {
    security(reply);
    if (!(await passwordHash())) return reply.code(404).send({ message: 'Not found' });
    return { authed: !!(await sessionOf(req)) };
  });

  app.addHook('onSend',async(req,reply,payload)=>{
    if(readOnlyConsole()&&req.url.startsWith('/console/api/')&&String(reply.getHeader('content-type')||'').includes('application/json')&&typeof payload==='string')
      return JSON.stringify(redactConsoleValue(JSON.parse(payload)));
    return payload;
  });

  // ------------------------------------------------------------------ overview
  app.get('/console/api/overview', async (req, reply) => {
    try {
      const e = em();
      const stats = new Map((await pool.query(`SELECT relname, n_live_tup::bigint n, pg_total_relation_size(relid)::bigint bytes
        FROM pg_stat_user_tables WHERE schemaname = 'app'`)).rows.map((r) => [r.relname, r]));
      const collections = [...e.schema.keys()].sort().map((id) => ({
        id, attributes: e.col(id).order.length, rows: Number(stats.get(id)?.n || 0), bytes: Number(stats.get(id)?.bytes || 0) }));
      const files = (await pool.query(`SELECT bucket, count(*)::int files, COALESCE(sum(size),0)::bigint bytes FROM app."_files" GROUP BY bucket ORDER BY bucket`)).rows;
      const db = (await pool.query(`SELECT current_database() AS name, pg_database_size(current_database())::bigint bytes, now() - pg_postmaster_start_time() AS up`)).rows[0];
      const byBucket = new Map(files.map((f) => [f.bucket, f]));
      const buckets = [...new Set([...e.buckets, ...byBucket.keys()])].sort().map((id) => ({ id, files: byBucket.get(id)?.files || 0, bytes: Number(byBucket.get(id)?.bytes || 0) }));
      return {collections,buckets,databaseName:db.name,readOnly:readOnlyConsole(),databaseBytes:Number(db.bytes),databaseUp:db.up};
    } catch (e) { return send(reply, e, req); }
  });

  // ------------------------------------------------------------------ collections + documents
  app.get('/console/api/collections/:c', async (req, reply) => {
    try {
      const e = em(), s = e.col(req.params.c);
      const raw = (await pool.query(`SELECT schema FROM app."_schema" WHERE collection = $1`, [req.params.c])).rows[0]?.schema || {};
      return { id: req.params.c, attributes: s.order.map((k) => s.attrs.get(k)), indexes: raw.indexes || [] };
    } catch (e) { return send(reply, e, req); }
  });

  const listQueries = (req) => {
    const e = em(), c = req.params.c;
    let filters = [];
    try { filters = req.query.filters ? JSON.parse(req.query.filters) : []; } catch { throw bad('Invalid filters'); }
    const queries = toQueries(e, c, filters, req.query.search);
    const sort = String(req.query.sort || '$createdAt');
    queries.push({ method: req.query.dir === 'asc' ? 'orderAsc' : 'orderDesc', attribute: sort });
    return queries;
  };

  app.get('/console/api/collections/:c/documents', async (req, reply) => {
    try {
      const e = em(), c = req.params.c;
      const limit = Math.min(Math.max(Number(req.query.limit) || 25, 1), 200), offset = Math.max(Number(req.query.offset) || 0, 0);
      const queries = [...listQueries(req), { method: 'limit', values: [limit] }, { method: 'offset', values: [offset] }];
      const { docs, where, params } = await e.list(c, queries);
      const total = await e.count(c, where, params);
      return { total, totalCapped: total >= 5000, documents: docs };
    } catch (e) { return send(reply, e, req); }
  });

  app.get('/console/api/collections/:c/export', async (req, reply) => {
    try {
      const e = em(), c = req.params.c, base = listQueries(req), out = [];
      let cursor = null;
      while (out.length < 100_000) {
        const q = [...base, { method: 'limit', values: [2000] }];
        if (cursor) q.push({ method: 'cursorAfter', values: [cursor] });
        const { docs } = await e.list(c, q);
        out.push(...docs);
        if (docs.length < 2000) break;
        cursor = docs.at(-1).$id;
      }
      await audit(req, 'export', c, '', null, { rows: out.length });
      const name = `${c}-${new Date().toISOString().slice(0, 19).replace(/:/g, '')}`;
      if (req.query.format === 'json') {
        return reply.header('content-disposition', `attachment; filename="${name}.json"`).type('application/json').send(JSON.stringify(out, null, 1));
      }
      const cols = ['$id', ...e.col(c).order, '$createdAt', '$updatedAt'];
      const cell = (v) => { const s = v == null ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v); return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s; };
      const csv = '﻿' + [cols.join(','), ...out.map((d) => cols.map((k) => cell(d[k])).join(','))].join('\r\n');
      return reply.header('content-disposition', `attachment; filename="${name}.csv"`).type('text/csv; charset=utf-8').send(csv);
    } catch (e) { return send(reply, e, req); }
  });

  app.get('/console/api/collections/:c/documents/:id', async (req, reply) => {
    try {
      const doc = await em().get(req.params.c, req.params.id);
      const history = (await pool.query(`SELECT id, at, ip, action FROM console_audit WHERE collection = $1 AND doc_id = $2 ORDER BY at DESC LIMIT 20`,
        [req.params.c, req.params.id])).rows;
      return { document: doc, history };
    } catch (e) { return send(reply, e, req); }
  });

  app.post('/console/api/collections/:c/documents', async (req, reply) => {
    try {
      const c = req.params.c, data = req.body?.data;
      if (!data || typeof data !== 'object' || Array.isArray(data)) throw bad('data must be an object');
      const doc = await em().create(c, String(req.body?.documentId || '').trim() || 'unique()', data);
      await audit(req, 'create', c, doc.$id, null, doc);
      return reply.code(201).send(doc);
    } catch (e) { return send(reply, e, req); }
  });

  app.patch('/console/api/collections/:c/documents/:id', async (req, reply) => {
    try {
      const c = req.params.c, id = req.params.id, data = req.body?.data;
      if (!data || typeof data !== 'object' || Array.isArray(data)) throw bad('data must be an object');
      const e = em(), before = await e.get(c, id);
      // Conflict check per field: refuse only when a field being saved was changed by someone else after the
      // editor opened it (the app updates other fields such as fcmToken/currentDeviceId at any time).
      const expect = req.body?.expect && typeof req.body.expect === 'object' ? req.body.expect : {};
      const clash = Object.keys(data).filter((k) => k in expect && JSON.stringify(before[k] ?? null) !== JSON.stringify(expect[k] ?? null));
      if (clash.length) throw bad(`Changed by someone else after you opened it: ${clash.join(', ')}. Reload and try again.`, 409);
      const changed = Object.fromEntries(Object.entries(data).filter(([k, v]) => JSON.stringify(before[k]) !== JSON.stringify(v)));
      if (!Object.keys(changed).length) return before;
      const doc = await e.update(c, id, changed);
      await audit(req, 'update', c, id, Object.fromEntries(Object.keys(changed).map((k) => [k, before[k]])), changed);
      return doc;
    } catch (e) { return send(reply, e, req); }
  });

  app.delete('/console/api/collections/:c/documents/:id', async (req, reply) => {
    try {
      const c = req.params.c, id = req.params.id, e = em(), before = await e.get(c, id);
      await e.delete(c, id);
      await audit(req, 'delete', c, id, before, null);
      return { ok: true };
    } catch (e) { return send(reply, e, req); }
  });

  app.post('/console/api/collections/:c/bulk-delete', async (req, reply) => {
    try {
      const c = req.params.c, ids = [...new Set((req.body?.ids || []).map(String))].slice(0, 500), e = em();
      let deleted = 0;
      for (const id of ids) {
        try { const before = await e.get(c, id); await e.delete(c, id); await audit(req, 'delete', c, id, before, null); deleted++; }
        catch (x) { if (!(x instanceof EmulatorError && x.status === 404)) throw x; }
      }
      return { deleted };
    } catch (e) { return send(reply, e, req); }
  });

  // New passcode for an app account: stored the way the app proves it (sha256 of the trimmed passcode).
  app.post('/console/api/collections/:c/documents/:id/passcode', async (req, reply) => {
    try {
      const c = req.params.c, id = req.params.id, e = em();
      if (!ACCOUNT_COLLECTIONS.has(c)) throw bad('Only UserAccount and Customer have a passcode');
      const passcode = String(req.body?.passcode || '').trim();
      if (!/^\d{4,12}$/.test(passcode)) throw bad('Passcode must be 4-12 digits');
      const proof = crypto.createHash('sha256').update(passcode, 'utf8').digest('hex');
      const doc = await e.get(c, id);
      const extra = c === 'Customer' && e.col(c).attrs.has('updatedAt') ? { updatedAt: Date.now() } : {};
      await e.update(c, id, { passcode: proof, ...extra });
      if (c === 'Customer') { // same as the app's admin reset: the V1 shadow account follows
        const shadowId = String(doc.legacyUserAccountId || '').trim() || id;
        await e.get('UserAccount', shadowId).then(() => e.update('UserAccount', shadowId, { passcode: proof }), () => null);
      }
      await audit(req, 'passcode', c, id, null, { phone: doc.phone || '' });
      return { ok: true };
    } catch (e) { return send(reply, e, req); }
  });

  // ------------------------------------------------------------------ storage
  app.get('/console/api/storage/:b', async (req, reply) => {
    try {
      const limit = Math.min(Math.max(Number(req.query.limit) || 50, 1), 200), offset = Math.max(Number(req.query.offset) || 0, 0);
      const q = String(req.query.search || '').trim(), params = [req.params.b];
      let where = 'bucket = $1';
      if (q) { params.push('%' + q.replace(/[\\%_]/g, '\\$&') + '%'); where += ` AND (id ILIKE $2 OR name ILIKE $2 OR mime ILIKE $2)`; }
      const rows = (await pool.query(`SELECT * FROM app."_files" WHERE ${where} ORDER BY created_at DESC NULLS LAST, id LIMIT ${limit} OFFSET ${offset}`, params)
        .catch(() => pool.query(`SELECT * FROM app."_files" WHERE ${where} ORDER BY id LIMIT ${limit} OFFSET ${offset}`, params))).rows;
      const total = (await pool.query(`SELECT count(*)::int n FROM app."_files" WHERE ${where}`, params)).rows[0].n;
      return { total, files: rows.map((f) => ({ id: f.id, name: f.name, mime: f.mime, size: Number(f.size), createdAt: f.created_at || null })) };
    } catch (e) { return send(reply, e, req); }
  });
  app.delete('/console/api/storage/:b/:id', async (req, reply) => {
    try {
      const f = await em().fileGet(req.params.b, req.params.id);
      await em().fileDelete(req.params.b, req.params.id);
      await audit(req, 'file.delete', req.params.b, req.params.id, { name: f.name, mime: f.mime, size: Number(f.size) }, null);
      return { ok: true };
    } catch (e) { return send(reply, e, req); }
  });

  // ------------------------------------------------------------------ activity + SQL
  app.get('/console/api/audit', async (req) => {
    const params = [], where = [];
    if (req.query.collection) { params.push(String(req.query.collection)); where.push(`collection = $${params.length}`); }
    if (req.query.docId) { params.push(String(req.query.docId)); where.push(`doc_id = $${params.length}`); }
    if (req.query.before) { params.push(Number(req.query.before)); where.push(`id < $${params.length}`); }
    const rows = (await pool.query(`SELECT * FROM console_audit ${where.length ? 'WHERE ' + where.join(' AND ') : ''} ORDER BY id DESC LIMIT 100`, params)).rows;
    return { entries: rows };
  });

  app.post('/console/api/sql', async (req, reply) => {
    try {
      const text = String(req.body?.query || '').trim().replace(/;\s*$/, '');
      if (!text) throw bad('Empty query');
      if (text.length > 20_000) throw bad('Query too long');
      const r = await sqlReadOnly(text);
      await audit(req, 'sql', '', '', null, { query: text.slice(0, 2000), rows: r.rowCount, ms: r.ms });
      return r;
    } catch (e) { return send(reply, e, req); }
  });
}

export const _test = { toQueries };
