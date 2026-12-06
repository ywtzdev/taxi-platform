// Job kinds and worker duties of the Mingalarpar worker (see jobs.js and worker.js): captured-function
// events plus native Customer dispatch.
import {runEventJob} from './compat/functions.js';
export const JOB_HANDLERS = {
  fn_event: runEventJob,
  customer_dispatch: async ({orderId}) => {
    const {runNative} = await import('./compat/functions.js');
    const {dispatchStep} = await import('./customer/dispatch.js');
    await runNative((ctx) => dispatchStep(ctx, orderId), {isolation: 'READ COMMITTED'});
  },
  customer_offer_push: async (payload) => {
    const {deliverCustomerDispatchPush} = await import('./compat/functions.js');
    await deliverCustomerDispatchPush(payload);
  },
};
export const WORKER_PROFILE = {
  startup: async () => {
    const {runNative} = await import('./compat/functions.js');
    const {recoverCustomerDispatch} = await import('./customer/dispatch.js');
    await runNative(recoverCustomerDispatch, {isolation: 'READ COMMITTED'});
  },
  periodic: [{
    // Watchdog functions Appwrite ran on a schedule; one job per function per minute (dedupe_key).
    name: 'recovery cron', everyMs: 30_000, firstMs: 0,
    run: async ({pool, wake}) => {
      const minute = Math.floor(Date.now() / 60_000);
      for (const fn of ['callmetaxi-order-alerts-v1', 'mingalarpar-expiry-watchdog-v2']) {
        await pool.query(`INSERT INTO jobs(kind,payload,dedupe_key) VALUES('fn_event',$1,$2) ON CONFLICT(dedupe_key) DO NOTHING`,
          [{fn, doc: {}}, `cron:${fn}:${minute}`]);
      }
      wake();
    },
  }],
  // Hourly retention, native (src/native/maintenance.js). Mingalarpar's captured business-ops has no Appwrite
  // "schedule" branch. Deletes only: expired/revoked sessions, old bound order-id reservations, old push states.
  hourly: async ({log}) => {
    const {runNative} = await import('./compat/functions.js');
    const {scheduledMaintenance} = await import('./native/maintenance.js');
    const r = await scheduledMaintenance(runNative, {log});
    return {status: r.ok ? 200 : 500, body: r};
  },
};
