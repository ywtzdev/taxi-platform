// Who is calling the public Appwrite-compatible API (documents, storage, realtime)?
//
// The app already holds a business-ops session token (ISSUE_SESSION). We accept it as
//   * header  X-Callme-Session: <token>          (explicit), or
//   * cookie  callme_session=<token>             (set by this server on ISSUE_SESSION / any call that
//                                                  carries a valid sessionToken; the Appwrite Android SDK
//                                                  keeps cookies and also sends them on the realtime socket)
// The token is checked with the ORIGINAL rules (actorFromSession), cached for a few seconds.
import crypto from 'node:crypto';
import { runNative, legacy } from '../compat/functions.js';

export const COOKIE = process.env.CALLME_COOKIE_NAME || 'callme_session';
const COOKIE_PATH = process.env.CALLME_COOKIE_PATH || '/';
if (!/^[A-Za-z0-9_]{1,64}$/.test(COOKIE) || !/^\/[A-Za-z0-9/_-]*$/.test(COOKIE_PATH))
  throw new Error('Invalid session cookie configuration');
const TTL_MS = 0; // Revalidate revocation/ban/role on every protected HTTP request.
const cache = new Map(); // sha256(token) -> { actor, at }

export const ANON = Object.freeze({ kind: 'anon', role: '', userId: '', phone: '', $id: '' });
const norm = (v) => (v == null ? '' : String(v)).trim();
export const roleOf = (a) => norm(a?.role).toLowerCase().replace(/[\s_-]/g,'').replace(/role$/,'').replace(/^superadministrator$/,'superadmin');
export const STAFF = new Set(['superadmin', 'admin', 'monitor']);
export const RANK = { superadmin: 3, admin: 2, monitor: 1 };
export const rank = (role) => RANK[String(role || '').toLowerCase().replaceAll(' ', '')] || 0;

export function tokenFrom(headers = {}) {
  // An app that manages its session explicitly (Mingalarpar) opts out of the cookie fallback.
  if (headers['x-mingalar-transport'] === 'explicit') return norm(headers['x-callme-session']);
  const h = norm(headers['x-callme-session']);
  if (h) return h;
  const cookie = String(headers.cookie || '');
  for (const part of cookie.split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === COOKIE) { try { return decodeURIComponent(v.join('=')).trim(); } catch { return ''; } }
  }
  return '';
}

/** Resolve the actor for a token; ANON when missing/invalid. Never throws for auth failures. */
export async function actorFor(token) {
  if (!token || token.length > 512) return ANON;
  const key = crypto.createHash('sha256').update(token).digest('hex');
  const hit = cache.get(key);
  if (hit && Date.now() - hit.at < TTL_MS) return hit.actor;
  let actor = ANON;
  try {
    const a = await runNative(({ api }) => legacy().actorFromSession(api, { sessionToken: token }), { isolation: 'READ COMMITTED' });
    actor = Object.freeze({ kind: roleOf(a) === 'customer' ? 'customer' : 'user', role: roleOf(a), userId: norm(a.userId), phone: norm(a.phone), $id: a.$id, name: a.name });
  } catch (e) {
    if (!e?.publicCode) throw e; // database trouble is a 500, not "logged out"
  }
  cache.set(key, { actor, at: Date.now() });
  if (cache.size > 20_000) cache.delete(cache.keys().next().value);
  return actor;
}
export const forgetToken = (token) => token && cache.delete(crypto.createHash('sha256').update(token).digest('hex'));

export function sessionCookie(token, { clear = false } = {}) {
  return clear
    ? `${COOKIE}=; Path=${COOKIE_PATH}; Max-Age=0; HttpOnly; Secure; SameSite=Strict`
    : `${COOKIE}=${encodeURIComponent(token)}; Path=${COOKIE_PATH}; Max-Age=${60 * 60 * 24 * 90}; HttpOnly; Secure; SameSite=Strict`;
}
