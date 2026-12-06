// All configuration comes from the environment. Nothing secret lives in the repo.
import {assertPrimaryConfiguration} from './primary-config.js';
const env = process.env;
assertPrimaryConfiguration(env);
// Our own database connections say who they are: migration 008 announces only OTHER tools' edits (Adminer, psql).
env.PGAPPNAME ||= 'callme-core';
const int = (name, fallback) => {
  const v = Number(env[name] ?? fallback);
  if (!Number.isFinite(v)) throw new Error(`${name} must be a number`);
  return v;
};
export const config = Object.freeze({
  databaseUrl: env.DATABASE_URL,
  dbPoolSize: int('DB_POOL_SIZE', 20),
  port: int('PORT', 8080),
  host: env.HOST || '0.0.0.0',
  sessionTtlMs: int('SESSION_TTL_MS', 7 * 24 * 3600 * 1000),
  locationFlushMs: int('LOCATION_FLUSH_MS', 1000),
  liveTickMs: int('LIVE_TICK_MS', 2000),
  workerPollMs: int('WORKER_POLL_MS', 1000), // safety poll of ONE idle worker loop (NOTIFY wakes them at once)
  firebaseServiceAccountB64: env.FIREBASE_SERVICE_ACCOUNT_B64 || '',
  logLevel: env.LOG_LEVEL || 'info',
});
