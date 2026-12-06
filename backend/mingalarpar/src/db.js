import pg from 'pg';
import { config } from './config.js';

// bigint (int8) -> JS number. Safe: ids and Kyat amounts stay far below 2^53.
pg.types.setTypeParser(20, (v) => Number(v));

export const pool = new pg.Pool({ connectionString: config.databaseUrl, max: config.dbPoolSize });
// An idle connection dropped by the network/Postgres must not take the whole process down (pg emits 'error').
pool.on('error', (e) => console.error('db pool: idle connection lost (it is replaced automatically):', e.message));

export const query = (text, params) => pool.query(text, params);

/**
 * Runs fn inside one transaction. Retries serialization/deadlock failures, which
 * Postgres reports when two money/order operations truly collide.
 */
/**
 * NOTIFY inside a transaction makes Postgres hold ONE global lock from commit start until the
 * WAL fsync finishes, so every notifying commit in the whole server queues behind the slowest
 * disk flush. Events are therefore buffered and sent right AFTER COMMIT (realtime is a hint;
 * clients refetch on reconnect, so a crash between commit and notify only delays an update).
 */
export async function flushEvents(client) {
  const ev = client.callmeEvents;
  client.callmeEvents = null;
  if (!ev || !ev.length) return;
  try {
    await client.query('SELECT pg_notify(c, p) FROM unnest($1::text[], $2::text[]) WITH ORDINALITY AS t(c, p, i) ORDER BY i',
      [ev.map((e) => e[0]), ev.map((e) => e[1])]);
  } catch (e) { console.error('post-commit notify failed', e.message); }
}

export async function tx(fn, { retries = 3, durable = true } = {}) {
  for (let attempt = 0; ; attempt++) {
    const client = await pool.connect();
    try {
      await client.query('BEGIN');
      client.callmeEvents = [];
      // Non-durable = commit returns before the WAL fsync (<1 s window on a crash). Never used for money or order state.
      if (!durable) await client.query('SET LOCAL synchronous_commit TO OFF');
      const result = await fn(client);
      await client.query('COMMIT');
      await flushEvents(client);
      return result;
    } catch (error) {
      client.callmeEvents = null;
      await client.query('ROLLBACK').catch(() => {});
      if (attempt < retries && (error.code === '40001' || error.code === '40P01')) continue;
      throw error;
    } finally {
      client.release();
    }
  }
}

/** Publish a realtime event. Inside a transaction it is delivered only after COMMIT. */
export async function publish(client, channels, type, data = {}) {
  const payload = JSON.stringify({ c: channels, t: type, d: data });
  if (payload.length > 7900) throw new Error(`event ${type} too large for NOTIFY`);
  if (client.callmeEvents) client.callmeEvents.push(['rt', payload]);
  else await client.query('SELECT pg_notify($1, $2)', ['rt', payload]);
}

/** Enqueue a durable job (dispatch step, timeout ...). dedupeKey makes it idempotent. */
export async function enqueue(client, kind, payload, { runAt = new Date(), dedupeKey = null } = {}) {
  await client.query(
    `INSERT INTO jobs (kind, payload, run_at, dedupe_key) VALUES ($1, $2, $3, $4)
     ON CONFLICT (dedupe_key) DO NOTHING`,
    [kind, payload, runAt, dedupeKey]
  );
  if (runAt <= new Date()) { // wake the worker now
    if (client.callmeEvents) client.callmeEvents.push(['jobs', '']);
    else await client.query("SELECT pg_notify('jobs', '')");
  }
}

let settingsCache = null, settingsAt = 0;
export async function settings(client = pool) {
  if (settingsCache && Date.now() - settingsAt < 5000) return settingsCache;
  const { rows } = await client.query('SELECT data FROM app_settings');
  settingsCache = rows[0].data; settingsAt = Date.now();
  return settingsCache;
}
export function clearSettingsCache() { settingsCache = null; }
