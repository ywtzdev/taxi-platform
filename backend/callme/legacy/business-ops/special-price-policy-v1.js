import crypto from 'node:crypto';
export const SPECIAL_SETTINGS_COLLECTION='OrderSpecialSettingsV1';
export const SPECIAL_SETTINGS_ID='config';
export const SPECIAL_SETTINGS_MAX_BYTES=32768;
export class SpecialPriceError extends Error {
 constructor(message,publicCode='SPECIAL_PRICE_INVALID',status=400){super(message);this.publicCode=publicCode;this.status=status;}
}
const fail=(message,code,status)=>{throw new SpecialPriceError(message,code,status)};
export function requireSpecialSettingsAdmin(actor){
 const role=String(actor?.role||'').replace(/[ _]/g,'').toLowerCase();
 if(!['admin','superadmin','adminrole','superadminrole'].includes(role))fail('Admin / SuperAdmin only','SPECIAL_SETTINGS_FORBIDDEN',403);
}
export function validateCustomerOfferTimeout(value=10){
 if(typeof value!=='number'||!Number.isInteger(value)||value<1||value>60)fail('Response time must be 1–60 whole seconds','CUSTOMER_OFFER_TIMEOUT_INVALID');
 return value;
}
export function validateSpecialPriceSession(input){
 if(!input||typeof input!=='object'||typeof input.id!=='string'||!/^[a-zA-Z0-9_-]{1,36}$/.test(input.id))fail('Session ID invalid');
 const {startAtMs,endAtMs,amountKs}=input;
 if(!Number.isSafeInteger(startAtMs)||!Number.isSafeInteger(endAtMs)||startAtMs<0||endAtMs<=startAtMs||endAtMs>8640000000000000)fail('Start and end date/time invalid');
 if(typeof amountKs!=='number'||!Number.isSafeInteger(amountKs)||amountKs<0||amountKs>100000000)fail('Amount must be whole Ks within the supported fare range');
 if(!Array.isArray(input.types)||input.types.length>3||input.types.some(x=>!['CUSTOMER','APP','MANUAL'].includes(x))||new Set(input.types).size!==input.types.length)fail('Order categories invalid');
 return {id:input.id,startAtMs,endAtMs,types:[...input.types].sort(),amountKs};
}
export function validateSpecialPriceSessions(input){
 if(!Array.isArray(input)||input.length>64)fail('At most 64 saved sessions are supported');
 const sessions=input.map(validateSpecialPriceSession),ids=new Set();
 for(const s of sessions){if(ids.has(s.id))fail('Duplicate session ID');ids.add(s.id)}
 for(let i=0;i<sessions.length;i++)for(let j=i+1;j<sessions.length;j++){
  const a=sessions[i],b=sessions[j];
  if(a.amountKs>0&&b.amountKs>0&&a.types.some(t=>b.types.includes(t))&&a.startAtMs<b.endAtMs&&b.startAtMs<a.endAtMs)fail('Sessions overlap for the same order category','SPECIAL_PRICE_OVERLAP',409);
 }
 return sessions;
}
export function specialPriceAt(input,type,timeMs,version=0){
 if(!['CUSTOMER','APP','MANUAL'].includes(type)||!Number.isSafeInteger(timeMs))fail('Pricing category/time invalid');
 const matches=validateSpecialPriceSessions(input).filter(s=>s.amountKs>0&&s.types.includes(type)&&s.startAtMs<=timeMs&&timeMs<s.endAtMs);
 if(matches.length>1)fail('Ambiguous special price','SPECIAL_PRICE_OVERLAP',409);
 const s=matches[0];return {amountKs:s?.amountKs||0,sessionId:s?.id||'',version};
}
export function specialPriceFingerprint(capture){return crypto.createHash('sha256').update(JSON.stringify(capture)).digest('hex')}
export function parseSpecialSettings(row){
 if(!row)return {revision:0,sessions:[],customerOfferTimeoutSeconds:10};
 if(!Number.isSafeInteger(row.revision)||row.revision<0)fail('Settings revision invalid','SPECIAL_SETTINGS_CORRUPT',409);
 let p;try{p=JSON.parse(row.payloadJson)}catch{fail('Settings payload invalid','SPECIAL_SETTINGS_CORRUPT',409)}
 return {revision:row.revision,sessions:validateSpecialPriceSessions(p.sessions),customerOfferTimeoutSeconds:validateCustomerOfferTimeout(p.customerOfferTimeoutSeconds)};
}
