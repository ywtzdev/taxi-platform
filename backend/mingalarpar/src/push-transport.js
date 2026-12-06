// Primary backend FCM transport for the Production Android apps. Firebase itself enforces the exact Android package,
// and recipient identity is bound to the current account before delivery.
import fs from 'node:fs';
import crypto from 'node:crypto';
const pins={callme:{database:'callme',project:'callmetaxi-578f3',package:'com.christayza.pickuptaxi',relay:'http://geo-relay:8094'},
 mingalarpar:{database:'mingalarpar',project:'mingalarpartaxi-8cfb9',package:'com.chris.mingalarpar',relay:'http://geo-relay:8094'}};
export const restrictedPrimaryPush=(env=process.env)=>env.PUSH_DELIVERY_ENABLED==='true'&&env.PUSH_TRANSPORT==='restricted-package';
export function restrictedPushConfig(env=process.env){
 const pin=pins[env.FEDERATION_TENANT];
 if(!pin||!restrictedPrimaryPush(env)||new URL(env.DATABASE_URL).pathname!=='/'+pin.database||
  env.PUSH_ANDROID_PACKAGE!==pin.package||env.FCM_RELAY_BASE!==pin.relay||env.FIREBASE_SERVICE_ACCOUNT_FILE!=='/run/firebase.json')
  throw Error('Restricted Primary push isolation is not configured');
 return pin;
}
function error(code){return Object.assign(new Error('Primary FCM delivery failed'),{code:'messaging/'+code});}
export function toRestrictedMessage(message,pin){
 if(!message||typeof message.token!=='string'||!message.token||message.token.length>4096||
  Object.keys(message).some(k=>!['token','data','android','notification'].includes(k)))throw error('invalid-argument');
 const data={};for(const [k,v] of Object.entries(message.data||{})){
  if(typeof v!=='string')throw error('invalid-argument');data[k]=v;
 }
 const input=message.android||{};
 if(Object.keys(input).some(k=>!['priority','ttl','collapseKey','restrictedPackageName'].includes(k))||
  input.restrictedPackageName&&input.restrictedPackageName!==pin.package)throw error('invalid-argument');
 const android={restricted_package_name:pin.package,priority:String(input.priority||'high').toUpperCase()};
 if(!['HIGH','NORMAL'].includes(android.priority))throw error('invalid-argument');
 if(input.ttl!==undefined){if(!Number.isSafeInteger(input.ttl)||input.ttl<0||input.ttl>2419200000)throw error('invalid-argument');android.ttl=(input.ttl/1000)+'s';}
 if(input.collapseKey!==undefined){if(typeof input.collapseKey!=='string')throw error('invalid-argument');android.collapse_key=input.collapseKey;}
 const output={token:message.token,data,android};
 if(message.notification){
  if(Object.keys(message.notification).some(k=>!['title','body','imageUrl'].includes(k))||Object.values(message.notification).some(v=>typeof v!=='string'))throw error('invalid-argument');
  const {title,body,imageUrl}=message.notification;output.notification={...(title!==undefined?{title}:{}),...(body!==undefined?{body}:{}),...(imageUrl?{image:imageUrl}:{})};
 }
 return output;
}
export function createPrimarySender({env=process.env,fetcher=fetch,readCredential=()=>JSON.parse(fs.readFileSync(env.FIREBASE_SERVICE_ACCOUNT_FILE))}={}){
 const pin=restrictedPushConfig(env),credential=readCredential();
 if(credential.project_id!==pin.project||credential.type!=='service_account'||!String(credential.client_email).endsWith('@'+pin.project+'.iam.gserviceaccount.com'))
  throw Error('Primary Firebase credential project mismatch');
 let cached=null,pending=null;
 async function accessToken(){
  if(cached&&cached.until>Date.now()+60000)return cached.token;
  if(pending)return pending;
  pending=(async()=>{
   const now=Math.floor(Date.now()/1000),encode=v=>Buffer.from(JSON.stringify(v)).toString('base64url');
   const unsigned=encode({alg:'RS256',typ:'JWT'})+'.'+encode({iss:credential.client_email,scope:'https://www.googleapis.com/auth/firebase.messaging',
    aud:'https://oauth2.googleapis.com/token',iat:now,exp:now+3600});
   const assertion=unsigned+'.'+crypto.sign('RSA-SHA256',Buffer.from(unsigned),credential.private_key).toString('base64url');
   const r=await fetcher(pin.relay+'/token',{method:'POST',redirect:'error',signal:AbortSignal.timeout(8000),headers:{'Content-Type':'application/x-www-form-urlencoded'},
    body:new URLSearchParams({grant_type:'urn:ietf:params:oauth:grant-type:jwt-bearer',assertion}).toString()});
   if(!r.ok)throw error('authentication-error');const v=await r.json();
   if(typeof v.access_token!=='string'||!Number.isFinite(v.expires_in)||v.expires_in<60)throw error('authentication-error');
   cached={token:v.access_token,until:Date.now()+Math.min(v.expires_in,3600)*1000};return cached.token;
  })();try{return await pending;}finally{pending=null;}
 }
 return {async send(message){
  const payload=toRestrictedMessage(message,pin),token=await accessToken();
  const r=await fetcher(pin.relay+'/fcm',{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
   headers:{'Content-Type':'application/json',Authorization:'Bearer '+token},body:JSON.stringify({message:payload})});
  let v;try{v=await r.json();}catch{throw error('server-unavailable');}
  if(!r.ok){
   const reason=v.error?.details?.find(d=>typeof d.errorCode==='string')?.errorCode;
   if(r.status===401)cached=null;
   // A package mismatch is NOT an invalid/stale token. Never purge copied
   // production tokens merely because this Primary package restriction rejected it.
   throw error(reason==='UNREGISTERED'?'registration-token-not-registered':reason==='SENDER_ID_MISMATCH'?'mismatched-credential':r.status===429?'quota-exceeded':'delivery-rejected');
  }
  if(typeof v.name!=='string'||!v.name.startsWith('projects/'+pin.project+'/messages/'))throw error('invalid-response');return v.name;
 }};
}
