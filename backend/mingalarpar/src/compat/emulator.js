// In-process Appwrite REST emulator backed by Postgres (schema "app").
//
// The original Appwrite function code talks to Appwrite only through fetch(). We intercept
// fetch() for one internal base URL and answer each call with SQL, inside the Postgres
// transaction of the current request, using Appwrite's exact JSON shapes and status codes.
// The original code (legacy/) therefore runs unmodified.
//
// Appwrite semantics reproduced:
//   * documents: list/get/create/update/delete, unknown attribute -> 400, missing required -> 400,
//     size/min/max/type checks -> 400, duplicate id or unique index -> 409, missing -> 404,
//     defaults applied on create, "unique()" ids, $createdAt/$updatedAt maintained
//   * queries: equal notEqual lessThan lessThanEqual greaterThan greaterThanEqual between isNull
//     isNotNull startsWith endsWith contains search select orderAsc orderDesc limit offset
//     cursorAfter cursorBefore (default limit 25, default order = creation order)
//   * transactions: createTransaction / staged operations / commit / rollback (savepoints);
//     a transaction never committed is rolled back at the end of the request, like Appwrite's TTL
//   * storage: bucket get, file create (multipart), get, delete, view/download
import { AsyncLocalStorage } from 'node:async_hooks';
import {guardIdentityWrite,guardIdentityDelete} from '../native/phone-bans.js';
import {claimUniqueFcmToken} from '../native/fcm-token-owner.js';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import path from 'node:path';
import {hashProof} from '../credentials.js';

