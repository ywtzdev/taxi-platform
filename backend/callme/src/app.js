import Fastify from 'fastify';
import { labelDeleted } from './native/deleted-labels.js';
import {sdkErrorEnvelope} from './public/errors.js';
import crypto from 'node:crypto';
import { config } from './config.js';
import { pool } from './db.js';
import { initFunctions, runFunction, FUNCTIONS, functionStats } from './compat/functions.js';
import { record, snapshot as metricsSnapshot, reset as metricsReset, processStats, cpuProfile } from './metrics.js';
import websocket from '@fastify/websocket';
import { registerDocuments } from './public/documents.js';
import { registerRealtime, realtimeStats } from './public/realtime.js';
import { registerConsole } from './console/index.js';
import { tokenFrom, sessionCookie, forgetToken,actorFor } from './public/session.js';
import {registerFederation} from './federation/runtime.js';
import {registerGeo} from './geo/client.js';
import {notificationStats} from './notifications.js';
import {registerPublicGate,parseFunctionBody,gateKind,reserveGate,refundSuccessfulLogin,gateError,gateEnabled} from './public/auth-gate.js';

// Functions the app may call over HTTP (event-triggered ones are internal only).
const PUBLIC_FUNCTIONS = new Set(Object.entries(FUNCTIONS).filter(([, d]) => d.mode === 'request').map(([id]) => id));
const iso = () => new Date().toISOString().replace('Z', '+00:00');

