import crypto from 'node:crypto';

export const ACTIVE_ORDER_GUARD_CUTOVER_ISO =
  process.env.SINGLE_ACTIVE_ORDER_CUTOVER_ISO || '2026-11-29T19:00:00Z';

// Safety cap matching manual cleanup retention so an ancient orphan cannot permanently brick a driver.
export const ACTIVE_ORDER_STALE_HOURS = 12;
export const ACTIVE_CLAIM_STALE_MINUTES = 15;

export const NON_SCHEDULED_BLOCKING_STATUSES = Object.freeze([
  'claimed',
  'accepted',
  'assigned',
  'active',
  'in_progress',
  'started',
  'driving',
  'arrived',
  'driver_arrived',
  'departed',
  'waiting',
]);

export const STARTED_SCHEDULED_STATUSES = Object.freeze([
  'in_progress',
  'started',
  'driving',
  'arrived',
  'driver_arrived',
  'departed',
  'waiting',
]);

export const MANUAL_ACTIVE_STATUSES = Object.freeze([
  'in_progress',
  'started',
  'driving',
  'accepted',
  'assigned',
  'active',
  'waiting',
]);

export const OPEN_CLAIM_ORDER_STATUSES = Object.freeze([
  'pending',
  ...NON_SCHEDULED_BLOCKING_STATUSES,
]);

export const ACTIVE_ORDER_BLOCK_MESSAGE =
  'လက်ရှိ Order မပြီးဆုံးသေးပါ.. ပြီးဆုံးမှ ကောက်ယူပေးပါ';

const text = (value) => (value == null ? '' : String(value).trim());
const lower = (value) => text(value).toLowerCase();

export function driverLockKeyOf(actor) {
  const accountId = text(actor?.$id);
  if (accountId) return `driver-accept:${accountId}`;
  const userId = text(actor?.userId);
  if (userId) return `driver-accept:uid:${userId}`;
  const phone = text(actor?.phone);
  return phone ? `driver-accept:phone:${phone}` : '';
}

/**
 * Resolves the pre-transaction advisory lock key for ACCEPT_ORDER from LegacySessionV2
 * so concurrent accepts by the same driver serialize BEFORE BEGIN REPEATABLE READ.
 */
export async function resolveDriverAcceptLockKey(queryFn, sessionToken) {
  const raw = text(sessionToken);
  if (!raw || typeof queryFn !== 'function') return '';
  const tokenHash = crypto.createHash('sha256').update(raw).digest('hex');
  const res = await queryFn(
    `SELECT "accountDocumentId"
       FROM app."LegacySessionV2"
      WHERE "tokenHash" = $1
        AND COALESCE(revoked, false) IS NOT TRUE
      LIMIT 1`,
    [tokenHash]
  );
  const accountId = text(res?.rows?.[0]?.accountDocumentId);
  return accountId ? `driver-accept:${accountId}` : '';
}

export function formatActiveOrderBlockMessage() {
  return ACTIVE_ORDER_BLOCK_MESSAGE;
}

