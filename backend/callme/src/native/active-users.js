// Active User boost settings with time-of-day slots (replaces the original GET/UPDATE actions, same envelope).
//   ACTIVE_USER_SETTINGS_GET    -> {enabled, amount (in force now), defaultAmount, slots, timeZone}
//   ACTIVE_USER_SETTINGS_UPDATE {enabled, amount (default), slots:[{start:"HH:mm", end:"HH:mm", amount}]}
// Times are Myanmar time (Asia/Yangon), 24 h. end <= start means the slot runs past midnight ("22:00"-"02:00").
// Slots may not overlap. Outside every slot the default amount applies.
class SettingsError extends Error { constructor(status, code, message) { super(message); this.status = status; this.publicCode = code; } }
const fail = (status, code, message) => { throw new SettingsError(status, code, message); };
const role = (a) => String(a?.role || '').toLowerCase().replaceAll(' ', '');
const MAX = 9999, MAX_SLOTS = 24, TZ = 'Asia/Yangon';
const HHMM = /^([01]\d|2[0-3]):([0-5]\d)$/;
const minutes = (t) => { const m = HHMM.exec(t); return m ? Number(m[1]) * 60 + Number(m[2]) : null; };

export function parseSlots(raw) {
  try { const v = typeof raw === 'string' ? (raw ? JSON.parse(raw) : []) : raw; return Array.isArray(v) ? v : []; } catch { return []; }
}
/** Validated, sorted slots; throws on bad input (also used for what is stored). */
export function validateSlots(input) {
  if (!Array.isArray(input)) fail(400, 'ACTIVE_USER_SLOTS_INVALID', 'slots must be a list');
  if (input.length > MAX_SLOTS) fail(400, 'ACTIVE_USER_SLOTS_INVALID', `At most ${MAX_SLOTS} time slots`);
  const used = new Uint8Array(1440), out = [];
  for (const s of input) {
    const start = minutes(String(s?.start || '')), end = minutes(String(s?.end || '')), amount = Number(s?.amount);
    if (start === null || end === null) fail(400, 'ACTIVE_USER_SLOTS_INVALID', 'Time must be HH:mm (00:00-23:59)');
    if (start === end) fail(400, 'ACTIVE_USER_SLOTS_INVALID', `${s.start}-${s.end}: start and end are the same`);
    if (!Number.isInteger(amount) || amount < 0 || amount > MAX) fail(400, 'ACTIVE_USER_AMOUNT_INVALID', 'Amount must be an integer from 0 to 9999');
    for (let m = start; m !== end; m = (m + 1) % 1440) {
      if (used[m]) fail(400, 'ACTIVE_USER_SLOTS_OVERLAP', `${s.start}-${s.end} overlaps another time slot`);
      used[m] = 1;
    }
    out.push({ start: s.start, end: s.end, amount });
  }
  return out.sort((a, b) => minutes(a.start) - minutes(b.start));
}
export function amountAt(defaultAmount, slots, date = new Date()) {
  const p = new Intl.DateTimeFormat('en-GB', { timeZone: TZ, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(date);
  const now = Number(p.find((x) => x.type === 'hour').value) * 60 + Number(p.find((x) => x.type === 'minute').value);
  for (const s of slots) {
    const a = minutes(s.start), b = minutes(s.end);
    if (a === null || b === null) continue;
    if (a < b ? now >= a && now < b : now >= a || now < b) return s.amount;
  }
  return defaultAmount;
}

async function settingsRow(client) {
  const rows = (await client.query(`SELECT "$id", "activeUserBoostEnabled", "activeUserBoostAmount", "activeUserBoostSlots" FROM app."AppSettings" LIMIT 2`)).rows;
  if (rows.length !== 1) fail(409, 'APP_SETTINGS_AMBIGUOUS', 'AppSettings must contain exactly one document');
  return rows[0];
}
function view(row) {
  const raw = Number(row.activeUserBoostAmount ?? 0);
  const defaultAmount = Number.isInteger(raw) ? Math.max(0, Math.min(MAX, raw)) : 0;
  const slots = parseSlots(row.activeUserBoostSlots).filter((s) => minutes(String(s?.start)) !== null && minutes(String(s?.end)) !== null);
  return { enabled: row.activeUserBoostEnabled === true, amount: amountAt(defaultAmount, slots), defaultAmount, slots, timeZone: TZ };
}

async function get({ client }) { return view(await settingsRow(client)); }

async function update({ client, em }, actor, body) {
  if (!['superadmin', 'admin'].includes(role(actor))) fail(403, 'FORBIDDEN', 'Admin / SuperAdmin only');
  const amount = Number(body.amount);
  if (!Number.isInteger(amount) || amount < 0 || amount > MAX) fail(400, 'ACTIVE_USER_AMOUNT_INVALID', 'Active User amount must be an integer from 0 to 9999');
  const row = await settingsRow(client);
  const data = { activeUserBoostEnabled: body.enabled === true, activeUserBoostAmount: amount };
  if (body.slots !== undefined) data.activeUserBoostSlots = JSON.stringify(validateSlots(body.slots)); // old apps send no slots: kept
  await em.update('AppSettings', row.$id, data);
  return view(await settingsRow(client));
}

export const ACTIVE_USER_HANDLERS = {
  ACTIVE_USER_SETTINGS_GET: (ctx) => get(ctx),
  ACTIVE_USER_SETTINGS_UPDATE: (ctx, actor, body) => update(ctx, actor, body),
};
