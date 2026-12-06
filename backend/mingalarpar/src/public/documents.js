// Appwrite-compatible public REST API for the Android SDK (databases + storage), with policy.js rules.
//   GET    /v1/databases/:db/collections/:c/documents            list   (queries[]=...)
//   GET    /v1/databases/:db/collections/:c/documents/:id        get
//   POST   /v1/databases/:db/collections/:c/documents            create {documentId, data}
//   PATCH  /v1/databases/:db/collections/:c/documents/:id        update {data}
//   DELETE /v1/databases/:db/collections/:c/documents/:id        delete
//   POST   /v1/storage/buckets/:b/files                          upload (multipart, chunked like the SDK)
//   GET    /v1/storage/buckets/:b/files/:id[/view|/download]     metadata / bytes (public by unguessable id, as before)
//   DELETE /v1/storage/buckets/:b/files/:id                      delete (signed-in members)
import { labelDeleted, LABELLED_COLLECTIONS } from '../native/deleted-labels.js';
import fs from 'node:fs/promises';
import path from 'node:path';
import { getEmulator } from '../compat/registry.js';
import { EmulatorError } from '../compat/emulator.js';
import { pool } from '../db.js';
import {publicChatGuard,publicChatMutationGuard,federatedReadScope} from '../federation/runtime.js';
import { check, rule, shape, Denied } from './policy.js';
import { actorFor, tokenFrom, ANON } from './session.js';
import {readScope} from './scope.js';
import {readableMedia,verifyMediaReferences} from './media.js';

const DB = process.env.CALLMETAXI_DATABASE_ID || 'mingalarpartaxi';
const MAX_FILE = 30_000_000;
const MEDIA_TYPES=new Set(['image/jpeg','image/png','image/webp','image/gif','image/heic','audio/mp4','audio/aac','audio/mpeg','audio/wav','audio/ogg','audio/3gpp','audio/amr','audio/webm']);
const ANON_UPLOADS_PER_HOUR = 30;
const anonUploads = new Map(); // ip -> [timestamps]

// Driver positions carry the phone's clock (lastUpdated). A phone whose clock is set wrong would look stale (or
// from the future) to everyone and never get dispatch offers; positions are sent within seconds of the fix, so a
// time more than a minute off the server clock is replaced by the server time.
const CLOCK_FIXED = { ActiveDriverLocation: 'lastUpdated' };
function fixClock(c, data) {
  const k = CLOCK_FIXED[c];
  if (!k || !data || typeof data[k] !== 'number') return data;
  // CALLME_SERVER_CLOCK_V1: a fix time in the future (phone clock ahead, even by seconds) made the Customer's
  // driver tracking reject the position as "invalid" (negative age): the car vanished from the Customer map.
  const now = Date.now(), v = data[k];
  return v > now + 1_000 || now - v > 60_000 ? { ...data, [k]: now } : data;
}

