// An FCM registration token belongs to one physical app installation at a time.
// When a fresh login on that phone writes its token onto an account, clear any
// stale copy left on other accounts in the same transaction so recipient-bound
// push resolution (`rows.length === 1`) never suppresses the first order push.
const TOKEN_COLLECTIONS = ['UserAccount', 'Customer'];

export async function claimUniqueFcmToken(em, collection, docId, data) {
  if (!TOKEN_COLLECTIONS.includes(collection)) return 0;
  if (!data || typeof data.fcmToken !== 'string') return 0;
  const token = data.fcmToken.trim();
  if (!token) return 0;

  let cleared = 0;
  for (const target of TOKEN_COLLECTIONS) {
    if (em.schema && typeof em.schema.has === 'function' && !em.schema.has(target)) continue;
    const sameCollection = target === collection && docId != null && String(docId).trim().length > 0;
    const result = sameCollection
      ? await em.sql(
          `UPDATE app."${target}" SET "fcmToken" = '', "$updatedAt" = now() WHERE "fcmToken" = $1 AND "$id" <> $2`,
          [token, String(docId)]
        )
      : await em.sql(
          `UPDATE app."${target}" SET "fcmToken" = '', "$updatedAt" = now() WHERE "fcmToken" = $1`,
          [token]
        );
    cleared += Number(result?.rowCount || 0);
  }
  return cleared;
}
