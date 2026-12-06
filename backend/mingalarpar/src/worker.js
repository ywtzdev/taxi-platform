// Worker: executes Appwrite-style database events (push-events, order-alerts) from the job queue.
// Wakes instantly on NOTIFY jobs; several loops run in parallel because event handlers may sleep
// for a dispatch window (up to ~15 s) before their next step.
import pg from 'pg';
import { config } from './config.js';
import { pool } from './db.js';
import { runOneJob, maintenance, workerId } from './jobs.js';
process.on('unhandledRejection', (e) => {console.error('unhandledRejection',e?.message);process.exit(1);});
// The original event functions run timers; one throwing inside a timer must not stop every other job
// The process exits so Docker restarts it; abandoned leases are recovered.
process.on('uncaughtException', (e) => {console.error('uncaughtException',e?.message);process.exit(1);});
import { initFunctions, runFunction } from './compat/functions.js';
import {startFederationWorker} from './federation/runtime.js';
import { registerPrivateEscalationHook } from './native/private-chat-admin.js';
// What differs per company (startup recovery, periodic tasks, hourly maintenance) lives in job-handlers.js.
import {WORKER_PROFILE} from './job-handlers.js';

// Dispatch jobs wait inside the job between waves (5 s, 30 s staff window, per-driver offer windows) without
// CPU or a database connection; 12 slots ran out with 50 orders at once and every job queued ~30 s.
const CONCURRENCY = Number(process.env.WORKER_CONCURRENCY || 48);
// Idle loops sleep until a NOTIFY (every enqueue sends one) wakes them all. As a safety net (a NOTIFY lost
// while the listener reconnects) ONE idle loop looks at the queue every WORKER_POLL_MS. Before v0.7.1 every
// idle loop polled 4 times a second: 12 loops = 48 empty database transactions per second, all day.
const wakers = new Set();
let stopping = false;
// Cascade wake: wake up to `n` idle loops on NOTIFY instead of all 48 at once (avoids thundering-herd
// empty UPDATE jobs storms); each loop that claims a job immediately wakes one more loop for bursts.
const wakeMany = (n = 2) => {
  for (let i = 0; i < n; i++) {
    const f = wakers.values().next().value;
    if (!f) break;
    wakers.delete(f);
    f();
  }
};
const wake = () => wakeMany(2);
const wakeAll = () => { const w = [...wakers]; wakers.clear(); w.forEach((f) => f()); };

async function loop() {
  while (!stopping) {
    const worked = await runOneJob(() => wakeMany(1)).catch((e) => { console.error('job failed', e.message); return false; });
    if (!worked) {
      await new Promise((r) => { wakers.add(r); });
    }
  }
}

await initFunctions();
registerPrivateEscalationHook(pool);
await WORKER_PROFILE.startup?.();
const stopFederation=startFederationWorker();
// Load the event functions now (Firebase sign-in for push, code warm-up) instead of on the first order.
await runFunction('callmetaxi-push-events-v2', { body: { healthCheck: true } }).catch((e) => console.error('push warm-up', e.message));
let listener = null;
async function listen() {
  const c = new pg.Client({ connectionString: config.databaseUrl });
  c.on('notification', wake);
  c.on('error', (e) => {           // connection lost: reconnect; the poll loop keeps working meanwhile
    console.error('jobs listener lost:', e.message);
    if (listener === c) listener = null;
    if (!stopping) setTimeout(() => listen().catch((err) => console.error('jobs listener reconnect failed:', err.message)), 2000);
  });
  await c.connect();
  await c.query('LISTEN jobs');
  listener = c;
}
await listen();
console.log(`worker started (${CONCURRENCY} loops)`);
if (process.env.WORKER_MEM_DEBUG) setInterval(() => console.log(`mem heap=${(process.memoryUsage().heapUsed / 1048576).toFixed(1)}MB waiters=${wakers.size}`), 5000).unref();
const loops = Array.from({ length: CONCURRENCY }, loop);
const beat=()=>pool.query('INSERT INTO worker_heartbeat VALUES($1,now()) ON CONFLICT(worker_id) DO UPDATE SET updated_at=now()',[workerId]);
await beat();
const heartbeat=setInterval(()=>beat().catch(()=>console.error('worker heartbeat failed')),10000);
const safetyPoll = setInterval(() => { const w = wakers.values().next().value; if (w) { wakers.delete(w); w(); } }, config.workerPollMs);
const housekeeping = setInterval(() => maintenance().catch((e) => console.error('maintenance', e.message)), 3600_000);
const periodic = [];
for (const task of WORKER_PROFILE.periodic || []) {
  const tick = () => task.run({ pool, wake }).catch((e) => console.error(task.name, e.message));
  periodic.push(setInterval(tick, task.everyMs));
  if (task.firstMs === 0) await tick();
  else if (task.firstMs) setTimeout(tick, task.firstMs).unref();
}
async function scheduled() {
  const r = await WORKER_PROFILE.hourly({ log: (m) => console.error('schedule:', String(m).slice(0, 300)) });
  console.log('hourly maintenance', r.status, JSON.stringify(r.body).slice(0, 400));
}
let hourly = null;
const toNextHour = 3600_000 - (Date.now() % 3600_000) + 5_000;
const firstRun = setTimeout(() => { scheduled().catch((e) => console.error('hourly maintenance', e.message)); hourly = setInterval(() => scheduled().catch((e) => console.error('hourly maintenance', e.message)), 3600_000); }, toNextHour);
for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, async () => { stopping = true;stopFederation(); clearInterval(heartbeat); periodic.forEach(clearInterval); clearInterval(safetyPoll); clearInterval(housekeeping); clearTimeout(firstRun); clearInterval(hourly); wakeAll(); await Promise.all(loops); await listener?.end().catch(() => {}); await pool.end(); process.exit(0); });