export async function buildApp({ logger = { level: config.logLevel } } = {}) {
  await initFunctions();
  const app = Fastify({ logger, bodyLimit: 8 * 1024 * 1024, trustProxy: true });
  await registerGeo(app);
  app.addHook('onSend',async(req,reply,payload)=>sdkErrorEnvelope(req.url,reply.statusCode,payload));
  // The Appwrite SDK may send content-type: application/json with an empty body (e.g. DELETE).
  app.removeContentTypeParser('application/json');
  app.addContentTypeParser('application/json', { parseAs: 'string' }, (req, body, done) => {
    if (!body || !body.trim()) return done(null, {});
    try { done(null, JSON.parse(body)); } catch (e) { e.statusCode = 400; done(e); }
  });

  // The public API (documents/storage/realtime) knows the caller from the business-ops session token.
  // Keep the SDK's cookie in step with the session the app is using (the SDK stores and resends cookies).
  const syncCookie = (req, reply, functionId, body, r) => {
    if (functionId !== 'callmetaxi-v39-business-ops-v1' || !body || typeof body !== 'object' || r.status >= 400 || r.body?.ok !== true) return;
    const action = String(body.action || '').toUpperCase(), current = tokenFrom({ cookie: req.headers.cookie });
    if (action === 'LOGOUT_SESSION') { forgetToken(body.sessionToken); forgetToken(current); reply.header('set-cookie', sessionCookie('', { clear: true })); return; }
    const token = typeof r.body.result?.sessionToken === 'string' ? r.body.result.sessionToken : typeof body.sessionToken === 'string' ? body.sessionToken : '';
    if (token && token !== current) reply.header('set-cookie', sessionCookie(token));
  };

  const execute = async (functionId, rawBody, req, reply) => {
    const body=parseFunctionBody(rawBody),kind=gateKind(functionId,body);
    let ticket=null;
    if(kind&&gateEnabled()){
      try{ticket=await reserveGate(pool,{kind,phone:body.phone,ip:req.ip});}
      catch(error){
        const result=gateError(error);
        if(error.retryAfterSeconds)reply.header('Retry-After',String(error.retryAfterSeconds));
        return {...result,parsedBody:body};
      }
    }
    const started = performance.now();
    const r = await runFunction(functionId, { body, log: (m) => req.log.warn(String(m).slice(0, 2000)) });
    if (functionId === 'callmetaxi-v39-business-ops-v1' && r?.body && typeof r.body === 'object') r.body = await labelDeleted(r.body);
    // DEVICE_MISMATCH is only thrown AFTER __verifyProof() verified the passcode.
    // Refund the per-phone login budget so a kicked-out old device polling in the
    // background can never lock out the active phone with 429 AUTH_RATE_LIMITED.
    const verifiedProof = (r.status < 400 && r.body?.ok === true) ||
      (r.status === 409 && r.body?.code === 'DEVICE_MISMATCH');
    if(ticket && verifiedProof) await refundSuccessfulLogin(pool,ticket)
      .catch(()=>req.log.warn('Authentication budget refund failed'));
    record(`${functionId.replace('callmetaxi-', '').replace(/-v\d+$/, '')}:${String(body?.action || 'SETTLE')}`, performance.now() - started, r.status < 500);
    return Object.assign(r, { parsedBody: body });
  };

  // Appwrite-compatible: the Android SDK's functions.createExecution() works unchanged against this.
  app.post('/v1/functions/:functionId/executions', async (req, reply) => {
    const { functionId } = req.params;
    if (!PUBLIC_FUNCTIONS.has(functionId)) return reply.code(404).send({ message: 'Function with the requested ID could not be found.', code: 404, type: 'function_not_found' });
    const t0 = Date.now();
    const r = await execute(functionId, req.body?.body ?? '{}', req, reply);
    syncCookie(req, reply, functionId, r.parsedBody, r);
    const now = iso();
    return reply.code(201).send({
      $id: crypto.randomBytes(10).toString('hex'), $createdAt: now, $updatedAt: now, $permissions: [],
      functionId, deploymentId: 'callme-core', trigger: 'http', status: 'completed',
      requestMethod: req.body?.method || 'POST', requestPath: req.body?.path || '/', requestHeaders: [],
      responseStatusCode: r.status, responseBody: typeof r.body === 'string' ? r.body : JSON.stringify(r.body),
      responseHeaders: [], logs: '', errors: '', duration: (Date.now() - t0) / 1000, scheduledAt: null,
    });
  });

  // Plain JSON variant for new client code: POST the function body, get the function's response.
  app.post('/v1/fn/:functionId', async (req, reply) => {
    const { functionId } = req.params;
    if (!PUBLIC_FUNCTIONS.has(functionId)) return reply.code(404).send({ ok: false, code: 'FUNCTION_NOT_FOUND' });
    const r = await execute(functionId, req.body ?? {}, req, reply);
    syncCookie(req, reply, functionId, r.parsedBody, r);
    return reply.code(r.status).send(r.body);
  });

  // The main Appwrite client sends X-Callme-Session; mirror it into the SDK cookie jar so the realtime socket
  // (which carries cookies but no custom headers) is authenticated as the same session.
  app.addHook('onSend', async (req, reply, payload) => {
    const header = String(req.headers['x-callme-session'] || '').trim();
    if (header && req.callmeActor && req.callmeActor.kind !== 'anon' && !reply.hasHeader('set-cookie')
        && tokenFrom({ cookie: req.headers.cookie }) !== header) reply.header('set-cookie', sessionCookie(header));
    return payload;
  });
  await app.register(websocket, { options: { maxPayload: 64 * 1024 } });
  registerPublicGate(app,pool);
  await registerRealtime(app);
  await registerDocuments(app);
  await registerFederation(app,{actorFor,tokenFrom});
  await registerConsole(app);

  app.get('/healthz', async () => { await pool.query('SELECT 1'); return { ok: true, functions: functionStats(), realtime: realtimeStats(), notifications:notificationStats() }; });
  // Internal only (Caddy forwards /v1/* and /healthz, never /internal/*).
  app.get('/internal/metrics', async () => ({ ...metricsSnapshot(), process: processStats(pool) }));
  app.get('/internal/profile', async (req) => ({ top: await cpuProfile(Number(req.query.seconds || 20)) }));
  // Per-route server time + bytes for the public API (documents/storage), the bulk of the app's traffic.
  app.addHook('onResponse', async (req, reply) => {
    const u = req.routeOptions?.url || '';
    if (!u.startsWith('/v1/databases') && !u.startsWith('/v1/storage')) return;
    const c = req.params?.c ? ' ' + req.params.c : '';
    record(`docs:${req.method}${c}${u.endsWith('/:id') ? '/:id' : ''}`, reply.elapsedTime, reply.statusCode < 500);
  });
  app.post('/internal/metrics/reset', async () => { metricsReset(); return { ok: true }; });
  return app;
}
