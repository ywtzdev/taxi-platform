// Track driver-initiated order declines so Creator Repeat (RE_ALERT_ORDER)
// restores drivers who previously declined, while keeping drivers whom the
// Creator manually excluded at order creation excluded.

const text = (v) => (v === undefined || v === null ? '' : String(v)).trim();
const norm = (v) => text(v).toLowerCase();
const SEQUENTIAL_WAVES = new Set(['D1S', 'D2S', 'D3S', 'D4S']);

async function withOptionalTable(client, fn, fallback) {
  if (!client) return fallback;
  await client.query('SAVEPOINT order_declines_sp');
  try {
    const out = await fn();
    await client.query('RELEASE SAVEPOINT order_declines_sp');
    return out;
  } catch (err) {
    await client.query('ROLLBACK TO SAVEPOINT order_declines_sp');
    if (err?.code === '42P01') return fallback; // undefined_table before migration
    throw err;
  }
}

export async function recordDriverDecline({ client, orderId, actor }) {
  const id = text(orderId);
  if (!id || !client) return;
  const identities = [...new Set([text(actor?.phone), text(actor?.userId)].filter(Boolean))];
  if (!identities.length) return;
  const now = Date.now();
  await withOptionalTable(client, async () => {
    for (const identity of identities) {
      await client.query(
        `INSERT INTO order_driver_declines (order_id, identity, declined_at)
         VALUES ($1, $2, $3)
         ON CONFLICT (order_id, identity) DO UPDATE SET declined_at = EXCLUDED.declined_at`,
        [id, identity, now]
      );
    }
  }, null);
}

export async function restoreDeclinedDriversOnRepeat({ client, order, now = Date.now() }) {
  const orderId = text(order?.$id);
  const currentExcluded = Array.isArray(order?.excludedDriverIds)
    ? order.excludedDriverIds.map((v) => text(v)).filter(Boolean)
    : [];
  const toRestore = new Set();
  const offerUpdates = [];

  if (client && orderId) {
    const recorded = await withOptionalTable(client, async () => {
      const res = await client.query(
        `DELETE FROM order_driver_declines WHERE order_id = $1 RETURNING identity`,
        [orderId]
      );
      return res.rows.map((r) => norm(r.identity)).filter(Boolean);
    }, []);
    for (const id of recorded) toRestore.add(id);

    // Any driver who received a DispatchOffer for this order was NOT excluded by
    // the Creator at creation time (sd1SendWave skips excludedDriverIds when creating
    // offers). Restoring those identities handles pre-deploy declines as well as
    // sequential DISTANCE offers whose DispatchOffer status became DECLINED.
    const offersRes = await client.query(
      `SELECT o."$id" AS offer_id, o."userId" AS user_id, o.status AS offer_status,
              o.wave AS offer_wave, u.phone AS user_phone
         FROM app."DispatchOffer" o
         LEFT JOIN app."UserAccount" u ON u."userId" = o."userId"
        WHERE o."orderId" = $1`,
      [orderId]
    );
    const seenOfferIds = new Set();
    for (const row of offersRes.rows) {
      const uid = norm(row.user_id);
      const phone = norm(row.user_phone);
      if (uid) toRestore.add(uid);
      if (phone) toRestore.add(phone);
      const offerId = text(row.offer_id);
      const status = text(row.offer_status).toUpperCase();
      if (offerId && !seenOfferIds.has(offerId) && status === 'DECLINED') {
        seenOfferIds.add(offerId);
        offerUpdates.push({
          documentId: offerId,
          data: {
            status: 'OFFERED',
            wave: 'GLOBAL',
            offeredAt: now,
            acceptNotBefore: now,
            revealNotBefore: now,
          },
        });
      }
    }
  }

  const excludedDriverIds = currentExcluded.filter((entry) => !toRestore.has(norm(entry)));
  const currentWave = text(order?.dispatchWave).toUpperCase();
  const dispatchWave =
    Number(order?.dispatchRevision || 0) === 1 && SEQUENTIAL_WAVES.has(currentWave)
      ? 'GLOBAL'
      : '';

  return {
    excludedDriverIds,
    offerUpdates,
    dispatchWave,
    restoredCount: currentExcluded.length - excludedDriverIds.length,
  };
}