export const als = new AsyncLocalStorage();
const S = 'app';
const qi = (s) => '"' + String(s).replace(/"/g, '""') + '"';
const T = (c) => `${qi(S)}.${qi(c)}`;
const SYSTEM = new Set(['$id', '$createdAt', '$updatedAt', '$sequence', '$permissions', '$databaseId', '$collectionId', '$tenant']);

export class EmulatorError extends Error {
  constructor(status, type, message) { super(message); this.status = status; this.type = type; }
}
const E = {
  notFound: () => new EmulatorError(404, 'document_not_found', 'Document with the requested ID could not be found.'),
  exists: () => new EmulatorError(409, 'document_already_exists', 'Document with the requested ID already exists. Try again with a different ID or use ID.unique() to generate a unique ID.'),
  invalid: (m) => new EmulatorError(400, 'document_invalid_structure', `Invalid document structure: ${m}`),
  query: (m) => new EmulatorError(400, 'general_query_invalid', `Invalid query: ${m}`),
  collection: () => new EmulatorError(404, 'collection_not_found', 'Collection with the requested ID could not be found.'),
  tx: () => new EmulatorError(404, 'transaction_not_found', 'Transaction with the requested ID could not be found.'),
  file: () => new EmulatorError(404, 'storage_file_not_found', 'The requested file could not be found.'),
  bucket: () => new EmulatorError(404, 'storage_bucket_not_found', 'Storage bucket with the requested ID could not be found.'),
};

const iso = (d) => (d instanceof Date ? d.toISOString().replace('Z', '+00:00') : d);
// Read-mostly collections whose list results are cached per write-generation (migration 006).
const CACHED = new Set(['SavedLocation', 'AppSettings', 'AppUpdateSettings', 'AnnouncementV1', 'AppGuideContentV1', 'AppGuideUsageSectionV2', 'AppGuideUsageImageV1', 'TickerBannerV1']);
const CACHE_MAX = 300, CACHE_TTL_MS = 60_000;
const stmtNames = new Map();
function stmtName(text) {
  let n = stmtNames.get(text);
  if (!n) { n = 'e' + crypto.createHash('sha1').update(text).digest('hex').slice(0, 20); if (stmtNames.size < 5000) stmtNames.set(text, n); }
  return n;
}
const uniqueId = () => crypto.randomBytes(10).toString('hex'); // Appwrite ID.unique(): 20 hex chars

// Minimal fetch Response for in-process calls (the original code reads ok/status/text()/json()); a real
// undici Response costs web-streams setup on every one of the ~10-30 database calls per request.
const JSON_HEADERS = new Headers({ 'content-type': 'application/json' });
function lite(status, text) {
  return { ok: status >= 200 && status < 300, status, statusText: '', headers: JSON_HEADERS, redirected: false, url: '', bodyUsed: false,
    text: async () => text, json: async () => JSON.parse(text), arrayBuffer: async () => Buffer.from(text) };
}

export class Emulator {
  /** @param {{pool, databaseId?: string, storageDir?: string, buckets?: string[], onWrite?: Function}} opts */
  constructor({ pool, databaseId = 'mingalarpartaxi', storageDir = '/data/storage', buckets = [], onWrite = null, enqueueWrites = null }) {
    this.pool = pool; this.databaseId = databaseId; this.storageDir = storageDir;
    this.buckets = new Set(buckets); this.onWrite = onWrite; this.enqueueWrites = enqueueWrites; this.schema = new Map();
    // Autocommit mutations must commit their event jobs in the SAME transaction.
    for (const name of ['create', 'createMany', 'update', 'increment', 'delete', 'fileCreate', 'fileDelete']) {
      const original = this[name].bind(this);
      this[name] = (...args) => als.getStore()?.client ? original(...args) : this.writeTransaction(() => original(...args));
    }
  }

  async writeTransaction(fn) {
    const client = await this.pool.connect();
    const ctx = { mode: 'auto', client, txs: new Map(), txWrites: [], writes: [], failed: null };
    try {
      await client.query('BEGIN');
      const result = await als.run(ctx, fn);
      if (ctx.failed) throw ctx.failed;
      if (this.enqueueWrites) await this.enqueueWrites(client, ctx.txWrites);
      await client.query('COMMIT');
      if (ctx.txWrites.length && this.onWrite) this.onWrite(ctx.txWrites);
      return result;
    } catch (e) { await client.query('ROLLBACK').catch(() => {}); throw e; }
    finally { client.release(); }
  }

  async load() {
    const { rows } = await this.pool.query(`SELECT collection, schema FROM ${T('_schema')}`);
    for (const r of rows) {
      const attrs = new Map((r.schema.attributes || []).filter((a) => !a.status || a.status === 'available').map((a) => [a.key, a]));
      this.schema.set(r.collection, { attrs, order: [...attrs.keys()] });
    }
    for (const r of (await this.pool.query(`SELECT DISTINCT bucket FROM ${T('_files')}`)).rows) this.buckets.add(r.bucket);
    // Cache only tables that really carry the generation trigger (never a stale answer).
    this.cached = new Set(); this.listCache = new Map();
    const t = await this.pool.query(`SELECT c.relname FROM pg_trigger g JOIN pg_class c ON c.oid = g.tgrelid JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = 'app' AND g.tgname = 'callme_cache_gen' AND to_regclass('public.cache_gen') IS NOT NULL`).catch(() => ({ rows: [] }));
    for (const r of t.rows) if (CACHED.has(r.relname)) this.cached.add(r.relname);
    return this;
  }

  col(c) { const s = this.schema.get(c); if (!s) throw E.collection(); return s; }

  doc(c, row) {
    if (!row) return row;
    const { order } = this.col(c);
    const out = { $id: row.$id };
    for (const k of order) out[k] = row[k] ?? null;
    out.$createdAt = iso(row.$createdAt); out.$updatedAt = iso(row.$updatedAt);
    out.$permissions = []; out.$databaseId = this.databaseId; out.$collectionId = c;
    return out;
  }

  // ---------- validation exactly where Appwrite would reject ----------
  validate(c, data, { create }) {
    const { attrs } = this.col(c);
    const clean = {};
    for (const [k, v] of Object.entries(data || {})) {
      if (SYSTEM.has(k)) continue;
      const a = attrs.get(k);
      if (!a) throw E.invalid(`Unknown attribute: "${k}"`);
      if (v === null || v === undefined) {
        if (a.required) throw E.invalid(`Missing required attribute "${k}"`);
        clean[k] = null; continue;
      }
      const check = (x) => {
        switch (a.type) {
          case 'string': case 'varchar':
            if (typeof x !== 'string') throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid string and no longer than ${a.size} chars`);
            if (a.size && x.length > a.size) throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid string and no longer than ${a.size} chars`);
            if (a.format === 'enum' && a.elements && !a.elements.includes(x)) throw E.invalid(`Attribute "${k}" has invalid format.`);
            return x;
          case 'integer': case 'bigint':
            if (typeof x !== 'number' || !Number.isInteger(x)) throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid integer`);
            if ((a.min != null && x < a.min) || (a.max != null && x > a.max)) throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid range between ${a.min} and ${a.max}`);
            return x;
          case 'double': case 'float':
            if (typeof x !== 'number' || !Number.isFinite(x)) throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid float`);
            if ((a.min != null && x < a.min) || (a.max != null && x > a.max)) throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid range between ${a.min} and ${a.max}`);
            return x;
          case 'boolean':
            if (typeof x !== 'boolean') throw E.invalid(`Attribute "${k}" has invalid type. Value must be a valid boolean`);
            return x;
          case 'datetime':
            if (Number.isNaN(Date.parse(x))) throw E.invalid(`Attribute "${k}" has invalid type. Value must be valid date`);
            return x;
          default: return x;
        }
      };
      if (a.array) {
        if (!Array.isArray(v)) throw E.invalid(`Attribute "${k}" must be an array`);
        clean[k] = v.map(check);
      } else {
        if (Array.isArray(v)) throw E.invalid(`Attribute "${k}" must not be an array`);
        clean[k] = check(v);
      }
    }
    if (create) {
      for (const [k, a] of attrs) {
        if (k in clean) continue;
        if (a.default !== undefined && a.default !== null) clean[k] = a.default;
        else if (a.required) throw E.invalid(`Missing required attribute "${k}"`);
      }
    }
    return clean;
  }

  // ---------- SQL execution inside the request transaction ----------
  async sql(text, params) {
    // Named (prepared) statements: Postgres parses + plans each distinct query once per connection instead of
    // on every call. The name is a hash of the text, so it is stable across connections.
    const q = text.length < 4000 ? { name: stmtName(text), text, values: params } : { text, values: params };
    const ctx = als.getStore();
    if (ctx && ctx.client) {
      try { return await ctx.client.query(q); }
      catch (e) {
        ctx.failed = e;
        if (['40001', '40P01'].includes(e.code)) ctx.retry = true;
        // Table recreated under a live connection (re-import): drop this connection's stale statements, re-run.
        if (e.code === '0A000' || e.code === '26000') { ctx.client.callmeStale = true; ctx.retry = true; }
        throw e;
      }
    }
    const c = await this.pool.connect(); // autocommit: event handlers outside a transaction, tools, tests
    let stale = false;
    try { return await c.query(q); }
    catch (e) { if (e.code === '0A000' || e.code === '26000') stale = true; throw e; }
    finally { c.release(stale || undefined); }
  }

  async list(c, queries, {scope=null}={}) {
    const s = this.col(c);
    const parsed = queries.map((q) => { try { return typeof q === 'string' ? JSON.parse(q) : q; } catch { throw E.query('Invalid query'); } });
    const where = [], params = [], order = [];
    let limit = 25, offset = 0, cursor = null, select = null;
    const p = (v) => { params.push(v); return `$${params.length}`; };
    if(scope)where.push(scope(p));
    const colRef = (k) => {
      if (k === '$id' || k === '$createdAt' || k === '$updatedAt') return qi(k);
      if (k === '$sequence') return qi('$createdAt');
      if (!s.attrs.has(k)) throw E.query(`Attribute not found in schema: ${k}`);
      return qi(k);
    };
    const isArr = (k) => s.attrs.get(k)?.array;
    // Filter queries become SQL conditions; or/and (Appwrite 1.5+) nest them.
    const cond = (q) => {
      const v = q.values || [], a = q.attribute;
      switch (q.method) {
        case 'equal': return isArr(a) ? `${colRef(a)} && ${p(v)}` : `${colRef(a)} = ANY(${p(v)})`;
        case 'notEqual': return `${colRef(a)} IS DISTINCT FROM ${p(v[0])}`;
        case 'lessThan': return `${colRef(a)} < ${p(v[0])}`;
        case 'lessThanEqual': return `${colRef(a)} <= ${p(v[0])}`;
        case 'greaterThan': return `${colRef(a)} > ${p(v[0])}`;
        case 'greaterThanEqual': return `${colRef(a)} >= ${p(v[0])}`;
        case 'between': return `${colRef(a)} BETWEEN ${p(v[0])} AND ${p(v[1])}`;
        case 'isNull': return `${colRef(a)} IS NULL`;
        case 'isNotNull': return `${colRef(a)} IS NOT NULL`;
        case 'startsWith': return `${colRef(a)} LIKE ${p(String(v[0]).replace(/[\\%_]/g, '\\$&') + '%')}`;
        case 'endsWith': return `${colRef(a)} LIKE ${p('%' + String(v[0]).replace(/[\\%_]/g, '\\$&'))}`;
        case 'contains': return isArr(a) ? `${colRef(a)} && ${p(v)}` : `(${v.map((x) => `${colRef(a)} ILIKE ${p('%' + String(x).replace(/[\\%_]/g, '\\$&') + '%')}`).join(' OR ')})`;
        case 'search': return `${colRef(a)} ILIKE ${p('%' + String(v[0]).replace(/[\\%_]/g, '\\$&') + '%')}`;
        case 'or': case 'and': {
          const parts = v.map((x) => cond(typeof x === 'string' ? JSON.parse(x) : x));
          if (!parts.length || parts.includes(null)) throw E.query(`${q.method} needs filter queries`);
          return `(${parts.map((x) => `(${x})`).join(q.method === 'or' ? ' OR ' : ' AND ')})`;
        }
        default: return null;
      }
    };
    for (const q of parsed) {
      const v = q.values || [], a = q.attribute;
      const c2 = cond(q);
      if (c2 !== null) { where.push(c2); continue; }
      switch (q.method) {
        case 'select': select = v; break;
        case 'orderAsc': order.push([colRef(a || '$id'), 'ASC']); break;
        case 'orderDesc': order.push([colRef(a || '$id'), 'DESC']); break;
        case 'limit': limit = Number(v[0]); break;
        case 'offset': offset = Number(v[0]); break;
        case 'cursorAfter': cursor = { id: v[0], dir: 'after' }; break;
        case 'cursorBefore': cursor = { id: v[0], dir: 'before' }; break;
        default: throw E.query(`Query method not supported: ${q.method}`);
      }
    }
    if (!Number.isInteger(limit) || limit < 0 || limit > 5000) throw E.query('Invalid limit');
    if (!Number.isSafeInteger(offset) || offset < 0 || offset > 1000000) throw E.query('Invalid offset');
    if (!order.length) order.push([qi('$createdAt'), 'ASC']);
    order.push([qi('$id'), order.at(-1)[1]]); // deterministic tie-break, also the cursor key
    if (cursor) {
      const cur = (await this.sql(`SELECT * FROM ${T(c)} WHERE "$id" = $1`, [cursor.id])).rows[0];
      if (!cur) throw new EmulatorError(400, 'general_cursor_not_found', 'Cursor not found.');
      const cols = order.map(([ref, dir]) => ({ ref, dir, val: cur[ref.slice(1, -1).replace(/""/g, '"')] }));
      const ors = cols.map((c2, i) => {
        const eqs = cols.slice(0, i).map((x) => `${x.ref} IS NOT DISTINCT FROM ${p(x.val)}`);
        const forward = (c2.dir === 'ASC') === (cursor.dir === 'after');
        return [...eqs, `${c2.ref} ${forward ? '>' : '<'} ${p(c2.val)}`].join(' AND ');
      });
      where.push(`(${ors.map((x) => `(${x})`).join(' OR ')})`);
    }
    const w = where.length ? `WHERE ${where.join(' AND ')}` : '';
    const ob = order.map(([r, d]) => `${r} ${cursor?.dir === 'before' ? (d === 'ASC' ? 'DESC' : 'ASC') : d}`).join(', ');
    const text = `SELECT * FROM ${T(c)} ${w} ORDER BY ${ob} LIMIT ${limit} OFFSET ${offset}`;
    let key = null, gen = null;
    if (this.cached?.has(c)) {
      gen = (await this.sql('SELECT gen FROM public.cache_gen WHERE collection = $1', [c])).rows[0]?.gen ?? 'none';
      key = `${c}\u0000${text}\u0000${JSON.stringify(params)}\u0000${select ? select.join(',') : ''}`;
      const hit = this.listCache.get(key);
      if (hit && hit.gen === gen && Date.now() - hit.at < CACHE_TTL_MS) {
        this.listCache.delete(key); this.listCache.set(key, hit); // LRU
        return { docs: JSON.parse(hit.json), where: w, params }; // fresh copies: callers may mutate
      }
    }
    const { rows } = await this.sql(text, params);
    if (cursor?.dir === 'before') rows.reverse();
    let docs = rows.map((r) => this.doc(c, r));
    if (select && !select.includes('*')) {
      docs = docs.map((d) => { const o = {}; for (const k of Object.keys(d)) if (k.startsWith('$') || select.includes(k)) o[k] = d[k]; return o; });
    }
    if (key) {
      this.listCache.set(key, { gen, at: Date.now(), json: JSON.stringify(docs) });
      if (this.listCache.size > CACHE_MAX) this.listCache.delete(this.listCache.keys().next().value);
    }
    return { docs, where: w, params };
  }

  async count(c, where, params) {
    return Number((await this.sql(`SELECT count(*)::int n FROM (SELECT 1 FROM ${T(c)} ${where} LIMIT 5000) x`, params)).rows[0].n);
  }

  async get(c, id) {
    this.col(c);
    const row = (await this.sql(`SELECT * FROM ${T(c)} WHERE "$id" = $1`, [id])).rows[0];
    if (!row) throw E.notFound();
    return this.doc(c, row);
  }

  async create(c, id, data) {
    await guardIdentityWrite(this,c,id,data,true);
    if(['UserAccount','RegistrationRequest'].includes(c) && data?.passcode)data={...data,passcode:await hashProof(data.passcode)};
    if (c === 'TopUpRecord' && String(data?.type).toLowerCase() === 'deposit' &&
        (!String(data?.userId || '').trim() || !String(data?.driverPhone || '').trim())) throw E.invalid('Top-up identity is required');
    const docId = !id || id === 'unique()' ? uniqueId() : String(id);
    if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(docId)) throw new EmulatorError(400, 'general_argument_invalid', 'Invalid `documentId` param: Parameter must contain at most 36 chars. Valid chars are a-z, A-Z, 0-9, period, hyphen, and underscore. Can\'t start with a special char');
    const clean = this.validate(c, data, { create: true });
    await claimUniqueFcmToken(this, c, docId, clean);
    const keys = Object.keys(clean);
    const cols = ['"$id"', '"$createdAt"', '"$updatedAt"', ...keys.map(qi)];
    const vals = ['$1', 'now()', 'now()', ...keys.map((_, i) => `$${i + 2}`)];
    const r = await this.sql(`INSERT INTO ${T(c)} (${cols.join(',')}) VALUES (${vals.join(',')}) ON CONFLICT DO NOTHING RETURNING *`,
      [docId, ...keys.map((k) => clean[k])]);
    if (!r.rows[0]) throw E.exists();
    const d = this.doc(c, r.rows[0]); this.written(c, 'create', d); return d;
  }

  /**
   * callme-core extension: create many documents in ONE statement. Rows whose id already exists are skipped
   * (not an error); the created documents are returned. Used by the dispatch fan-out: one order goes to ~1000
   * drivers, and 1000 single INSERTs made the last drivers see the order ~4 s after the first.
   */
  async createMany(c, items) {
    if(['UserAccount','Customer','RegistrationRequest'].includes(c))
      for(const item of items)await guardIdentityWrite(this,c,item.id,item.data,true);
    const created = [];
    for (let i = 0; i < items.length; i += 400) {
      const chunk = items.slice(i, i + 400).map(({ id, data }) => {
        const docId = String(id);
        if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(docId)) throw new EmulatorError(400, 'general_argument_invalid', 'Invalid `documentId` param');
        return [docId, this.validate(c, data, { create: true })];
      });
      if (!chunk.length) continue;
      const keys = [...new Set(chunk.flatMap(([, d]) => Object.keys(d)))];
      const cols = ['"$id"', '"$createdAt"', '"$updatedAt"', ...keys.map(qi)];
      const params = [], rows = [];
      for (const [docId, d] of chunk) {
        const ph = [`$${params.push(docId)}`, 'now()', 'now()'];
        for (const k of keys) ph.push(k in d ? `$${params.push(d[k])}` : 'DEFAULT');
        rows.push(`(${ph.join(',')})`);
      }
      const r = await this.sql(`INSERT INTO ${T(c)} (${cols.join(',')}) VALUES ${rows.join(',')} ON CONFLICT DO NOTHING RETURNING *`, params);
      for (const row of r.rows) { const d = this.doc(c, row); this.written(c, 'create', d); created.push(d); }
    }
    return created;
  }

  async update(c, id, data) {
    await guardIdentityWrite(this,c,id,data,false);
    if(c==='UserAccount'&&['role','passcode','currentDeviceId','bannedUntil'].some(key=>Object.hasOwn(data||{},key))) {
      // Lock before checking archive so a concurrent unban cannot race an archive commit.
      await this.sql('SELECT "$id" FROM app."UserAccount" WHERE "$id"=$1 FOR UPDATE',[id]);
      if((await this.sql('SELECT 1 FROM backend_account_archive WHERE account_id=$1',[id])).rowCount)
        throw new EmulatorError(409,'account_archived','Archived identities cannot be re-enabled through ordinary account commands');
    }
    if(['UserAccount','RegistrationRequest'].includes(c) && data?.passcode)data={...data,passcode:await hashProof(data.passcode)};
    const clean = this.validate(c, data, { create: false });
    await claimUniqueFcmToken(this, c, id, clean);
    const keys = Object.keys(clean);
    const sets = [...keys.map((k, i) => `${qi(k)} = $${i + 2}`), '"$updatedAt" = now()'];
    const r = await this.sql(`UPDATE ${T(c)} SET ${sets.join(', ')} WHERE "$id" = $1 RETURNING *`, [id, ...keys.map((k) => clean[k])]);
    if (!r.rows[0]) throw E.notFound();
    const d = this.doc(c, r.rows[0]); this.written(c, 'update', d); return d;
  }

  async increment(c, id, attribute, by, { min, max } = {}) {
    const a = this.col(c).attrs.get(attribute);
    if (!a || !['integer', 'bigint', 'double', 'float'].includes(a.type)) throw E.invalid(`Unknown attribute: "${attribute}"`);
    const conds = ['"$id" = $1'], params = [id, by];
    if (min !== undefined && min !== null) { params.push(min); conds.push(`${qi(attribute)} + $2 >= $${params.length}`); }
    if (max !== undefined && max !== null) { params.push(max); conds.push(`${qi(attribute)} + $2 <= $${params.length}`); }
    const r = await this.sql(`UPDATE ${T(c)} SET ${qi(attribute)} = COALESCE(${qi(attribute)}, 0) + $2, "$updatedAt" = now() WHERE ${conds.join(' AND ')} RETURNING *`, params);
    if (!r.rows[0]) {
      const exists = (await this.sql(`SELECT 1 FROM ${T(c)} WHERE "$id" = $1`, [id])).rowCount;
      if (!exists) throw E.notFound();
      throw new EmulatorError(400, 'attribute_limit_exceeded', 'Attribute value exceeds the allowed range.');
    }
    const d = this.doc(c, r.rows[0]); this.written(c, 'update', d); return d;
  }

  async delete(c, id) {
    this.col(c);
    const r = await this.sql(`DELETE FROM ${T(c)} WHERE "$id" = $1 RETURNING *`, [id]);
    if (!r.rows[0]) throw E.notFound();
    await guardIdentityDelete(this, c, r.rows[0]);
    this.written(c, 'delete', this.doc(c, r.rows[0]));
  }

  written(collection, type, doc) {
    const ctx = als.getStore();
    const w = { collection, type, doc };
    if (ctx?.mode === 'auto') {
      if (ctx.client) ctx.txWrites.push(w);           // inside a real transaction: emit after COMMIT
      else if (this.onWrite) this.onWrite([w]);       // autocommitted already: emit now
    } else if (ctx) ctx.writes.push(w);               // request mode: runner emits after COMMIT
    else if (this.onWrite) this.onWrite([w]);
  }

  // ---------- transactions (savepoints inside the request transaction) ----------
  async txCreate() {
    const ctx = als.getStore();
    const id = uniqueId();
    if (ctx) { ctx.txOffsets ||= new Map(); ctx.txOffsets.set(id, [ctx.writes?.length || 0,ctx.txWrites?.length || 0]); }
    if (ctx?.mode === 'auto' && !ctx.client) {
      // Event handler: an Appwrite transaction becomes a real Postgres transaction on a pinned connection.
      ctx.client = await this.pool.connect();
      await ctx.client.query('BEGIN ISOLATION LEVEL REPEATABLE READ');
      ctx.outer = id; ctx.txWrites = [];
      ctx.txs.set(id, 'open');
    } else if (ctx) { await this.sql(`SAVEPOINT ${qi('tx_' + id)}`); ctx.txs.set(id, 'open'); }
    return { $id: id, status: 'pending', operations: 0, expiresAt: iso(new Date(Date.now() + 300000)), $createdAt: iso(new Date()), $updatedAt: iso(new Date()) };
  }
  txCheck(id) { const ctx = als.getStore(); if (ctx && ctx.txs.get(id) !== 'open') throw E.tx(); }
  async txStage(id, operations) {
    this.txCheck(id);
    for (const op of operations || []) {
      const c = op.collectionId, d = op.documentId;
      if (op.databaseId && op.databaseId !== this.databaseId) throw new EmulatorError(404, 'database_not_found', 'Database not found');
      if (op.action === 'create') await this.create(c, d, op.data);
      else if (op.action === 'update') await this.update(c, d, op.data);
      else if (op.action === 'upsert') { try { await this.create(c, d, op.data); } catch (e) { if (e.status !== 409) throw e; await this.update(c, d, op.data); } }
      else if (op.action === 'delete') await this.delete(c, d);
      else if (op.action === 'increment' || op.action === 'decrement') {
        const v = Number(op.data?.value ?? 1) * (op.action === 'decrement' ? -1 : 1);
        await this.increment(c, d, op.data?.attribute, v, { min: op.data?.min, max: op.data?.max });
      } else throw new EmulatorError(400, 'general_argument_invalid', `Unsupported operation ${op.action}`);
    }
    return { $id: id, status: 'pending', operations: (operations || []).length };
  }
  async txFinish(id, commit) {
    this.txCheck(id);
    const ctx = als.getStore();
    if (ctx?.mode === 'auto' && ctx.outer === id) {
      const client = ctx.client, writes = ctx.txWrites;
      ctx.client = null; ctx.outer = null; ctx.txWrites = [];
      try {
        if (commit && this.enqueueWrites) await this.enqueueWrites(client, writes);
        await client.query(commit ? 'COMMIT' : 'ROLLBACK');
      }
      catch (e) { await client.query('ROLLBACK').catch(() => {}); client.release(); throw e; }
      client.release();
      ctx.txs.set(id, commit ? 'committed' : 'rolledback');
      if (commit && writes.length && this.onWrite) this.onWrite(writes);
    } else if (ctx) {
      if (!commit) {
        await this.sql(`ROLLBACK TO SAVEPOINT ${qi('tx_' + id)}`);
        const offsets=ctx.txOffsets?.get(id) || [0,0];
        ctx.writes?.splice(offsets[0]); ctx.txWrites?.splice(offsets[1]);
      }
      ctx.txs.set(id, commit ? 'committed' : 'rolledback');
    }
    return { $id: id, status: commit ? 'committed' : 'rolledBack' };
  }

  // ---------- storage ----------
  fileDoc(f) {
    return { $id: f.id, bucketId: f.bucket, $createdAt: iso(f.created_at), $updatedAt: iso(f.created_at), $permissions: [],
      name: f.name, signature: f.sha256, mimeType: f.mime, sizeOriginal: Number(f.size), chunksTotal: 1, chunksUploaded: 1 };
  }
  async fileCreate(bucket, form) {
    const fileId = String(form.get('fileId') || 'unique()');
    const id = fileId === 'unique()' ? uniqueId() : fileId;
    if (!this.buckets.has(bucket) || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(id)) throw E.bucket();
    const file = form.get('file');
    if (!file || typeof file.arrayBuffer !== 'function') throw new EmulatorError(400, 'storage_file_empty', 'Empty file passed to the endpoint.');
    const buf = Buffer.from(await file.arrayBuffer());
    const sha256 = crypto.createHash('sha256').update(buf).digest('hex');
    const dir = path.join(this.storageDir, bucket);
    await fs.mkdir(dir, { recursive: true });
    const r = await this.sql(`INSERT INTO ${T('_files')} (bucket, id, name, mime, size, sha256) VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT DO NOTHING RETURNING *`,
      [bucket, id, file.name || id, file.type || 'application/octet-stream', buf.length, sha256]);
    if (!r.rows[0]) throw new EmulatorError(409, 'storage_file_already_exists', 'A storage file with the requested ID already exists.');
    await fs.writeFile(path.join(dir, id), buf); // an orphan file after a rollback is harmless; metadata decides
    this.buckets.add(bucket);
    return this.fileDoc(r.rows[0]);
  }
  async fileGet(bucket, id) {
    const f = (await this.sql(`SELECT * FROM ${T('_files')} WHERE bucket = $1 AND id = $2 AND deleted_at IS NULL`, [bucket, id])).rows[0];
    if (!f) throw E.file();
    return f;
  }
  async fileDelete(bucket, id) {
    const r = await this.sql(`UPDATE ${T('_files')} SET deleted_at=now() WHERE bucket=$1 AND id=$2 AND deleted_at IS NULL RETURNING id`, [bucket, id]);
    if (!r.rows[0]) throw E.file();
    // Immutable bytes remain for consistent backups and a recoverable delete.
  }
  async fileBytes(bucket, id) {
    const f = await this.fileGet(bucket, id);
    try { return { meta: f, bytes: await fs.readFile(path.join(this.storageDir, bucket, id)) }; }
    catch (e) { if (e.code === 'ENOENT') throw E.file(); throw e; }
  }

  // ---------- HTTP-shaped router used by the fetch interceptor ----------
  async handle(method, url, body) {
    const seg = url.pathname.replace(/^.*?\/v1\//, '').split('/').map(decodeURIComponent);
    const json = (status, obj) => ({ status, body: obj });
    if (seg[0] === 'functions' && seg[1] === 'mingalarpar-order-expiry-v2' && seg[2] === 'executions' && method === 'POST') {
      const payload = typeof body.body === 'string' ? JSON.parse(body.body) : body.body;
      const due = body.scheduledAt ? new Date(body.scheduledAt) : new Date();
      if (!Number.isFinite(due.getTime())) throw E.invalid('Invalid job schedule');
      const key = `expiry:${payload.orderId}:${payload.action || 'FREEZE'}:${due.toISOString()}`;
      await this.sql(`INSERT INTO jobs(kind,payload,run_at,dedupe_key) VALUES ('fn_event',$1,$2,$3) ON CONFLICT(dedupe_key) DO NOTHING`,
        [{ fn: seg[1], doc: payload }, due, key]);
      return json(201, { $id: uniqueId(), status: 'waiting' });
    }
    if (seg[0] === 'databases' && seg[1] === 'transactions') {
      if (method === 'POST' && seg.length === 2) return json(201, await this.txCreate());
      if (method === 'POST' && seg[3] === 'operations') return json(201, await this.txStage(seg[2], body?.operations));
      if (method === 'PATCH' && seg.length === 3) return json(200, await this.txFinish(seg[2], body?.commit === true && body?.rollback !== true));
    }
    if (seg[0] === 'databases' && seg[1] === this.databaseId && seg.length === 2 && method === 'GET') return json(200, { $id: this.databaseId, name: this.databaseId, enabled: true });
    if (seg[0] === 'databases' && seg[1] === this.databaseId && seg[2] === 'collections' && seg[4] === 'documents') {
      const c = seg[3], id = seg[5];
      if (seg.length === 5 && method === 'GET') {
        // SDK 27 uses queries[0]; the legacy fetch client uses queries[].
        const queries = [...url.searchParams].filter(([key])=>/^queries(?:\[\d*\])?$/.test(key)).map(([,value])=>value);
        const { docs, where, params } = await this.list(c, queries);
        const total = url.searchParams.get('total') === 'true' ? await this.count(c, where, params) : docs.length;
        return json(200, { total, documents: docs });
      }
      if (seg.length === 5 && method === 'POST') return json(201, await this.create(c, body?.documentId, body?.data));
      if (seg.length === 6 && method === 'GET') return json(200, await this.get(c, id));
      if (seg.length === 6 && method === 'PATCH') return json(200, await this.update(c, id, body?.data));
      if (seg.length === 6 && method === 'DELETE') { await this.delete(c, id); return json(204, null); }
      if (seg.length === 8 && method === 'PATCH' && ['increment', 'decrement'].includes(seg[7])) {
        const v = Number(body?.value ?? 1) * (seg[7] === 'decrement' ? -1 : 1);
        return json(200, await this.increment(c, id, seg[6], v, { min: body?.min, max: body?.max }));
      }
    }
    if (seg[0] === 'storage' && seg[1] === 'buckets') {
      const b = seg[2];
      if (seg.length === 3 && method === 'GET') { if (!this.buckets.has(b)) throw E.bucket(); return json(200, { $id: b, name: b, enabled: true }); }
      if (seg.length === 4 && seg[3] === 'files' && method === 'POST') return json(201, await this.fileCreate(b, body));
      if (seg.length === 5 && method === 'GET') return json(200, this.fileDoc(await this.fileGet(b, seg[4])));
      if (seg.length === 5 && method === 'DELETE') { await this.fileDelete(b, seg[4]); return json(204, null); }
    }
    return json(404, { message: `Route not found: ${method} ${url.pathname}`, code: 404, type: 'general_route_not_found' });
  }

  /** Returns a fetch() that serves `base` in-process and passes everything else to realFetch. */
  interceptor(base, realFetch = globalThis.fetch) {
    const prefix = base.replace(/\/$/, '');
    return async (input, init = {}) => {
      const href = typeof input === 'string' ? input : input.url ?? String(input);
      if (!href.startsWith(prefix + '/')) return realFetch(input, init);
      const url = new URL(href), method = (init.method || 'GET').toUpperCase();
      let body = init.body;
      if (typeof body === 'string') { try { body = JSON.parse(body); } catch { body = {}; } }
      try {
        // Event functions (auto mode) hold an Appwrite transaction on a pinned connection. Like Appwrite, a READ
        // WITHOUT transactionId must not see that transaction's staged writes: it runs on its own
        // autocommit connection. (Before: a plain getDocument after a staged update saw the uncommitted change,
        // so the distance dispatch thought the order had changed and stopped every step.)
        const ctx = als.getStore();
        const txId = url.searchParams.get('transactionId') || (body && typeof body === 'object' ? body.transactionId : '');
        const outside = method === 'GET' && ctx?.mode === 'auto' && ctx.client && !txId && !url.pathname.includes('/transactions');
        const r = outside ? await als.run({ ...ctx, client: null, outer: null, txWrites: [] }, () => this.handle(method, url, body))
          : await this.handle(method, url, body);
        return lite(r.status, r.status === 204 ? '' : JSON.stringify(r.body));
      } catch (e) {
        if (e instanceof EmulatorError) return lite(e.status, JSON.stringify({ message: e.message, code: e.status, type: e.type }));
        const status = e.code === '23505' ? 409 : ['22P02', '22003', '22007', '23502'].includes(e.code) ? 400 : 500;
        // A 500 used to reach the caller only as "Server Error": log what Postgres actually said.
        if (status === 500 && !['40001', '40P01'].includes(e.code)) console.error('emulator 500', method, url.pathname, e.code || '', String(e.message).slice(0, 300));
        return lite(status, JSON.stringify({ message: status === 500 ? 'Server Error' : e.message, code: status, type: status === 409 ? 'document_already_exists' : 'general_server_error' }));
      }
    };
  }
}