const RIDE_ORDER_SQL = `
WITH matching_orders AS (
  SELECT r."$id",
         COALESCE(NULLIF(r."orderDisplayIdV2", ''), NULLIF(r."visibleOrderId", ''), r."$id") AS "displayId",
         r.status,
         r."isManualTrip",
         r."isScheduled",
         COALESCE(to_jsonb(r) ->> 'transferDirection', '') AS "transferDirection",
         r."acceptedById",
         r.timestamp,
         r."$createdAt",
         r."$updatedAt"
    FROM app."RideOrder" r
   WHERE NULLIF($2, '') IS NOT NULL
     AND r."acceptedById" = $2
     AND COALESCE(r."$createdAt", NOW()) >= $4::timestamptz
  UNION
  SELECT r."$id",
         COALESCE(NULLIF(r."orderDisplayIdV2", ''), NULLIF(r."visibleOrderId", ''), r."$id") AS "displayId",
         r.status,
         r."isManualTrip",
         r."isScheduled",
         COALESCE(to_jsonb(r) ->> 'transferDirection', '') AS "transferDirection",
         r."acceptedById",
         r.timestamp,
         r."$createdAt",
         r."$updatedAt"
    FROM app."RideOrder" r
   WHERE NULLIF($3, '') IS NOT NULL
     AND r."acceptedBy" = $3
     AND COALESCE(r."$createdAt", NOW()) >= $4::timestamptz
     AND r."$updatedAt" >= NOW() - make_interval(hours => $5)
)
SELECT m."$id",
       m."displayId",
       m.status,
       m."isManualTrip"
  FROM matching_orders m
 WHERE m."$id" <> $1
   AND m."transferDirection" <> 'out'
   AND COALESCE(m."$updatedAt", m."$createdAt", NOW()) >= NOW() - make_interval(hours => $5)
   AND (
     (
       COALESCE(m."isScheduled", false) IS TRUE
       AND LOWER(COALESCE(m.status, '')) = ANY($6::text[])
     )
     OR (
       COALESCE(m."isManualTrip", false) IS TRUE
       AND COALESCE(m."isScheduled", false) IS NOT TRUE
       AND LOWER(COALESCE(m.status, '')) = ANY($7::text[])
     )
     OR (
       COALESCE(m."isScheduled", false) IS NOT TRUE
       AND COALESCE(m."isManualTrip", false) IS NOT TRUE
       AND LOWER(COALESCE(m.status, '')) = ANY($8::text[])
     )
   )
   AND NOT EXISTS (
     SELECT 1
       FROM app."TripRecord" t
      WHERE t."customId" = m."$id"
         OR (
           COALESCE(m."isManualTrip", false) IS TRUE
           AND NULLIF(m."acceptedById", '') IS NOT NULL
           AND t."driverId" = m."acceptedById"
           AND COALESCE(m.timestamp, 0) > 0
           AND COALESCE(t.timestamp, 0) >= m.timestamp
         )
   )
 ORDER BY m."$updatedAt" DESC NULLS LAST, m."$createdAt" DESC NULLS LAST
 LIMIT 1`;

const DISPATCH_CLAIM_SQL = `
SELECT c."orderId" AS "$id",
       COALESCE(NULLIF(r."orderDisplayIdV2", ''), NULLIF(r."visibleOrderId", ''), c."orderId") AS "displayId",
       r.status
  FROM app."DispatchClaim" c
  JOIN app."RideOrder" r ON r."$id" = c."orderId"
 WHERE c.published IS NOT TRUE
   AND c."orderId" <> $1
   AND (
     (NULLIF($2, '') IS NOT NULL AND c."winnerUserId" = $2)
     OR (NULLIF($3, '') IS NOT NULL AND c."winnerPhone" = $3)
   )
   AND COALESCE(c."$createdAt", NOW()) >= $4::timestamptz
   AND COALESCE(c."$createdAt", NOW()) >= NOW() - make_interval(mins => $5)
   AND COALESCE(to_jsonb(r) ->> 'transferDirection', '') <> 'out'
   AND LOWER(COALESCE(r.status, '')) = ANY($6::text[])
   AND NOT EXISTS (
     SELECT 1 FROM app."TripRecord" t WHERE t."customId" = c."orderId"
   )
 ORDER BY c."claimedAt" DESC NULLS LAST, c."$createdAt" DESC NULLS LAST
 LIMIT 1`;

async function queryBlockingOrderInPostgres({
  client,
  lockKey,
  skipLock,
  excludeOrderId,
  driverId,
  driverPhone,
  cutoverIso,
}) {
  if (lockKey && !skipLock) {
    await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [lockKey]);
  }
  const activeRide = await client.query(RIDE_ORDER_SQL, [
    excludeOrderId,
    driverId,
    driverPhone,
    cutoverIso,
    ACTIVE_ORDER_STALE_HOURS,
    STARTED_SCHEDULED_STATUSES,
    MANUAL_ACTIVE_STATUSES,
    NON_SCHEDULED_BLOCKING_STATUSES,
  ]);
  if (activeRide?.rows?.[0]) {
    return { ...activeRide.rows[0], source: 'RideOrder' };
  }
  const activeClaim = await client.query(DISPATCH_CLAIM_SQL, [
    excludeOrderId,
    driverId,
    driverPhone,
    cutoverIso,
    ACTIVE_CLAIM_STALE_MINUTES,
    OPEN_CLAIM_ORDER_STATUSES,
  ]);
  if (activeClaim?.rows?.[0]) {
    return { ...activeClaim.rows[0], source: 'DispatchClaim' };
  }
  return null;
}

