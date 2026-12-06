// Driver redeem codes, done on the server in one transaction.
//
// The app did these with direct database writes (FinanceRepository.applyRedeemCode / generateRedeemCode):
// read balance -> write balance+amount from the phone. That let anyone set any balance, and two taps could
// double-credit. These actions keep the exact visible result (same documents, same texts) but are atomic,
// idempotent and checked; the documents API no longer lets a driver write money fields.
//   DRIVER_REDEEM_APPLY    {code}                     -> {amount, message}
//   DRIVER_REDEEM_GENERATE {amount, operationKey}     -> {code, amount, duplicate}
import crypto from 'node:crypto';

class WalletError extends Error { constructor(status, code, message) { super(message); this.status = status; this.publicCode = code; } }
const fail = (status, code, message) => { throw new WalletError(status, code, message); };
const text = (v) => (v == null ? '' : String(v)).trim();
const role = (a) => text(a.role).toLowerCase().replaceAll(' ', '');
const CODE_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';

function memberOnly(actor) {
  if (role(actor) === 'customer') fail(403, 'DRIVER_ACCOUNT_REQUIRED', 'Customer wallet uses CUSTOMER_WALLET_REDEEM_CODE');
}

async function redeemApply({ client, em }, actor, body) {
  memberOnly(actor);
  const code = text(body.code).toUpperCase();
  if (!code || code.length > 64) fail(400, 'REDEEM_CODE_REQUIRED', 'Code ထည့်ပါ');
  // Row lock: two taps / two phones with the same code -> exactly one credit.
  const rows = (await client.query(`SELECT "$id", status, amount FROM app."RedeemCode" WHERE code = $1 FOR UPDATE`, [code])).rows;
  if (rows.length !== 1) fail(404, 'REDEEM_CODE_NOT_FOUND', 'Code မှားယွင်းနေပါသည် (သို့) မရှိပါ');
  const r = rows[0];
  if (text(r.status).toLowerCase() === 'used') fail(409, 'REDEEM_CODE_USED', 'ဤ Code အား အသုံးပြုပြီးဖြစ်ပါသည်။');
  const amount = Number(r.amount);
  if (!Number.isSafeInteger(amount) || amount <= 0) fail(409, 'REDEEM_CODE_INVALID', 'Code မှားယွင်းနေပါသည် (သို့) မရှိပါ');
  const now = Date.now();
  await em.update('RedeemCode', r.$id, { status: 'used', usedBy: actor.phone });
  await em.increment('UserAccount', actor.$id, 'balance', amount);
  await em.create('WalletHistory', 'unique()', { userId: text(actor.userId), amount, type: 'redeem_code',
    description: `Redeem Code အသုံးပြု၍ ငွေဖြည့်သွင်းခြင်း (${code})`, timestamp: now });
  const message = `✅ အသိပေးချက်: Redeem Code အသုံးပြု၍ ${amount} Ks ဖြည့်သွင်းအောင်မြင်ပါသည်။ 🎉`;
  await em.create('ChatMessage', 'unique()', { customId: crypto.randomUUID(), chatCategory: 'system_notifications', channelId: actor.phone,
    senderId: 'system', senderName: 'System Auto Message', senderPhone: 'Admin', senderRole: 'Admin', text: message, type: 'money_sound', timestamp: now });
  return { amount, message, success: `${amount} Ks ဖြည့်သွင်းအောင်မြင်ပါသည်။ 🎉` };
}

async function redeemGenerate({ client, em }, actor, body) {
  memberOnly(actor);
  const amount = Number(body.amount);
  if (!Number.isSafeInteger(amount) || amount <= 0 || amount > 10_000_000) fail(400, 'REDEEM_AMOUNT_INVALID', 'Redeem amount မမှန်ပါ');
  const key = text(body.operationKey);
  if (!key || key.length > 128) fail(400, 'OPERATION_KEY_REQUIRED', 'operationKey is required');
  const id = 'drg_' + crypto.createHash('sha256').update(`${actor.$id}|${key}`).digest('hex').slice(0, 32);
  const old = await em.get('RedeemCode', id).catch((e) => { if (e.status === 404) return null; throw e; });
  // A retried operationKey must carry the same amount; a different amount is a new request, not a replay.
  if (old) { if (Number(old.amount) !== amount) fail(409, 'IDEMPOTENCY_CONFLICT', 'operationKey payload changed'); return { code: old.code, amount: old.amount, duplicate: true }; }
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', ['cash-wallet:' + actor.$id]);
  const cash = Number((await client.query(`SELECT "cashWallet" FROM app."UserAccount" WHERE "$id" = $1`, [actor.$id])).rows[0]?.cashWallet || 0);
  if (cash < amount) fail(409, 'CASH_WALLET_INSUFFICIENT', 'Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ');
  let code;
  for (;;) { // TAXI-XXXX-XXXX, crypto random (the old client used Math random)
    const r = [...crypto.randomBytes(8)].map((b) => CODE_CHARS[b % 36]).join('');
    code = `TAXI-${r.slice(0, 4)}-${r.slice(4)}`;
    if (!(await client.query(`SELECT 1 FROM app."RedeemCode" WHERE code = $1`, [code])).rowCount) break;
  }
  await em.create('RedeemCode', id, { code, amount, status: 'active', createdBy: actor.phone, timestamp: Date.now() });
  await em.increment('UserAccount', actor.$id, 'cashWallet', -amount, { min: 0 });
  return { code, amount, duplicate: false };
}

export const WALLET_HANDLERS = {
  DRIVER_REDEEM_APPLY: redeemApply,
  DRIVER_REDEEM_GENERATE: redeemGenerate,
};