const MIME_BY_EXT = { m4a: 'audio/mp4', aac: 'audio/aac', mp3: 'audio/mpeg', wav: 'audio/wav', ogg: 'audio/ogg', oga: 'audio/ogg', opus: 'audio/ogg',
  '3gp': 'audio/3gpp', amr: 'audio/amr', webm: 'audio/webm', mp4: 'audio/mp4', jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', gif: 'image/gif', heic: 'image/heic' };
const mimeFromName = (name) => MIME_BY_EXT[String(name || '').toLowerCase().split('.').pop()] || '';
const err = (reply, status, type, message) => reply.code(status).send({ message, code: status, type, version: 'callme-core' });
function fail(reply, e, req) {
  if (e instanceof Denied) return err(reply, 401, e.type, e.message);
  if(e?.publicCode)return err(reply,e.status||400,e.publicCode,e.message);
  if (e instanceof EmulatorError) return err(reply, e.status, e.type, e.message);
  if (e?.code === '23505') return err(reply, 409, 'document_already_exists', 'Document with the requested ID already exists.');
  if (['22P02', '22003', '22007', '23502'].includes(e?.code)) return err(reply, 400, 'document_invalid_structure', e.message);
  req.log.error(e);
  return err(reply, 500, 'general_unknown', 'Server Error');
}

async function actorOf(req) { return req.callmeActor ??= await actorFor(tokenFrom(req.headers)); }

async function customerOrderIds(actor, docs) {
  const ids = [...new Set(docs.map((d) => String(d.channelId ?? '').trim()).filter(Boolean))];
  if (!ids.length) return new Set();
  const r = await pool.query(`SELECT "$id" FROM app."RideOrder" WHERE "$id" = ANY($1) AND
    ("creatorId"=$2 OR "acceptedById"=$2 OR "createdBy"=$3 OR "acceptedBy"=$3)`, [ids, actor.userId,actor.phone]);
  return new Set(r.rows.map((x) => x.$id));
}

export async function registerDocuments(app) {
  const em = getEmulator();
  const staff=a=>['admin','superadmin','monitor'].includes(a.role);
  async function ownFile(actor,create) {
    return em.writeTransaction(async()=>{
      const doc=await create();
      await em.sql('UPDATE app._files SET owner_id=$3 WHERE bucket=$1 AND id=$2',[doc.bucketId,doc.$id,actor.$id]);
      return doc;
    });
  }
  async function readableFile(req) {
    const {b,id}=req.params;
    return readableMedia(em,await actorOf(req),b,id);
  }
  const dbGuard = (req, reply) => { if (req.params.db !== DB) { err(reply, 404, 'database_not_found', 'Database not found'); return false; } return true; };

  app.get('/v1/databases/:db/collections/:c/documents', async (req, reply) => {
    if (!dbGuard(req, reply)) return;
    try {
      const actor = await actorOf(req), c = req.params.c;
      const queries = Object.entries(req.query || {}).filter(([k]) => /^queries(\[\d*\])?$/.test(k)).flatMap(([, v]) => [].concat(v));
      const decision = rule(c).read ? rule(c).read(actor, { queries }) : (() => { throw new Denied(); })();
      const nativeScope=readScope(c,actor,queries,em,decision),fedScope=federatedReadScope(c,actor,em);
      const scope=nativeScope&&fedScope?p=>`(${nativeScope(p)}) AND (${fedScope(p)})`:nativeScope||fedScope;
      const { docs, where, params } = await em.list(c, queries,{scope});
      const ctx = !scope&&decision.needsCustomerOrders ? { customerOrders: await customerOrderIds(actor, docs) } : {};
      const out = shape(docs,scope?{...decision,filter:undefined}:decision,actor,ctx);
      const filtered = out.length !== docs.length;
      // The count is a second query; skip it when the answer is already known or not meaningful:
      // a page smaller than the limit at offset 0 IS the whole result, and cursor pages (the app's chat
      // sync) never read the total.
      let limit = 25, offset = 0, cursor = false;
      for (const q of queries) { try { const j = JSON.parse(q); if (j.method === 'limit') limit = Number(j.values?.[0]); else if (j.method === 'offset') offset = Number(j.values?.[0]); else if (/^cursor/.test(j.method)) cursor = true; } catch { /* rejected by list() already */ } }
      const known = filtered || cursor || String(req.query.total) === 'false' || (offset === 0 && docs.length < limit);
      const total = known ? out.length : await em.count(c, where, params);
      return { total, documents: LABELLED_COLLECTIONS.has(c) ? await labelDeleted(out) : out };
    } catch (e) { return fail(reply, e, req); }
  });

  app.get('/v1/databases/:db/collections/:c/documents/:id', async (req, reply) => {
    if (!dbGuard(req, reply)) return;
    try {
      const actor = await actorOf(req), c = req.params.c;
      const decision = check('read', c, actor, { queries: [] });
      const doc = await em.get(c, req.params.id);
      const ctx = decision.needsCustomerOrders ? { customerOrders: await customerOrderIds(actor, [doc]) } : {};
      const out = shape([doc], decision, actor, ctx)[0];
      if (!out) return err(reply, 404, 'document_not_found', 'Document with the requested ID could not be found.');
      return LABELLED_COLLECTIONS.has(c) ? await labelDeleted(out) : out;
    } catch (e) { return fail(reply, e, req); }
  });

  app.post('/v1/databases/:db/collections/:c/documents', async (req, reply) => {
    if (!dbGuard(req, reply)) return;
    try {
      const actor = await actorOf(req), c = req.params.c, data = req.body?.data ?? {};
      if (typeof data !== 'object' || Array.isArray(data)) return err(reply, 400, 'document_invalid_structure', 'Invalid data');
      check('create', c, actor, data, req.body?.documentId);
      if(c==='ChatMessage')await publicChatGuard(actor,data);
      await verifyMediaReferences(em,actor,data);
      if(c==='ChatMessage') {
        const isStaffActor = ['admin','superadmin','monitor'].includes(actor.role);
        if(data.chatCategory==='private_messages' && !isStaffActor && !(await customerOrderIds(actor,[data])).has(String(data.channelId))) throw new Denied();
        if(data.chatCategory==='support_chats' && data.channelId!==actor.phone && !isStaffActor) throw new Denied();
        data.senderId=actor.userId; data.senderPhone=actor.phone; data.senderRole=actor.role; data.senderName=actor.name||'';
      }
      return reply.code(201).send(await em.create(c, req.body?.documentId, fixClock(c, data)));
    } catch (e) { return fail(reply, e, req); }
  });

  app.patch('/v1/databases/:db/collections/:c/documents/:id', async (req, reply) => {
    if (!dbGuard(req, reply)) return;
    try {
      const actor = await actorOf(req), c = req.params.c, data = req.body?.data ?? {};
      if (typeof data !== 'object' || Array.isArray(data)) return err(reply, 400, 'document_invalid_structure', 'Invalid data');
      if (!rule(c).update) throw new Denied();
      const before = await em.get(c, req.params.id);
      check('update', c, actor, before, data);
      if(c==='ChatMessage')await publicChatMutationGuard(actor,before,data);
      await verifyMediaReferences(em,actor,data);
      return await em.update(c, req.params.id, fixClock(c, data));
    } catch (e) { return fail(reply, e, req); }
  });

  app.delete('/v1/databases/:db/collections/:c/documents/:id', async (req, reply) => {
    if (!dbGuard(req, reply)) return;
    try {
      const actor = await actorOf(req), c = req.params.c;
      if (!rule(c).delete) throw new Denied();
      const before = await em.get(c, req.params.id);
      check('delete', c, actor, before);
      if(c==='ChatMessage')await publicChatMutationGuard(actor,before,null);
      await em.delete(c, req.params.id);
      return reply.code(204).send();
    } catch (e) { return fail(reply, e, req); }
  });

  // ----------------------------------------------------------------- storage
  app.addContentTypeParser('multipart/form-data', { parseAs: 'buffer', bodyLimit: MAX_FILE + 1024 * 1024 }, (req, body, done) => done(null, body));
  const bucketOk = (req, reply) => { if (!em.buckets.has(req.params.b)) { err(reply, 404, 'storage_bucket_not_found', 'Storage bucket with the requested ID could not be found.'); return false; } return true; };

  app.post('/v1/storage/buckets/:b/files', { bodyLimit: MAX_FILE + 1024 * 1024 }, async (req, reply) => {
    if (!bucketOk(req, reply)) return;
    try {
      const actor = await actorOf(req);
      if(actor.kind==='anon')throw new Denied('Sign in before uploading media.');
      if(req.params.b==='AppGuideUsageImageV1' && !staff(actor))throw new Denied();
      if (actor === ANON || actor.kind === 'anon') {
        // Anonymous customer orders upload a voice note before any login (CustomerAnonymousOrderAudioUploader).
        const now = Date.now(), list = (anonUploads.get(req.ip) || []).filter((t) => now - t < 3600_000);
        if (list.length >= ANON_UPLOADS_PER_HOUR) return err(reply, 429, 'general_rate_limit_exceeded', 'Rate limit for the current endpoint has been exceeded.');
        list.push(now); anonUploads.set(req.ip, list);
        if (anonUploads.size > 10_000) anonUploads.delete(anonUploads.keys().next().value);
      }
      const form = await new Request('http://local/', { method: 'POST', headers: { 'content-type': req.headers['content-type'] }, body: req.body }).formData();
      const file = form.get('file');
      if (!file || typeof file.arrayBuffer !== 'function') return err(reply, 400, 'storage_file_empty', 'Empty file passed to the endpoint.');
      // Android often sends a recorded .m4a / .aac without a content type (application/octet-stream): take the
      // type from the file name, so voice notes upload (and later play) as audio. (Before: "File extension not allowed".)
      const guessed = /^(audio|image)\//.test(file.type || '') ? '' : mimeFromName(file.name);
      if (guessed) form.set('file', new File([await file.arrayBuffer()], file.name, { type: guessed }));
      const fileType = guessed || file.type || 'application/octet-stream';
      if(!MEDIA_TYPES.has(fileType))return err(reply,400,'storage_file_type_unsupported','Unsupported media type');
      if(file.size>MAX_FILE || (req.params.b==='AppGuideUsageImageV1' && (file.size>430080 || fileType!=='image/jpeg')))
        return err(reply,413,'storage_file_too_large','Bucket upload limit exceeded');
      const quota=await pool.query("SELECT coalesce(sum(size),0) n FROM app._files WHERE owner_id=$1 AND created_at>now()-interval '1 day'",[actor.$id]);
      if(Number(quota.rows[0].n)+file.size>200_000_000)return err(reply,429,'storage_quota_exceeded','Daily upload quota exceeded');
      if (actor.kind === 'anon' && !/^(audio|image)\//.test(guessed || file.type || '')) return err(reply, 400, 'storage_file_type_unsupported', 'File extension not allowed');
      const range = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(String(req.headers['content-range'] || ''));
      if (!range) return reply.code(201).send(await ownFile(actor,()=>em.fileCreate(req.params.b, form)));
      // Chunked upload (SDK splits files > 5 MB): chunks are appended in order; the last one creates the file.
      const [start, end, total] = range.slice(1).map(Number);
      if (total > MAX_FILE || end < start || end >= total) return err(reply, 400, 'storage_invalid_content_range', 'Invalid content range');
      const id = String(req.headers['x-appwrite-id'] || form.get('fileId') || '');
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(id)) return err(reply, 400, 'storage_invalid_file_id', 'Invalid file id');
      const dir = path.join(em.storageDir, '.partial'); await fs.mkdir(dir, { recursive: true });
      const part = path.join(dir, `${req.params.b}__${Buffer.from(actor.$id).toString('hex')}__${id}`);
      const buf = Buffer.from(await file.arrayBuffer());
      if(buf.length!==end-start+1 || (req.params.b==='AppGuideUsageImageV1' && total>430080))return err(reply,400,'storage_invalid_content_range','Chunk length mismatch');
      if (start === 0) await fs.writeFile(part, buf);
      else {
        const have = await fs.stat(part).then((x) => x.size, () => -1);
        if (have !== start) return err(reply, 400, 'storage_invalid_content_range', 'Chunk out of order');
        await fs.appendFile(part, buf);
      }
      if (end + 1 < total) {
        const now = new Date().toISOString().replace('Z', '+00:00');
        return reply.code(201).send({ $id: id, bucketId: req.params.b, $createdAt: now, $updatedAt: now, $permissions: [], name: file.name || id,
          signature: '', mimeType: fileType, sizeOriginal: total, chunksTotal: Math.ceil(total / buf.length), chunksUploaded: Math.ceil((end + 1) / buf.length) });
      }
      const whole = new FormData();
      whole.append('fileId', id);
      whole.append('file', new Blob([await fs.readFile(part)], { type: fileType }), file.name || id);
      const doc = await ownFile(actor,()=>em.fileCreate(req.params.b, whole));
      await fs.rm(part, { force: true });
      return reply.code(201).send(doc);
    } catch (e) { return fail(reply, e, req); }
  });

  app.get('/v1/storage/buckets/:b/files/:id', async (req, reply) => {
    if (!bucketOk(req, reply)) return;
    try { return em.fileDoc(await readableFile(req)); } catch (e) { return fail(reply, e, req); }
  });
  for (const kind of ['view', 'download']) {
    app.get(`/v1/storage/buckets/:b/files/:id/${kind}`, async (req, reply) => {
      if (!bucketOk(req, reply)) return;
      try {
        await readableFile(req);
        const { meta, bytes } = await em.fileBytes(req.params.b, req.params.id);
        reply.header('content-type', meta.mime || 'application/octet-stream');
        reply.header('cache-control', req.params.b==='AppGuideUsageImageV1'?'public, max-age=86400':'private, no-store');
        reply.header('x-content-type-options','nosniff');
        reply.header('etag', `"${meta.sha256}"`);
        if (kind === 'download') reply.header('content-disposition', `attachment; filename="${String(meta.name).replace(/[^\w.-]/g, '_')}"`);
        return reply.send(bytes);
      } catch (e) { return fail(reply, e, req); }
    });
  }
  app.delete('/v1/storage/buckets/:b/files/:id', async (req, reply) => {
    if (!bucketOk(req, reply)) return;
    try {
      const actor = await actorOf(req);
      const file=await em.fileGet(req.params.b,req.params.id);
      if (actor.kind==='anon' || (!staff(actor) && file.owner_id!==actor.$id)) throw new Denied();
      await em.fileDelete(req.params.b, req.params.id);
      return reply.code(204).send();
    } catch (e) { return fail(reply, e, req); }
  });
}