function isBlockingOrderDoc(doc, { excludeOrderId, driverId, driverPhone, cutoverMs }) {
  if (!doc || text(doc.$id) === excludeOrderId) return false;
  if (text(doc.transferDirection) === 'out') return false;
  const createdMs = Date.parse(doc.$createdAt || '');
  if (Number.isFinite(createdMs) && createdMs < cutoverMs) return false;
  const updatedMs = Date.parse(doc.$updatedAt || doc.$createdAt || '');
  if (Number.isFinite(updatedMs) && Date.now() - updatedMs > ACTIVE_ORDER_STALE_HOURS * 3600_000) {
    return false;
  }
  const matchesDriver =
    (driverId && text(doc.acceptedById) === driverId) ||
    (driverPhone && text(doc.acceptedBy) === driverPhone);
  if (!matchesDriver) return false;
  const st = lower(doc.status);
  if (doc.isScheduled === true) return STARTED_SCHEDULED_STATUSES.includes(st);
  if (doc.isManualTrip === true) return MANUAL_ACTIVE_STATUSES.includes(st);
  return NON_SCHEDULED_BLOCKING_STATUSES.includes(st);
}

/**
 * Fallback for non-Postgres unit tests where legacy Api mocks provide list().
 */
async function findBlockingOrderViaApi({ api, excludeOrderId, driverId, driverPhone, cutoverIso }) {
  if (!api || typeof api.list !== 'function') return null;
  const cutoverMs = Date.parse(cutoverIso) || 0;
  const q = (method, attribute, values) => JSON.stringify({ method, attribute, values });
  const docs = [];
  if (driverId) {
    const byId = await api.list('RideOrder', [q('equal', 'acceptedById', [driverId]), q('limit', undefined, [25])]);
    docs.push(...(byId?.documents || []));
  }
  if (!docs.length && driverPhone) {
    const byPhone = await api.list('RideOrder', [q('equal', 'acceptedBy', [driverPhone]), q('limit', undefined, [25])]);
    docs.push(...(byPhone?.documents || []));
  }
  for (const doc of docs) {
    if (!isBlockingOrderDoc(doc, { excludeOrderId, driverId, driverPhone, cutoverMs })) continue;
    const settled = await api.list('TripRecord', [q('equal', 'customId', [text(doc.$id)]), q('limit', undefined, [1])]);
    if ((settled?.documents || []).length > 0) continue;
    return {
      $id: text(doc.$id),
      displayId: text(doc.orderDisplayIdV2) || text(doc.visibleOrderId) || text(doc.$id),
      status: text(doc.status),
      source: 'RideOrder',
    };
  }
  return null;
}

/**
 * Returns the first active unfinished RideOrder or unpublished DispatchClaim
 * belonging to the accepting driver, or null when the driver is free to accept.
 */
export async function findDriverActiveBlockingOrder({
  client = null,
  api = null,
  actor,
  excludeOrderId = '',
  cutoverIso = ACTIVE_ORDER_GUARD_CUTOVER_ISO,
  alsStore = null,
} = {}) {
  const driverId = text(actor?.userId);
  const driverPhone = text(actor?.phone);
  if (!driverId && !driverPhone) return null;

  const lockKey = driverLockKeyOf(actor);
  if (client && typeof client.query === 'function') {
    return queryBlockingOrderInPostgres({
      client,
      lockKey,
      skipLock: Boolean(lockKey && alsStore?.driverAcceptLocked === lockKey),
      excludeOrderId: text(excludeOrderId),
      driverId,
      driverPhone,
      cutoverIso,
    });
  }
  return findBlockingOrderViaApi({
    api,
    excludeOrderId: text(excludeOrderId),
    driverId,
    driverPhone,
    cutoverIso,
  });
}
