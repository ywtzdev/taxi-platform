import crypto from 'node:crypto';
import {isIP} from 'node:net';
import {canonicalPhone} from '../native/phone-bans.js';
import {actorFor,tokenFrom,STAFF} from './session.js';

const business='callmetaxi-v39-business-ops-v1';
const fail=(status,publicCode,message,retryAfterSeconds)=>{throw Object.assign(new Error(message),{status,publicCode,retryAfterSeconds});};
export const gateEnabled=(env=process.env)=>env.PUBLIC_AUTH_GATE_ENABLED==='true';
export function parseFunctionBody(raw){
  if(typeof raw==='string'){try{raw=JSON.parse(raw||'{}');}catch{return {};}}
  return raw&&typeof raw==='object'&&!Array.isArray(raw)?raw:{};
}
export function gateIdentity(value){
  if(typeof value!=='string')return 'missing-phone';
  try{return canonicalPhone(value);}catch{return value.normalize('NFKC').trim().slice(0,80)||'missing-phone';}
}
export function bucketKey(scope,identity,secret){
  if(!/^[a-f0-9]{64}$/i.test(secret||''))fail(503,'AUTH_PROTECTION_UNAVAILABLE','Authentication protection is not configured');
  return crypto.createHmac('sha256',Buffer.from(secret,'hex')).update(scope+'\0'+identity).digest('hex');
}
export function gateKind(functionId,body){
  if(functionId!==business)return null;
  const action=String(body?.action||'').trim().toUpperCase();
  if(action==='ISSUE_SESSION')return 'login';
  if(action==='PUBLIC_CUSTOMER_REGISTER')return 'register';
  return null;
}
// Continuous refill (not an external-provider quota). Failed PIN attempts share
// identity budgets across IPs and both HTTP envelopes. Successful logins refund
// only their own identity reservation; they cannot clear other failed attempts.
const policies={
  publicIp:{capacity:40,seconds:2,ttl:86400},
  loginFast:{capacity:5,seconds:180,ttl:172800},
  loginSlow:{capacity:30,seconds:2880,ttl:172800},
  registerIp:{capacity:5,seconds:600,ttl:86400},
  registerPhone:{capacity:2,seconds:3600,ttl:86400},
  uploadIp:{capacity:10,seconds:120,ttl:86400},
};
export const gatePolicies=Object.freeze(policies);

