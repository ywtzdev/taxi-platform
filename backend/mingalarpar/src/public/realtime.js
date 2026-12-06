// Appwrite-compatible realtime (the protocol of the app's bundled SDK, callme-appwrite-5.0.0):
//   wss://callme.kaitykoko.net/v1/realtime?project=<id>&channels[]=databases.callmetaxi.collections.X.documents
//   server -> {"type":"connected","data":{"channels":[...],"user":null}}
//   server -> {"type":"event","data":{"events":[...],"channels":[...],"timestamp":"...","payload":{doc}}}
//   server -> {"type":"error","data":{"code":..,"message":".."}}
//
// Every committed document write (API, worker, original functions) is published on Postgres NOTIFY 'rt'
// after commit, so all processes feed the same stream. Each socket only receives documents its session
// may read (same rules as the documents API, see policy.js). ActiveDriverLocation events are coalesced
// per document (newest only, at most one per second per socket) - that collection is the GPS flood.
import pg from 'pg';
import { config } from '../config.js';
import { pool } from '../db.js';
import { rule, shape, REALTIME_COLLECTIONS } from './policy.js';
import { actorFor, tokenFrom, ANON } from './session.js';
import { getEmulator } from '../compat/registry.js';

const DB = process.env.CALLMETAXI_DATABASE_ID || 'mingalarpartaxi';
const NOTIFY_MAX = 7900;
const COALESCE = new Set(['ActiveDriverLocation']);
const COALESCE_MS = 100; // merges bursts; adds ~50 ms on average
const ACTOR_REFRESH_MS = 5_000;
const MAX_BUFFERED = 1024 * 1024;      // a socket this far behind is closed (the SDK reconnects and resyncs)
const SOFT_BUFFERED = 128 * 1024;      // above this, GPS frames wait (newest kept) instead of piling up
const SAME = Symbol('unchanged document');
const iso = () => new Date().toISOString().replace('Z', '+00:00');

// ------------------------------------------------------------- publish (every process)
// Writes are queued and flushed together (one NOTIFY round trip per ~5 ms instead of one per write;
// GPS updates are the bulk). Order is kept.
let queue = [], flushing = null;
export function publishWrites(writes) {
  for (const w of writes) {
    if(['LegacySessionV2','CustomerSession','UserAccount'].includes(w.collection)) {
      queue.push(JSON.stringify({auth:true,account:w.collection==='UserAccount'?w.doc?.$id:w.doc?.accountDocumentId,userId:w.doc?.userId}));
    }
    if (!REALTIME_COLLECTIONS.has(w.collection) || !w.doc?.$id) continue;
    let m = JSON.stringify({ c: w.collection, t: w.type, d: w.doc });
    if (Buffer.byteLength(m) > NOTIFY_MAX) m = JSON.stringify({ c: w.collection, t: w.type, ref: w.doc.$id }); // big docs: fetched by the listener
    queue.push(m);
  }
  if (queue.length && !flushing) flushing = new Promise((r) => setTimeout(r, 5)).then(flush);
  return flushing || Promise.resolve();
}
// One dedicated connection with synchronous_commit off: a NOTIFY-only commit needs no fsync wait, and the
// publisher never competes with requests for pool connections.
let pub = null;
async function publisher() {
  if (pub) return pub;
  const c = new pg.Client({ connectionString: config.databaseUrl });
  c.on('error', (e) => { console.error('realtime publisher lost', e.message); if (pub === c) pub = null; });
  await c.connect();
  await c.query('SET synchronous_commit = off');
  return (pub = c);
}
async function flush() {
  while (queue.length) {
    const batch = queue.splice(0, 500);
    try { await (await publisher()).query(`SELECT pg_notify('rt', m) FROM unnest($1::text[]) WITH ORDINALITY AS t(m, i) ORDER BY i`, [batch]); }
    catch (e) { console.error('realtime publish failed', e.message); pub?.end().catch(() => {}); pub = null; }
  }
  flushing = null;
}

