// Trips and orders of a permanently deleted account keep their records; when they are read, the deleted person's
// name is shown with " (Deleted)" (owner rule 2026-11-15). Stored rows are never changed: responses are labelled on
// the way out (documents API for RideOrder/TripRecord, business-ops results). Deleted = User ID in
// backend_retired_user_id (written when an account is deleted, see retired-ids.js).
import { pool } from '../db.js';

export const DELETED_SUFFIX = ' (Deleted)';
export const LABELLED_COLLECTIONS = new Set(['RideOrder', 'TripRecord']);
let cache = { at: 0, ids: new Set() };
export const forgetDeletedCache = () => { cache.at = 0; };
async function deletedIds() {
  if (Date.now() - cache.at < 15000) return cache.ids;
  const r = await pool.query('SELECT user_id FROM backend_retired_user_id').catch((e) => { if (e.code === '42P01') return { rows: [] }; throw e; });
  cache = { at: Date.now(), ids: new Set(r.rows.map((row) => String(row.user_id).trim())) };
  return cache.ids;
}
// id field -> name fields it identifies. customerName is the customer only on customer-app orders.
const PAIRS = [['acceptedById', ['acceptedByName']], ['creatorId', ['creatorName', 'customerName']], ['driverId', ['driverName']]];
function label(value, ids, depth) {
  if (depth > 8 || value === null || typeof value !== 'object') return value;
  if (Array.isArray(value)) {
    let changed = false;
    const out = value.map((v) => { const n = label(v, ids, depth + 1); if (n !== v) changed = true; return n; });
    return changed ? out : value;
  }
  let copy = null;
  for (const [key, v] of Object.entries(value)) {
    if (v && typeof v === 'object') { const n = label(v, ids, depth + 1); if (n !== v) (copy ||= { ...value })[key] = n; }
  }
  for (const [idKey, names] of PAIRS) {
    const id = value[idKey];
    if (typeof id !== 'string' || !ids.has(id.trim())) continue;
    for (const name of names) {
      if (name === 'customerName' && value.customerPortalOrder !== true) continue;
      const current = (copy || value)[name];
      if (typeof current === 'string' && current.trim() && !current.endsWith(DELETED_SUFFIX)) (copy ||= { ...value })[name] = current + DELETED_SUFFIX;
    }
  }
  return copy || value;
}
/** Returns the value with deleted people's names labelled; the input object is never mutated. */
export async function labelDeleted(value) {
  const ids = await deletedIds();
  return ids.size ? label(value, ids, 0) : value;
}
