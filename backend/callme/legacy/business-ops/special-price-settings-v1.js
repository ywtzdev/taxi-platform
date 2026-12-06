import {SPECIAL_SETTINGS_COLLECTION as C,SPECIAL_SETTINGS_ID as ID,SPECIAL_SETTINGS_MAX_BYTES,SpecialPriceError,requireSpecialSettingsAdmin,parseSpecialSettings,validateSpecialPriceSessions,validateSpecialPriceSession,validateCustomerOfferTimeout} from './special-price-policy-v1.js';
export async function readSpecialSettingsInternal(api,transactionId=''){return parseSpecialSettings(await api.maybeGet(C,ID,transactionId))}
export async function readSpecialSettings(api,actor){requireSpecialSettingsAdmin(actor);return readSpecialSettingsInternal(api)}
export async function mutateSpecialSettings(api,actor,body,kind){
 requireSpecialSettingsAdmin(actor);
 if(!Number.isSafeInteger(body.expectedRevision)||body.expectedRevision<0)throw new SpecialPriceError('Settings revision required','SPECIAL_SETTINGS_STALE',409);
 const tx=await api.createTransaction();let committed=false;
 try{
  const row=await api.maybeGet(C,ID,tx.$id),current=parseSpecialSettings(row);
  if(current.revision!==body.expectedRevision)throw new SpecialPriceError('Settings changed; refresh and try again','SPECIAL_SETTINGS_STALE',409);
  let sessions=current.sessions,seconds=current.customerOfferTimeoutSeconds;
  if(kind==='save'){
   const session=validateSpecialPriceSession(body.session),found=sessions.some(s=>s.id===session.id);
   sessions=validateSpecialPriceSessions(found?sessions.map(s=>s.id===session.id?session:s):[...sessions,session]);
  }else if(kind==='delete'){
   if(typeof body.id!=='string'||!sessions.some(s=>s.id===body.id))throw new SpecialPriceError('Session no longer exists','SPECIAL_SESSION_NOT_FOUND',404);
   sessions=sessions.filter(s=>s.id!==body.id);
  }else if(kind==='timeout')seconds=validateCustomerOfferTimeout(body.seconds);
  else throw new SpecialPriceError('Settings action invalid');
  const revision=current.revision+1;if(!Number.isSafeInteger(revision))throw new SpecialPriceError('Settings revision exceeds supported range');
  const payloadJson=JSON.stringify({sessions,customerOfferTimeoutSeconds:seconds});
  if(Buffer.byteLength(payloadJson)>SPECIAL_SETTINGS_MAX_BYTES)throw new SpecialPriceError('Settings are too large');
  const data={revision,payloadJson};
  if(row)await api.update(C,ID,data,tx.$id);else await api.create(C,ID,data,tx.$id);
  await api.commit(tx.$id);committed=true;
  return {revision,sessions,customerOfferTimeoutSeconds:seconds};
 }catch(e){
  if(e.status===409||e.code===409){if(e instanceof SpecialPriceError)throw e;throw new SpecialPriceError('Settings changed; refresh and try again','SPECIAL_SETTINGS_STALE',409)}
  throw e;
 }finally{if(!committed)try{await api.rollback(tx.$id)}catch{}}
}
