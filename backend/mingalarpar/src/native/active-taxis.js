// ACTIVE_TAXIS_COUNT: the number the driver meter screen shows ("Active Users" label, GPS-based count).
// Same rule as the app's fleet map (ActiveDriverPresenceRepository): a location updated within 30 minutes,
// valid coordinates, not SuperAdmin, not the placeholder phone. One cached count per process for 15 s, so
// hundreds of drivers polling it cost one small query instead of each receiving every GPS write in realtime.
const STALE_AFTER_MS = 30 * 60 * 1000, CACHE_MS = 15_000;
let cached = null;

export async function activeTaxisCount(ctx, now = Date.now()) {
  if (cached && now - cached.at < CACHE_MS) return cached;
  const r = await ctx.client.query(`
    SELECT count(DISTINCT btrim(phone))::int AS n FROM app."ActiveDriverLocation"
    WHERE "lastUpdated" > $1 AND btrim(coalesce(phone, '')) NOT IN ('', '0999999999')
      AND replace(lower(coalesce(role, '')), ' ', '') <> 'superadmin'
      AND lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180 AND NOT (lat = 0 AND lng = 0)`, [now - STALE_AFTER_MS]);
  cached = { count: r.rows[0].n, at: now };
  return cached;
}
export const resetActiveTaxisCache = () => { cached = null; };

export const ACTIVE_TAXI_HANDLERS = {
  ACTIVE_TAXIS_COUNT: async (ctx, actor) => {
    if (actor?.kind === 'customer' || String(actor?.role || '').toLowerCase() === 'customer') {
      throw Object.assign(new Error('Drivers and staff only'), { status: 403, publicCode: 'ROLE_FORBIDDEN' });
    }
    return activeTaxisCount(ctx);
  },
};