// ------------------------------------------------------------- listen (API process)
const sockets = new Set();
export const realtimeStats = () => ({ sockets: sockets.size });
let listener = null;
let stopping = false;
export async function stopRealtime() {
  stopping = true;
  if(flushing)await flushing.catch(()=>{});
  for (const s of sockets) { try { s.ws.terminate(); } catch { /* gone */ } s.close(); }
  const l = listener; listener = null; if (l) await l.end().catch(() => {});
  const p = pub; pub = null; if (p) await p.end().catch(() => {});
}

async function startListener() {
  if (listener) return;
  listener = new pg.Client({ connectionString: config.databaseUrl });
  listener.on('error', (e) => { if (stopping) return; console.error('realtime listener lost', e.message); listener = null; setTimeout(() => startListener().catch(() => {}), 1000); });
  await listener.connect();
  listener.on('notification', (n) => { if (n.channel === 'rt') onNotify(n.payload).catch((e) => console.error('realtime event', e.message)); });
  await listener.query('LISTEN rt');
}

async function onNotify(raw) {
  if (!sockets.size) return;
  const m = JSON.parse(raw);
  if(m.auth) {
    for(const s of sockets)if((m.account && s.actor.$id===m.account)||(m.userId && s.actor.userId===m.userId)) {
      await s.refresh();if(s.actor.kind==='anon')s.ws.close(1008,'session no longer valid');
    }
    return;
  }
  let doc = m.d;
  if (!doc && m.ref) {
    if (m.t === 'delete') doc = { $id: m.ref, $collectionId: m.c, $databaseId: DB };
    else { try { doc = await getEmulator().get(m.c, m.ref); } catch { return; } } // gone again = nothing to tell
  }
  const ev = buildEvent(m.c, m.t, doc);
  if (m.c === 'RideOrder' && doc?.$id) for (const s of sockets) s.customerOrders.delete(doc.$id);
  for (const s of sockets) s.deliver(m.c, doc, ev).catch(() => {});
}

function buildEvent(c, type, doc) {
  // The app only tests events for ".create" / ".update" / ".delete" (AppRealtimeHub listeners); 4 forms are
  // enough and keep each frame ~3x smaller than Appwrite's 18-entry list (this stream is ~13k frames/s).
  const id = doc.$id;
  const events = [`databases.${DB}.collections.${c}.documents.${id}.${type}`, `databases.${DB}.collections.${c}.documents.${id}`,
    `databases.${DB}.collections.${c}.documents.*.${type}`, `databases.*.collections.*.documents.*.${type}`];
  const channels = ['documents', `databases.${DB}.collections.${c}.documents`, `databases.${DB}.collections.${c}.documents.${id}`];
  return { events, channels, timestamp: iso() };
}

