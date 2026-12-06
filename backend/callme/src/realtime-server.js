// Realtime in its own process: the GPS fanout (every driver's location to every driver's map, ~13k
// frames/s at 500 drivers) must never slow down the HTTP API. Caddy sends /v1/realtime here.
import Fastify from 'fastify';
import websocket from '@fastify/websocket';
import { config } from './config.js';
import { pool } from './db.js';
import { initFunctions } from './compat/functions.js';
import { registerRealtime, realtimeStats } from './public/realtime.js';
import { snapshot as metricsSnapshot, reset as metricsReset, processStats, cpuProfile } from './metrics.js';
import {publicApiAllowed} from './api-access.js';

process.on('unhandledRejection', (e) => {console.error('unhandledRejection',e?.message);process.exit(1);});
process.on('uncaughtException', (e) => {console.error('uncaughtException',e?.message);process.exit(1);});
await initFunctions();
const app = Fastify({ logger: { level: config.logLevel }, trustProxy: true });
app.addHook('onRequest',async(req,reply)=>{
  if(req.url.startsWith('/v1/') && !await publicApiAllowed(req.headers))
    return reply.code(503).send({ok:false,code:'API_NOT_OPEN'});
});
await app.register(websocket, { options: { maxPayload: 64 * 1024 } });
await registerRealtime(app);
app.get('/healthz', async () => { await pool.query('SELECT 1'); return { ok: true, realtime: realtimeStats() }; });
app.get('/internal/profile', async (req) => ({ top: await cpuProfile(Number(req.query.seconds || 20)) }));
app.post('/internal/metrics/reset', async () => { metricsReset(); return { ok: true }; });
app.get('/internal/metrics', async () => ({ ...metricsSnapshot(), process: processStats(pool), realtime: realtimeStats() }));
await app.listen({ port: Number(process.env.PORT || 8081), host: config.host });
for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, async () => { await app.close(); await pool.end(); process.exit(0); });
