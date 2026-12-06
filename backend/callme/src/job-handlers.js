// Job kinds and worker duties of the Call Me worker (see jobs.js and worker.js).
import {runEventJob} from './compat/functions.js';
export const JOB_HANDLERS = { fn_event: runEventJob };
export const WORKER_PROFILE = {
  periodic: [{
    // Offers of resolved orders (see native/dispatch-retention.js); every 5 minutes, bounded batches.
    name: 'dispatch offer retention', everyMs: 300_000, firstMs: 30_000,
    run: async ({pool}) => {
      const {pruneDispatchOffers} = await import('./native/dispatch-retention.js');
      const r = await pruneDispatchOffers(pool);
      if (r.resolvedOffersDeleted || r.orphanOffersDeleted) console.log('dispatch offer retention', JSON.stringify(r));
    },
  }, {
    // Scheduled-order T-30 / T-20 reminder watchdog (one job per minute via dedupe_key, same as Mingalarpar).
    name: 'order alerts cron', everyMs: 30_000, firstMs: 0,
    run: async ({pool, wake}) => {
      const minute = Math.floor(Date.now() / 60_000);
      await pool.query(
        `INSERT INTO jobs(kind,payload,dedupe_key) VALUES('fn_event',$1,$2) ON CONFLICT(dedupe_key) DO NOTHING`,
        [{fn: 'callmetaxi-order-alerts-v1', doc: {}}, `cron:callmetaxi-order-alerts-v1:${minute}`],
      );
      wake();
    },
  }],
  // Hourly business-ops maintenance, as Appwrite's scheduled trigger did ("0 * * * *"): deletes expired/revoked
  // sessions, old order-id reservations, old push states and resolved dispatch claims/offers. Deletes only.
  hourly: async ({log}) => {
    const {runFunction} = await import('./compat/functions.js');
    const r = await runFunction('callmetaxi-v39-business-ops-v1', {headers: {'x-appwrite-trigger': 'schedule'}, log});
    return {status: r.status, body: r.body};
  },
};