/** A single conditional UPSERT atomically reserves one token, or reserves none. */
export async function takeToken(sql,key,policy){
  const now='statement_timestamp()';
  const available=`LEAST($2::double precision,backend_public_gate.tokens + GREATEST(0,EXTRACT(epoch FROM (${now}-backend_public_gate.refreshed_at)))/$3::double precision)`;
  const result=await sql(`INSERT INTO backend_public_gate(bucket,tokens,refreshed_at,expires_at)
    VALUES($1,$2::double precision-1,${now},${now}+$4::double precision*interval '1 second')
    ON CONFLICT(bucket) DO UPDATE SET tokens=${available}-1,refreshed_at=${now},expires_at=EXCLUDED.expires_at
    WHERE ${available}>=1 RETURNING tokens`,[key,policy.capacity,policy.seconds,policy.ttl]);
  if(result.rowCount)return;
  const row=(await sql(`SELECT tokens,GREATEST(0,EXTRACT(epoch FROM (statement_timestamp()-refreshed_at))) AS elapsed
    FROM backend_public_gate WHERE bucket=$1`,[key])).rows[0];
  const availableNow=Math.min(policy.capacity,Number(row?.tokens||0)+Number(row?.elapsed||0)/policy.seconds);
  const retry=Math.max(1,Math.ceil((1-availableNow)*policy.seconds));
  fail(429,'AUTH_RATE_LIMITED','Too many attempts. Please wait before trying again.',retry);
}
export async function reserveGate(pool,{kind,phone,ip},env=process.env){
  if(!gateEnabled(env))return null;
  if(!['login','register','upload'].includes(kind))return null;
  const secret=env.AUTH_RATE_HMAC_SECRET;
  const peer=isIP(String(ip))?String(ip):'unknown-peer';
  const key=(scope,id)=>bucketKey(scope,id,secret);
  // Consume the IP budget even when an identity is already blocked. Otherwise
  // a blocked-phone flood could keep rolling back its own IP counter forever.
  await takeToken(pool.query.bind(pool),key('public-ip',peer),policies.publicIp);
  if(kind==='upload'){
    await takeToken(pool.query.bind(pool),key('upload-ip',peer),policies.uploadIp);return null;
  }
  if(kind==='register')await takeToken(pool.query.bind(pool),key('register-ip',peer),policies.registerIp);
  const identity=gateIdentity(phone);
  const buckets=(kind==='login'?[['login-fast',policies.loginFast],['login-slow',policies.loginSlow]]:
    [['register-phone',policies.registerPhone]]).map(([scope,policy])=>({key:key(scope,identity),policy})).sort((a,b)=>a.key.localeCompare(b.key));
  const client=await pool.connect();
  try{
    await client.query('BEGIN');
    for(const bucket of buckets)await takeToken(client.query.bind(client),bucket.key,bucket.policy);
    await client.query('COMMIT');
  }catch(error){await client.query('ROLLBACK').catch(()=>{});throw error;}
  finally{client.release();}
  return kind==='login'?buckets:null;
}
export async function refundSuccessfulLogin(pool,ticket){
  if(!ticket?.length)return;
  // Refill before refunding and keep row locks in the same deterministic order.
  const client=await pool.connect();
  try{
    await client.query('BEGIN');
    for(const {key,policy} of ticket)await client.query(`UPDATE backend_public_gate SET
      tokens=LEAST($2::double precision,tokens+GREATEST(0,EXTRACT(epoch FROM (statement_timestamp()-refreshed_at)))/$3::double precision+1),
      refreshed_at=statement_timestamp() WHERE bucket=$1`,[key,policy.capacity,policy.seconds]);
    await client.query('COMMIT');
  }catch(error){await client.query('ROLLBACK').catch(()=>{});throw error;}
  finally{client.release();}
}
export function gateError(error){
  if(error?.publicCode)return {status:error.status||503,body:{ok:false,code:error.publicCode,message:error.message,
    ...(error.retryAfterSeconds?{retryAfterSeconds:error.retryAfterSeconds}:{})}};
  return {status:503,body:{ok:false,code:'AUTH_PROTECTION_UNAVAILABLE',message:'Authentication protection is temporarily unavailable'}};
}
export function registerPublicGate(app,pool){
  if(!gateEnabled())return;
  app.addHook('preHandler',async(req,reply)=>{
    const route=req.routeOptions.url||'';
    const registration=route.startsWith('/v1/databases/')&&req.params.c==='RegistrationRequest'&&['POST','PATCH'].includes(req.method);
    const upload=route==='/v1/storage/buckets/:b/files'&&req.method==='POST';
    if(!registration&&!upload)return;
    try{
      if(registration){
        const actor=await actorFor(tokenFrom(req.headers));req.callmeActor=actor;
        if(STAFF.has(actor.role))return; // approvals are authenticated operations, not public sign-up attempts
      }
      await reserveGate(pool,{kind:upload?'upload':'register',phone:req.body?.data?.phone,ip:req.ip});
    }
    catch(error){const result=gateError(error);if(error.retryAfterSeconds)reply.header('Retry-After',String(error.retryAfterSeconds));return reply.code(result.status).send(result.body);}
  });
  const timer=setInterval(()=>pool.query(`DELETE FROM backend_public_gate WHERE bucket IN
    (SELECT bucket FROM backend_public_gate WHERE expires_at<now() LIMIT 2000)`).catch(()=>{}),3600000);
  timer.unref();app.addHook('onClose',async()=>clearInterval(timer));
}
