// DispatchOffer retention (CALLME_DISPATCH_OFFER_RETENTION_V1).
//
// A GLOBAL order writes one offer row per eligible driver (1,200+ on Call Me). The captured push-events
// cleanup deletes at most 100 of them when the order resolves, and the hourly maintenance only 100 per hour,
// so offers of finished orders piled up (31,070 rows for 34 closed orders on 2026-11-15).
//
// An offer is only meaningful while its order is open. This prunes offers whose order has been resolved
// (accepted/cancelled/completed/frozen/...) for at least MIN_AGE, and offers whose order no longer exists,
// in bounded batches. Order, claim, trip and money rows are never touched. Runs on the worker's own
// connection (application_name callme-core*), so the external-edit realtime trigger stays quiet.
export const OPEN_STATUSES = ['', 'pending', 'available', 'active', 'new'];
export const RETENTION = Object.freeze({ batch: 2000, maxBatchesPerRun: 10, minAgeMinutes: 10, orphanAgeHours: 24 });

export async function pruneDispatchOffers(db, { batch = RETENTION.batch, maxBatches = RETENTION.maxBatchesPerRun,
  minAgeMinutes = RETENTION.minAgeMinutes, orphanAgeHours = RETENTION.orphanAgeHours } = {}) {
  let resolved = 0, orphaned = 0;
  for (let i = 0; i < maxBatches; i++) {
    const r = await db.query(`
      WITH victims AS (
        SELECT o."$id" FROM app."DispatchOffer" o JOIN app."RideOrder" r ON r."$id" = o."orderId"
        WHERE (r."iceOrder" IS TRUE OR lower(coalesce(r.status, '')) <> ALL($1::text[]))
          AND r."$updatedAt" < now() - make_interval(mins => $2)
        LIMIT $3 FOR UPDATE OF o SKIP LOCKED)
      DELETE FROM app."DispatchOffer" d USING victims v WHERE d."$id" = v."$id"`, [OPEN_STATUSES, minAgeMinutes, batch]);
    resolved += r.rowCount;
    if (r.rowCount < batch) break;
  }
  for (let i = 0; i < maxBatches; i++) {
    const r = await db.query(`
      WITH victims AS (
        SELECT o."$id" FROM app."DispatchOffer" o
        WHERE o."$createdAt" < now() - make_interval(hours => $1)
          AND NOT EXISTS (SELECT 1 FROM app."RideOrder" r WHERE r."$id" = o."orderId")
        LIMIT $2 FOR UPDATE OF o SKIP LOCKED)
      DELETE FROM app."DispatchOffer" d USING victims v WHERE d."$id" = v."$id"`, [orphanAgeHours, batch]);
    orphaned += r.rowCount;
    if (r.rowCount < batch) break;
  }
  return { resolvedOffersDeleted: resolved, orphanOffersDeleted: orphaned };
}
