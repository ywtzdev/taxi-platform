// Mingalarpar hourly retention (MINGALARPAR_NATIVE_HOURLY_RETENTION_V1).
//
// The captured Mingalarpar business-ops function has no Appwrite "schedule" branch (Call Me's has
// finalFreezeScheduledMaintenance), so calling it with x-appwrite-trigger: schedule fails every hour with
// VALIDATION_ERROR "action is invalid". This native module does the same delete-only pruning, with the
// same retention windows and batch size as Call Me, without editing legacy/.
//
// Deletes only, never money / orders / trips / accounts:
//   * LegacySessionV2 already expired            (actorFromSession already rejects them)
//   * LegacySessionV2 revoked more than 24 h ago
//   * OrderIdV2Reservation older than 30 days that is already bound to an order or trip
//   * PushDeliveryState older than 14 days
//   * DispatchOffer rows whose order has been resolved (accepted/cancelled/completed/frozen) for 10+ minutes
//     (the captured push-events cleanup removes at most 100 per order; an offer means nothing once the order
//     is closed). DispatchClaim rows are kept.
export const RETENTION = Object.freeze({
  batch: 50,
  revokedGraceMs: 24 * 60 * 60 * 1000,
  reservationMs: 30 * 24 * 60 * 60 * 1000,
  pushStateMs: 14 * 24 * 60 * 60 * 1000,
  offerBatch: 500,
  offerMinAgeMs: 10 * 60 * 1000,
});

// Each step locks the rows it selects (SKIP LOCKED) so a concurrent login/logout is never blocked and a
// selected row cannot disappear before its delete.
export const STEPS = Object.freeze([
  { key: 'expiredSessionsDeleted', collection: 'LegacySessionV2',
    sql: `SELECT "$id" FROM app."LegacySessionV2" WHERE "expiresAt" > 0 AND "expiresAt" < $1
          ORDER BY "expiresAt" LIMIT $2 FOR UPDATE SKIP LOCKED`,
    cutoff: (now) => now },
  { key: 'revokedSessionsDeleted', collection: 'LegacySessionV2',
    sql: `SELECT "$id" FROM app."LegacySessionV2" WHERE revoked IS TRUE AND "$updatedAt" < to_timestamp($1::double precision / 1000)
          ORDER BY "$updatedAt" LIMIT $2 FOR UPDATE SKIP LOCKED`,
    cutoff: (now) => now - RETENTION.revokedGraceMs },
  { key: 'oldReservationsDeleted', collection: 'OrderIdV2Reservation',
    sql: `SELECT "$id" FROM app."OrderIdV2Reservation" WHERE "createdAt" < $1
          AND (btrim(coalesce("orderDocumentId", '')) <> '' OR btrim(coalesce("tripDocumentId", '')) <> '')
          ORDER BY "createdAt" LIMIT $2 FOR UPDATE SKIP LOCKED`,
    cutoff: (now) => now - RETENTION.reservationMs },
  { key: 'oldPushStatesDeleted', collection: 'PushDeliveryState',
    sql: `SELECT "$id" FROM app."PushDeliveryState" WHERE "updatedAt" < $1
          ORDER BY "updatedAt" LIMIT $2 FOR UPDATE SKIP LOCKED`,
    cutoff: (now) => now - RETENTION.pushStateMs },
  { key: 'resolvedOffersDeleted', collection: 'DispatchOffer', batch: RETENTION.offerBatch,
    sql: `SELECT o."$id" FROM app."DispatchOffer" o JOIN app."RideOrder" r ON r."$id" = o."orderId"
          WHERE (r."iceOrder" IS TRUE OR lower(coalesce(r.status, '')) NOT IN ('', 'pending', 'available', 'active', 'new'))
          AND r."$updatedAt" < to_timestamp($1::double precision / 1000)
          LIMIT $2 FOR UPDATE OF o SKIP LOCKED`,
    cutoff: (now) => now - RETENTION.offerMinAgeMs },
]);

/** One retention step inside the caller's transaction. Returns the number of rows deleted. */
export async function runStep(ctx, step, now = Date.now()) {
  if (!Number.isSafeInteger(now) || now <= 0) throw new Error('Maintenance clock is invalid');
  const { rows } = await ctx.client.query(step.sql, [step.cutoff(now), step.batch ?? RETENTION.batch]);
  for (const row of rows) await ctx.em.delete(step.collection, row.$id);
  return rows.length;
}

/**
 * Runs every step in its own transaction (runNative), so one failing step never blocks or rolls back
 * the others. A failed step is reported in `failed`, not thrown: the next hour simply retries it.
 */
export async function scheduledMaintenance(runNative, { now = Date.now(), log = () => {} } = {}) {
  const summary = { ok: true, service: 'mingalarpar-native-maintenance-v1', failed: [] };
  for (const step of STEPS) {
    try {
      summary[step.key] = await runNative((ctx) => runStep(ctx, step, now), { isolation: 'READ COMMITTED' });
    } catch (e) {
      summary[step.key] = 0;
      summary.failed.push(step.key);
      log(`maintenance ${step.key} skipped: ${String(e?.message || e).slice(0, 200)}`);
    }
  }
  if (summary.failed.length) summary.ok = false;
  return summary;
}