// ------------------------------------------------------------- one socket
class RtSocket {
  constructor(ws, channels, token) {
    this.ws = ws; this.channels = new Set(channels); this.token = token; this.actor = ANON;
    this.pending = new Map(); this.timer = null; this.customerOrders = new Map();
  }
  async refresh() { this.actor = await actorFor(this.token).catch(() => ANON); }
  send(obj) {
    if (this.ws.readyState !== 1) return;
    if (this.ws.bufferedAmount > MAX_BUFFERED) { this.ws.close(1013, 'slow consumer'); return; }
    this.ws.send(typeof obj === 'string' ? obj : JSON.stringify(obj));
  }
  async allowed(c, doc) {
    // GPS flood control: only staff (fleet map) receive everyone's location; a driver receives only their
    // own. Drivers read the fleet size through ACTIVE_TAXIS_COUNT; targeted reads still use the documents API.
    if (c === 'ActiveDriverLocation' && this.actor.kind === 'user' && !['admin', 'monitor', 'superadmin'].includes(this.actor.role) &&
        String(doc.phone ?? '').trim() !== this.actor.phone) return null;
    let decision;
    try { decision = rule(c).read(this.actor, { queries: [] }); } catch { return null; }
    if(c==='RideOrder'&&doc.transferDirection==='out'&&this.actor.kind==='user'&&
      !['admin','monitor','superadmin'].includes(this.actor.role)&&doc.creatorId!==this.actor.userId&&doc.createdBy!==this.actor.phone){
      if(doc.customerPortalOrder===true&&String(doc.dispatchWave).toUpperCase()==='STAFF')return null;
      return {$id:doc.$id,$collectionId:doc.$collectionId,$databaseId:doc.$databaseId,$updatedAt:doc.$updatedAt,status:'transferred',transferDirection:'out'};
    }
    if (!decision.filter && !decision.project && !decision.select && !decision.strip && !decision.needsCustomerOrders && !decision.maxLimit) return SAME;
    const ctx = {};
    if (decision.needsCustomerOrders) {
      const ch = String(doc.channelId ?? '').trim();
      if (!this.customerOrders.has(ch)) {
        const r = await pool.query(`SELECT 1 FROM app."RideOrder" WHERE "$id"=$1 AND
          ("creatorId"=$2 OR "acceptedById"=$2 OR "createdBy"=$3 OR "acceptedBy"=$3)`, [ch,this.actor.userId,this.actor.phone]);
        this.customerOrders.set(ch, r.rowCount > 0);
        if (this.customerOrders.size > 500) this.customerOrders.delete(this.customerOrders.keys().next().value);
      }
      ctx.customerOrders = new Set(this.customerOrders.get(ch) ? [ch] : []);
    }
    return shape([doc], decision, this.actor, ctx)[0] || null;
  }
  async deliver(c, doc, ev) {
    const matched = ev.channels.filter((ch) => this.channels.has(ch));
    if (!matched.length) return;
    const payload = await this.allowed(c, doc);
    if (!payload) return;
    // Most sockets see the document unchanged: serialize that message once per event, not once per socket.
    const msg = payload === SAME
      ? (ev.shared ??= JSON.stringify({ type: 'event', data: { events: ev.events, channels: ev.channels, timestamp: ev.timestamp, payload: doc } }))
      : { type: 'event', data: { events: ev.events, channels: ev.channels, timestamp: ev.timestamp, payload } };
    if (!COALESCE.has(c)) return this.send(msg);
    this.pending.set(c + ':' + doc.$id, msg);
    if (!this.timer) this.timer = setTimeout(() => this.flushPending(), COALESCE_MS);
  }
  flushPending() {
    this.timer = null;
    if (this.ws.readyState !== 1) return;
    // Slow reader: keep only the newest point per driver and retry later - memory stays bounded by #drivers.
    if (this.ws.bufferedAmount > SOFT_BUFFERED) { this.timer = setTimeout(() => this.flushPending(), COALESCE_MS); return; }
    const all = [...this.pending.values()]; this.pending.clear();
    for (const x of all) this.send(x);
  }
  close() { clearTimeout(this.timer); clearInterval(this.refresher); sockets.delete(this); }
}

export async function registerRealtime(app) {
  stopping = false;
  await startListener();
  app.addHook('onClose', stopRealtime);
  const handler = async (socket, req) => {
    const url = new URL(req.url, 'http://x');
    const channels = url.searchParams.getAll('channels[]').filter((c) => c && c.length < 300).slice(0, 100);
    if (!channels.length) { socket.send(JSON.stringify({ type: 'error', data: { code: 1008, message: 'Missing channels' } })); return socket.close(1008, 'Missing channels'); }
    const s = new RtSocket(socket, channels, tokenFrom(req.headers));
    socket.on('close', () => s.close());
    socket.on('error', () => s.close());
    socket.on('message', (data) => {
      try { const m = JSON.parse(String(data)); if (m?.type === 'ping') s.send({ type: 'pong' }); } catch { /* ignore */ }
    });
    await s.refresh();
    if(socket.readyState!==1)return;
    // Subscribe only after identity is loaded. Clients snapshot on the connected
    // frame, closing the handshake→authentication gap without dropping live changes.
    sockets.add(s);
    s.refresher = setInterval(async()=>{await s.refresh();if(s.token && s.actor.kind==='anon')s.ws.close(1008,'session no longer valid');},ACTOR_REFRESH_MS);
    s.send({ type: 'connected', data: { channels, user: null } });
  };
  app.get('/v1/realtime', { websocket: true }, handler);
}
