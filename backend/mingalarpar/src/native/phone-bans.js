import crypto from 'node:crypto';
import { retireUserId } from './retired-ids.js';

export const PERMANENT_UNTIL = 253402300799000;
const identities = new Set(['UserAccount','Customer','RegistrationRequest']);
const fail = (status, publicCode, message) => { throw Object.assign(new Error(message), {status,publicCode}); };
export function canonicalPhone(input) {
  if(typeof input!=='string')fail(400,'INVALID_PHONE','A phone number is required');
  let value=input.normalize('NFKC').replace(/[၀-၉]/g,c=>String(c.charCodeAt(0)-0x1040)).replace(/[\s()\-]/g,'');
  if(value.startsWith('0095'))value='+95'+value.slice(4);
  else if(value.startsWith('95'))value='+'+value;
  else if(value.startsWith('09'))value='+95'+value.slice(1);
  if(value.startsWith('+9509'))value='+959'+value.slice(5);
  if(!/^\+[1-9][0-9]{6,14}$/.test(value))fail(400,'INVALID_PHONE','Use a Myanmar mobile number or an international phone number');
  return value;
}
export const phoneBansEnabled = () => process.env.PERMANENT_PHONE_BANS_ENABLED === 'true';
export function phoneHash(phone) {
  const secret=process.env.PHONE_BAN_HMAC_SECRET||'';
  if(!/^[a-f0-9]{64}$/i.test(secret))fail(503,'PHONE_BAN_NOT_CONFIGURED','Permanent phone-ban protection is not configured');
  return crypto.createHmac('sha256',Buffer.from(secret,'hex')).update(canonicalPhone(phone)).digest('hex');
}
export async function assertPhoneAllowed(sql,phone,{lock=false}={}) {
  if(!phoneBansEnabled())return;
  const key=phoneHash(phone);
  if(lock)await sql('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['phone-ban:'+key]);
  const result=await sql('SELECT 1 FROM backend_permanent_phone_ban WHERE phone_hash=$1 AND active=true',[key]);
  if(result.rowCount)fail(403,'PHONE_PERMANENTLY_BANNED',PHONE_MESSAGES.banned);
}
// Owner rule (both companies, within one company): while an account with this phone exists, no new account may
// be opened with it; only a permanent delete of that account frees the phone (for Customer or Driver alike).
// An archived account (Mingalarpar's Archive: history kept, login blocked by a permanent bannedUntil) still holds
// its phone; its archive suspension is shown as "phone in use", not as a ban.
// A permanently banned phone can never open a new account (ban message), also after its account is deleted:
// backend_permanent_phone_ban keeps SuperAdmin bans. Messages are shown as-is by the apps.
export const PHONE_MESSAGES = Object.freeze({
  banned: 'ဤဖုန်းနံပါတ်ကို အပြီးတိုင် ပိတ်ပင်ထားသဖြင့် အကောင့်အသစ် ဖွင့်၍မရပါ။',
  registered: 'ဤဖုန်းနံပါတ်ဖြင့် အသုံးပြုနေသော အကောင့် ရှိပြီးသားဖြစ်၍ အကောင့်အသစ် ဖွင့်၍မရပါ။',
});
const ACCOUNT_COLLECTIONS = ['UserAccount','Customer'];
const phoneKey = (value) => { try { return canonicalPhone(String(value ?? '')); } catch { return ''; } };
export const samePhone = (a, b) => { const k = phoneKey(a); return !!k && k === phoneKey(b); };
async function phoneOwners(sql, canonical) {
  const tail = canonical.replace(/\D/g, '').slice(-9);
  const archive = (await sql("SELECT to_regclass('public.backend_account_archive') IS NOT NULL AS t")).rows[0]?.t === true;
  const owners = [];
  for (const collection of ACCOUNT_COLLECTIONS) {
    if ((await sql(`SELECT to_regclass('app."${collection}"') IS NOT NULL AS t`)).rows[0]?.t !== true) continue;
    const rows = await sql(`SELECT x."$id" AS id, x.phone, coalesce(x."bannedUntil"::text,'0') AS banned_until,
      ${archive ? 'EXISTS(SELECT 1 FROM backend_account_archive a WHERE a.account_id=x."$id")' : 'false'} AS archived
      FROM app."${collection}" x WHERE right(regexp_replace(coalesce(x.phone::text,''),'\\D','','g'),9)=$1`, [tail]);
    for (const row of rows.rows) if (phoneKey(row.phone) === canonical) owners.push({ collection, ...row });
  }
  return owners;
}
/** Throws PHONE_PERMANENTLY_BANNED / PHONE_ALREADY_REGISTERED; `except` skips the account being updated. */
export async function assertPhoneAvailable(sql, phone, except = {}) {
  const canonical = phoneKey(phone);
  if (!canonical) return; // malformed numbers are rejected by each flow's own validation
  await sql('SELECT pg_advisory_xact_lock(hashtextextended($1,0))', ['phone-identity:' + canonical]);
  await assertPhoneAllowed(sql, canonical); // ban registry (survives account deletion)
  const owners = (await phoneOwners(sql, canonical)).filter((o) => !(o.collection === except.collection && o.id === except.id));
  if (owners.some((o) => !o.archived && Number(o.banned_until) >= PERMANENT_UNTIL)) fail(403, 'PHONE_PERMANENTLY_BANNED', PHONE_MESSAGES.banned);
  if (owners.length) fail(409, 'PHONE_ALREADY_REGISTERED', PHONE_MESSAGES.registered);
}
/** Keep a permanent ban when its account goes away, so the phone stays banned. No-op without the registry. */
export async function recordPermanentBan(sql, phone, reason, setBy) {
  if (!phoneBansEnabled()) return;
  let key; try { key = phoneHash(phone); } catch { return; }
  await sql(`INSERT INTO backend_permanent_phone_ban(phone_hash,active,reason,set_by) VALUES ($1,true,$2,$3)
    ON CONFLICT (phone_hash) DO NOTHING`, [key, reason, setBy]);
}
/** A deleted account's approved registration must not block a new application with the same phone. */
export async function releaseRegistrations(em, phone) {
  if (!em.schema?.has?.('RegistrationRequest')) return;
  const canonical = phoneKey(phone);
  if (!canonical) return;
  const rows = await em.sql(`SELECT "$id" AS id, phone FROM app."RegistrationRequest"
    WHERE right(regexp_replace(coalesce(phone::text,''),'\\D','','g'),9)=$1 AND lower(coalesce(status,'')) IN ('approved','customer_created')`,
    [canonical.replace(/\D/g, '').slice(-9)]);
  for (const r of rows.rows) if (phoneKey(r.phone) === canonical)
    await em.update('RegistrationRequest', r.id, { status: 'declined', declineReason: 'Account deleted' });
}
/** A deleted account's DriverProfile goes too, unless another account still uses that phone. */
async function deleteDriverProfiles(em, phone) {
  if (!em.schema?.has?.('DriverProfile')) return;
  const canonical = phoneKey(phone);
  if (!canonical || (await phoneOwners(em.sql.bind(em), canonical)).length) return;
  const rows = await em.sql(`SELECT "$id" AS id, phone FROM app."DriverProfile"
    WHERE right(regexp_replace(coalesce(phone::text,''),'\\D','','g'),9)=$1`, [canonical.replace(/\D/g, '').slice(-9)]);
  for (const r of rows.rows) if (phoneKey(r.phone) === canonical) await em.delete('DriverProfile', r.id);
}
/** Called by the persistence layer after an account row is deleted (Call Me's Delete). */
export async function guardIdentityDelete(em, collection, row) {
  if (!ACCOUNT_COLLECTIONS.includes(collection)) return;
  await retireUserId(em.sql.bind(em), row?.userId, collection, row?.$id);
  await releaseRegistrations(em, row?.phone);
  await deleteDriverProfiles(em, row?.phone);
  if (!phoneBansEnabled() || !(Number(row?.bannedUntil) >= PERMANENT_UNTIL)) return;
  const sql = em.sql.bind(em);
  // An archived row carries Mingalarpar's archive suspension, not a ban.
  if ((await sql("SELECT to_regclass('public.backend_account_archive') IS NOT NULL AS t")).rows[0]?.t === true &&
      (await sql('SELECT 1 FROM backend_account_archive WHERE account_id=$1', [row.$id])).rowCount) return;
  await recordPermanentBan(sql, row.phone, 'Permanently banned account was deleted', 'account-delete');
}
/** Guard the common persistence layer, not just one registration screen. */
export async function guardIdentityWrite(em,collection,id,data,create=false) {
  if(!identities.has(collection))return;
  if(process.env.PHONE_UNIQUE_ACCOUNTS!=='false'&&data?.phone) {
    const sql=em.sql.bind(em);
    // A new application (RegistrationRequest 'pending') or a new account; bookkeeping rows written after an
    // account was created (e.g. status 'customer_created') are not new identities.
    if(create&&(ACCOUNT_COLLECTIONS.includes(collection)||String(data.status||'').toLowerCase()==='pending'))
      await assertPhoneAvailable(sql,data.phone);
    else if(!create&&ACCOUNT_COLLECTIONS.includes(collection)) {
      const current=await em.get(collection,id);
      if(!samePhone(current.phone,data.phone))await assertPhoneAvailable(sql,data.phone,{collection,id});
    }
  }
  if(!phoneBansEnabled())return;
  const relevant=create||['phone','bannedUntil','passcode','password','currentDeviceId','role'].some(k=>Object.hasOwn(data||{},k));
  if(!relevant)return;
  const before=create?null:await em.get(collection,id);
  if(before?.phone) {
    // The ban command itself may strengthen a suspension, never weaken it.
    const strengthening=Object.keys(data||{}).every(k=>['bannedUntil','updatedAt'].includes(k))&&Number(data.bannedUntil)>=PERMANENT_UNTIL;
    if(!strengthening)await assertPhoneAllowed(em.sql.bind(em),before.phone,{lock:true});
  }
  if(data?.phone)await assertPhoneAllowed(em.sql.bind(em),data.phone,{lock:true});
}
function superadmin(actor) {
  if(String(actor?.role||'').toLowerCase().replace(/[\s_-]/g,'')!=='superadmin')fail(403,'SUPERADMIN_REQUIRED','Only SuperAdmin may set or lift a permanent ban');
}
function reasonOf(body) {
  const reason=String(body.reason||'').trim();
  if(reason.length<3||reason.length>500)fail(400,'BAN_REASON_REQUIRED','A reason between 3 and 500 characters is required');
  return reason;
}
async function matchingAccounts(ctx,phone) {
  const canonical=canonicalPhone(phone),matches=[];
  for(const collection of ['UserAccount','Customer']) {
    if(!ctx.em.schema.has(collection))continue;
    const rows=await ctx.client.query('SELECT "$id",phone FROM app."'+collection+'"');
    for(const row of rows.rows) {
      let matchesPhone=false;
      try {matchesPhone=canonicalPhone(row.phone)===canonical;}catch {}
      if(matchesPhone)matches.push({collection,id:row.$id});
    }
  }
  return matches;
}
async function sessionsFor(ctx,account) {
  for(const collection of ['LegacySessionV2','CustomerSession']) {
    if(!ctx.em.schema.has(collection))continue;
    const attrs=ctx.em.col(collection).attrs;
    const fields=['accountDocumentId','customerDocumentId','customerId','userId','phone'].filter(k=>attrs.has(k));
    if(!fields.length)continue;
    const params=fields.map(k=>k==='phone'?account.phone:k==='userId'?account.userId:account.$id);
    const where=fields.map((k,i)=>'"'+k+'"=$'+(i+1)).join(' OR ');
    const rows=await ctx.client.query('SELECT "$id" FROM app."'+collection+'" WHERE '+where,params);
    for(const row of rows.rows)await ctx.em.update(collection,row.$id,{revoked:true});
  }
}
export async function setPermanentBan(ctx,actor,body) {
  superadmin(actor);
  if(!phoneBansEnabled())fail(503,'PHONE_BAN_NOT_ENABLED','Permanent phone bans are not enabled');
  const reason=reasonOf(body),collection=body.accountKind||'UserAccount';
  if(!['UserAccount','Customer'].includes(collection)||!ctx.em.schema.has(collection))fail(400,'INVALID_ACCOUNT_KIND','Invalid account kind');
  const target=await ctx.em.get(collection,String(body.accountId||''));
  if(collection==='UserAccount'&&(target.$id===actor.$id||String(target.role).toLowerCase().replace(/[\s_-]/g,'')==='superadmin'))
    fail(403,'ACCOUNT_AUTHORITY_DENIED','Cannot permanently ban yourself or SuperAdmin');
  const key=phoneHash(target.phone);
  await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['phone-ban:'+key]);
  const old=await ctx.client.query('SELECT active FROM backend_permanent_phone_ban WHERE phone_hash=$1 FOR UPDATE',[key]);
  if(old.rows[0]?.active)return {permanentlyBanned:true,duplicate:true};
  const accounts=await matchingAccounts(ctx,target.phone);
  // Refuse collateral suspension of another SuperAdmin sharing a canonical phone.
  for(const item of accounts) {
    const account=await ctx.em.get(item.collection,item.id);
    if(item.collection==='UserAccount'&&String(account.role).toLowerCase().replace(/[\s_-]/g,'')==='superadmin')
      fail(403,'ACCOUNT_AUTHORITY_DENIED','A SuperAdmin uses this phone identity');
  }
  await ctx.client.query(`INSERT INTO backend_permanent_phone_ban(phone_hash,active,reason,set_by)
    VALUES($1,true,$2,$3) ON CONFLICT(phone_hash) DO UPDATE SET active=true,reason=EXCLUDED.reason,set_by=EXCLUDED.set_by,set_at=now(),lifted_at=NULL,lifted_by=NULL`,[key,reason,actor.$id]);
  for(const item of accounts.sort((a,b)=>(a.collection+a.id).localeCompare(b.collection+b.id))) {
    await ctx.client.query('SELECT "$id" FROM app."'+item.collection+'" WHERE "$id"=$1 FOR UPDATE',[item.id]);
    const account=await ctx.em.get(item.collection,item.id);
    await ctx.client.query(`INSERT INTO backend_permanent_phone_ban_account(phone_hash,collection,account_id,previous_until)
      VALUES($1,$2,$3,$4) ON CONFLICT(phone_hash,collection,account_id) DO UPDATE SET previous_until=EXCLUDED.previous_until`,
      [key,item.collection,item.id,Number(account.bannedUntil)||0]);
    await ctx.em.update(item.collection,item.id,{bannedUntil:PERMANENT_UNTIL});
    await sessionsFor(ctx,account);
  }
  await ctx.client.query("INSERT INTO backend_phone_ban_audit(phone_hash,actor_id,action,reason) VALUES($1,$2,'BAN',$3)",[key,actor.$id,reason]);
  return {permanentlyBanned:true,bannedUntil:PERMANENT_UNTIL,affectedAccounts:accounts.length,historyRetained:true};
}
export async function liftPermanentBan(ctx,actor,body) {
  superadmin(actor);
  if(!phoneBansEnabled())fail(503,'PHONE_BAN_NOT_ENABLED','Permanent phone bans are not enabled');
  const reason=reasonOf(body),collection=body.accountKind||'UserAccount';
  if(!['UserAccount','Customer'].includes(collection)||!ctx.em.schema.has(collection))fail(400,'INVALID_ACCOUNT_KIND','Invalid account kind');
  const target=await ctx.em.get(collection,String(body.accountId||''));
  const key=phoneHash(target.phone);
  await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['phone-ban:'+key]);
  const old=await ctx.client.query('SELECT active FROM backend_permanent_phone_ban WHERE phone_hash=$1 FOR UPDATE',[key]);
  if(!old.rows[0]?.active)return {permanentlyBanned:false,duplicate:true};
  await ctx.client.query('UPDATE backend_permanent_phone_ban SET active=false,lifted_at=now(),lifted_by=$2 WHERE phone_hash=$1',[key,actor.$id]);
  const rows=await ctx.client.query('SELECT collection,account_id,previous_until FROM backend_permanent_phone_ban_account WHERE phone_hash=$1 ORDER BY collection,account_id',[key]);
  for(const item of rows.rows) {
    if(!ctx.em.schema.has(item.collection))continue;
    // Lifting a phone ban must NEVER unarchive an account.
    if(item.collection==='UserAccount'&&(await ctx.client.query("SELECT to_regclass('public.backend_account_archive') AS t")).rows[0]?.t) {
      if((await ctx.client.query('SELECT 1 FROM backend_account_archive WHERE account_id=$1',[item.account_id])).rowCount)continue;
    }
    await ctx.client.query('SELECT "$id" FROM app."'+item.collection+'" WHERE "$id"=$1 FOR UPDATE',[item.account_id]);
    let account;
    try {account=await ctx.em.get(item.collection,item.account_id);}catch(e){if(e.status===404)continue;throw e;}
    if(Number(account.bannedUntil)===PERMANENT_UNTIL)await ctx.em.update(item.collection,item.account_id,{bannedUntil:Number(item.previous_until)||0});
  }
  await ctx.client.query("INSERT INTO backend_phone_ban_audit(phone_hash,actor_id,action,reason) VALUES($1,$2,'LIFT',$3)",[key,actor.$id,reason]);
  return {permanentlyBanned:false,bannedUntil:Number((await ctx.em.get(collection,target.$id)).bannedUntil)||0,loginRequired:true,historyRetained:true};
}
async function banStatus(ctx,actor,body) {
  superadmin(actor);
  if(!phoneBansEnabled())return {enabled:false,permanentlyBanned:false};
  const collection=body.accountKind||'UserAccount';
  if(!['UserAccount','Customer'].includes(collection)||!ctx.em.schema.has(collection))fail(400,'INVALID_ACCOUNT_KIND','Invalid account kind');
  const target=await ctx.em.get(collection,String(body.accountId||''));
  const result=await ctx.client.query('SELECT active FROM backend_permanent_phone_ban WHERE phone_hash=$1',[phoneHash(target.phone)]);
  return {enabled:true,permanentlyBanned:result.rows[0]?.active===true,bannedUntil:Number(target.bannedUntil)||0};
}
async function customerBanTarget(ctx,actor,body){
 superadmin(actor);
 const userId=String(body.userId||'').trim();if(!userId||userId.length>64)fail(400,'CUSTOMER_ID_REQUIRED','Customer ID required');
 const collection=ctx.em.schema.has('Customer')?'Customer':'UserAccount';
 const r=await ctx.client.query('SELECT "$id",role FROM app."'+collection+'" WHERE "userId"=$1 LIMIT 2',[userId]);
 if(r.rowCount!==1||String(r.rows[0].role).toLowerCase()!=='customer')fail(404,'CUSTOMER_NOT_FOUND','Customer identity not found');
 return {accountId:r.rows[0].$id,accountKind:collection};
}
export const PHONE_BAN_HANDLERS={CUSTOMER_PERMANENT_BAN_TARGET:customerBanTarget,ACCOUNT_PERMANENT_BAN_STATUS:banStatus,ACCOUNT_ADMIN_PERMANENT_BAN:setPermanentBan,ACCOUNT_ADMIN_LIFT_PERMANENT_BAN:liftPermanentBan};
