// API entry point. API_WORKERS=N (default 1) runs N processes sharing the port (Node cluster): the API is
// one event loop per process, and a single loop saturates around 60 requests/s. Every worker is stateless
// toward the others (sessions are revalidated per request, list caches are keyed by a database generation,
// rate limits and idempotency live in PostgreSQL).
import cluster from 'node:cluster';

const WORKERS = Math.max(1, Math.min(8, Number(process.env.API_WORKERS || 1) || 1));

if (WORKERS > 1 && cluster.isPrimary) {
  let stopping = false;
  for (let i = 0; i < WORKERS; i++) cluster.fork();
  cluster.on('exit', (worker, code, signal) => {
    if (stopping) return;
    console.error(`api worker ${worker.process.pid} exited (${signal || code}); starting a replacement`);
    setTimeout(() => cluster.fork(), 1000);
  });
  for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, () => {
    stopping = true;
    for (const w of Object.values(cluster.workers)) w.process.kill('SIGTERM');
    setTimeout(() => process.exit(0), 25_000).unref();
    cluster.on('exit', () => { if (!Object.keys(cluster.workers).length) process.exit(0); });
  });
} else {
  const { buildApp } = await import('./app.js');
  const { config } = await import('./config.js');
  const { pool } = await import('./db.js');
  // Fatal process state is recovered by the supervisor (cluster primary or container restart).
  process.on('unhandledRejection', (e) => { console.error('unhandledRejection', e?.message); process.exit(1); });
  process.on('uncaughtException', (e) => { console.error('uncaughtException', e?.message); process.exit(1); });
  const app = await buildApp();
  await app.listen({ port: config.port, host: config.host });
  for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, async () => { await app.close(); await pool.end(); process.exit(0); });
}
