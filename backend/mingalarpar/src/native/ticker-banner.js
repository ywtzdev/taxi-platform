// Feature F1: admin-controlled scrolling ticker banner ("နဖူးစည်း") shown on every screen.
//   TICKER_BANNER_GET    -> { enabled, text, version, updatedBy, updatedAt } (any caller, public)
//   TICKER_BANNER_UPDATE { enabled, text, expectedVersion } -> admin / superadmin only,
//                        normalizes text, checks expectedVersion (409 on conflict), writes via em.update
//                        so Postgres NOTIFY 'rt' publishes the change immediately to realtime clients.
class TickerBannerError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.publicCode = code;
  }
}

const fail = (status, code, message) => { throw new TickerBannerError(status, code, message); };

export const TICKER_COLLECTION = 'TickerBannerV1';
export const TICKER_GLOBAL_ID = 'global';
export const MAX_TEXT_CODEPOINTS = 200;

const CONTROL_CHAR_RE = /[\u0000-\u001F\u007F-\u009F]/;

const roleOf = (actor) => String(actor?.role || '').toLowerCase().replaceAll(' ', '').replaceAll('_', '');
export const isTickerAdmin = (actor) =>
  Boolean(actor && actor.kind !== 'customer' && ['admin', 'superadmin'].includes(roleOf(actor)));

export const codePointLength = (value) => Array.from(String(value || '')).length;

/**
 * Normalizes single-line ticker text:
 * - Replaces CR, LF, and tabs with a single ASCII space.
 * - Rejects any remaining C0/DEL/C1 control characters.
 * - Collapses repeated ASCII spaces and trims leading/trailing spaces.
 * - Rejects text longer than 200 Unicode code points.
 */
export function normalizeTickerText(raw) {
  if (raw === undefined || raw === null) return '';
  if (typeof raw !== 'string') fail(400, 'TICKER_TEXT_INVALID', 'text must be a string');
  const withSpaces = raw.replace(/[\r\n\t]+/g, ' ');
  if (CONTROL_CHAR_RE.test(withSpaces)) {
    fail(400, 'TICKER_TEXT_INVALID', 'Control characters are not allowed');
  }
  const collapsed = withSpaces.replace(/ {2,}/g, ' ').trim();
  if (codePointLength(collapsed) > MAX_TEXT_CODEPOINTS) {
    fail(400, 'TICKER_TEXT_TOO_LONG', `Text must be at most ${MAX_TEXT_CODEPOINTS} characters`);
  }
  return collapsed;
}

function isoOf(value) {
  if (!value) return '';
  if (value instanceof Date) return value.toISOString();
  return String(value);
}

function view(row) {
  if (!row) {
    return { enabled: false, text: '', version: 0, updatedBy: '', updatedAt: '' };
  }
  return {
    enabled: row.enabled === true,
    text: String(row.text ?? ''),
    version: Number(row.version ?? 0),
    updatedBy: String(row.updatedBy ?? ''),
    updatedAt: isoOf(row.updatedAt ?? row.$updatedAt),
  };
}

async function readGlobalRow(client, { forUpdate = false } = {}) {
  const sql = `SELECT "$id", "enabled", "text", "version", "updatedBy", "updatedAt", "$updatedAt"
    FROM app."TickerBannerV1" WHERE "$id" = $1${forUpdate ? ' FOR UPDATE' : ''}`;
  const res = await client.query(sql, [TICKER_GLOBAL_ID]);
  return res.rows[0] || null;
}

export async function getTickerBanner({ client }) {
  return view(await readGlobalRow(client, { forUpdate: false }));
}

export async function updateTickerBanner(
  { client, em },
  actor,
  body,
  { now = () => new Date(), auditLog = console.log } = {}
) {
  if (!isTickerAdmin(actor)) {
    fail(403, 'FORBIDDEN', 'Admin / SuperAdmin only');
  }
  if (typeof body?.enabled !== 'boolean') {
    fail(400, 'TICKER_ENABLED_INVALID', 'enabled must be a boolean');
  }
  const expectedVersion = body?.expectedVersion;
  if (typeof expectedVersion !== 'number' || !Number.isInteger(expectedVersion) || expectedVersion < 0) {
    fail(400, 'TICKER_VERSION_INVALID', 'expectedVersion must be a non-negative integer');
  }

  const normalized = normalizeTickerText(body?.text);
  if (body.enabled && normalized.length === 0) {
    fail(400, 'TICKER_TEXT_REQUIRED', 'Text is required when ticker banner is enabled');
  }

  const row = await readGlobalRow(client, { forUpdate: true });
  if (!row) {
    fail(409, 'TICKER_NOT_INITIALIZED', 'TickerBannerV1 global row is missing');
  }

  const currentVersion = Number(row.version ?? 0);
  if (currentVersion !== expectedVersion) {
    fail(409, 'TICKER_VERSION_CONFLICT', 'Ticker banner was updated by another admin');
  }

  // When turning Off with empty text, preserve the previous text so turning On restores it.
  const nextText = body.enabled ? normalized : (normalized.length > 0 ? normalized : String(row.text ?? ''));
  const nextVersion = currentVersion + 1;
  const updatedBy = String(actor.userId || actor.$id || '').trim();
  const updatedAt = now().toISOString();

  const updated = await em.update(TICKER_COLLECTION, TICKER_GLOBAL_ID, {
    enabled: body.enabled,
    text: nextText,
    version: nextVersion,
    updatedBy,
    updatedAt,
  });

  // One audit line: who, on/off, length — never log the banner text itself.
  auditLog(
    `ticker-banner update actor=${updatedBy || 'unknown'} role=${roleOf(actor)} ` +
    `enabled=${body.enabled} length=${codePointLength(nextText)} version=${nextVersion}`
  );

  return view(updated);
}

export const PUBLIC_TICKER_BANNER_HANDLERS = {
  TICKER_BANNER_GET: (ctx) => getTickerBanner(ctx),
};

export const TICKER_BANNER_HANDLERS = {
  TICKER_BANNER_UPDATE: (ctx, actor, body) => updateTickerBanner(ctx, actor, body),
};
