// User IDs of permanently deleted accounts are never handed out again: orders, trips and wallet history keep the
// old ID as plain text, so a new account with a reused ID would inherit someone else's history.
// Read by the captured ID allocator (adapter in scripts/legacy-exports.js); written when an account is deleted.
import { pool } from '../db.js';
import { forgetDeletedCache } from './deleted-labels.js';

const numberOf = (userId, kind) => {
  const value = String(userId ?? '').trim();
  const m = kind === 'customer' ? value.match(/^CID-(\d{3})$/) : value.match(/^(\d{1,4})$/);
  return m ? Number(m[1]) : 0;
};
export async function retiredIdentifierNumbers(kind) {
  const r = await pool.query('SELECT user_id FROM backend_retired_user_id').catch((e) => { if (e.code === '42P01') return { rows: [] }; throw e; });
  return r.rows.map((row) => numberOf(row.user_id, kind)).filter((n) => n > 0);
}
export async function retireUserId(sql, userId, collection, accountId) {
  if (!String(userId ?? '').trim()) return;
  if ((await sql("SELECT to_regclass('public.backend_retired_user_id') IS NOT NULL AS t")).rows[0]?.t !== true) return;
  await sql(`INSERT INTO backend_retired_user_id(user_id, collection, account_id) VALUES ($1,$2,$3) ON CONFLICT (user_id) DO NOTHING`,
    [String(userId).trim(), collection, accountId || '']);
  forgetDeletedCache();
}
