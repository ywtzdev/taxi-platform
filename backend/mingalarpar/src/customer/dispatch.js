// Mingalarpar Customer bookings only. Native Staff/Driver dispatch remains in the captured functions.
import crypto from 'node:crypto';
const text=v=>String(v??'').trim();
const role=v=>text(v).replace(/[\s_-]/g,'').toLowerCase().replace(/role$/,'');
const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
export const openCustomer=o=>o?.customerPortalOrder===true&&Number(o.dispatchRevision)===1&&o.iceOrder!==true&&!o.dispatchHasClaim&&!o.acceptedBy&&!o.acceptedById&&['','pending','available','active','new'].includes(text(o.status).toLowerCase());
export const offerId=(orderId,userId)=>'sdo_'+crypto.createHash('sha256').update(`${orderId}:${userId}`).digest('hex').slice(0,30);
export function vehicleEligible(required,actual){
 const r=text(required).toUpperCase().replace(/[\s/+-]+/g,'_'),a=text(actual).toUpperCase();
 // Preserve Mingalarpar's existing Customer vehicle groups, including Others' wider eligibility.
 return ['EV','FIELDER','EV_FIELDER','EVFIELDER'].includes(r)?['EV','FIELDER'].includes(a):r==='OTHERS'&&['EV','FIELDER','OTHERS'].includes(a);
}
export function distanceMeters(a,b){const rad=Math.PI/180,dlat=(b.lat-a.lat)*rad,dlng=(b.lng-a.lng)*rad;const h=Math.sin(dlat/2)**2+Math.cos(a.lat*rad)*Math.cos(b.lat*rad)*Math.sin(dlng/2)**2;return 6371000*2*Math.asin(Math.sqrt(Math.min(1,Math.max(0,h))));}
export function chooseCandidate(order,accounts,locations,offers,busy,now){
 const gps=new Map(),excluded=new Set((order.excludedDriverIds||[]).map(text));
 for(const p of locations){const age=now-Number(p.lastUpdated);if(!p.phone||role(p.role)==='offline'||!Number.isFinite(age)||age< -30000||age>120000||!Number.isFinite(p.lat)||!Number.isFinite(p.lng)||Math.abs(p.lat)>90||Math.abs(p.lng)>180||p.lat===0&&p.lng===0)continue;const old=gps.get(p.phone);if(!old||Number(p.lastUpdated)>Number(old.lastUpdated))gps.set(p.phone,p);}
 const used=new Set(offers.filter(o=>!['STAFF','GLOBAL_READY'].includes(text(o.wave).toUpperCase())).map(o=>text(o.userId))),busyIds=new Set(busy.flatMap(o=>[o.acceptedById,o.acceptedBy]));
 const center={lat:Number(order.dispatchCenterLat),lng:Number(order.dispatchCenterLng)};
 if(!Number.isFinite(center.lat)||!Number.isFinite(center.lng)||Math.abs(center.lat)>90||Math.abs(center.lng)>180||center.lat===0&&center.lng===0)return null;
 const unique=new Map();
 for(const a of accounts){if(!a.userId||!['driver','admin','monitor','superadmin'].includes(role(a.role))||Number(a.bannedUntil||0)>now||a.userId===order.creatorId||a.phone===order.createdBy||excluded.has(a.userId)||excluded.has(a.phone)||used.has(a.userId)||busyIds.has(a.userId)||busyIds.has(a.phone)||!gps.has(a.phone)||!vehicleEligible(order.requestedVehicleClass,a.vehicleClass))continue;const p=gps.get(a.phone);if(!unique.has(a.userId))unique.set(a.userId,{...a,distance:distanceMeters(center,p)});}
 return [...unique.values()].sort((a,b)=>a.distance-b.distance||a.userId.localeCompare(b.userId))[0]||null;
}
export function offerWindow(order,seconds,offeredAt){
 const voice=text(order.audioBase64)!=='';const reported=Number(order.audioDurationMs);
 const audio=voice?(Number.isFinite(reported)&&reported>0?Math.min(15000,Math.floor(reported)):15000):0;
 const acceptNotBefore=offeredAt+audio+3000;
 return {acceptNotBefore,expiresAt:acceptNotBefore+seconds*1000,audioDurationMs:audio};
}
export async function enqueueCustomerDispatch(client,order){
 if(!openCustomer(order))return;
 const scheduled=['D1S','D1S_WAIT'].includes(order.dispatchWave),seconds=Number(order.customerOfferTimeoutSeconds)||10;
 const current=order.dispatchWave==='D1S'?(await client.query(`SELECT max("expiresAt") AS expiry FROM app."DispatchOffer" WHERE "orderId"=$1 AND status='OFFERED' AND wave='D1S'`,[order.$id])).rows[0]:null;
 const at=scheduled?(order.dispatchWave==='D1S'?Number(current?.expiry)||offerWindow(order,seconds,Number(order.dispatchStartedAt)).expiresAt:Number(order.dispatchStartedAt)+seconds*1000):Date.now();
 await client.query(`INSERT INTO jobs(kind,payload,run_at,dedupe_key) VALUES('customer_dispatch',$1,$2,$3) ON CONFLICT(dedupe_key) DO NOTHING`,[{orderId:order.$id},new Date(at),`customer-dispatch:${order.$id}:${order.dispatchWave||'initial'}:${order.dispatchStartedAt||0}`]);
}
export async function dispatchStep(ctx,orderId,now=Date.now()){
 const {client,em}=ctx;const locked=await client.query('SELECT 1 FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[orderId]);if(!locked.rowCount)return {stopped:true};
 const order=await em.get('RideOrder',orderId);if(!openCustomer(order)||(await client.query('SELECT 1 FROM app."DispatchClaim" WHERE "orderId"=$1 LIMIT 1',[orderId])).rowCount)return {stopped:true};
 const offers=(await client.query('SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1',[orderId])).rows;
 const active=offers.find(o=>o.status==='OFFERED'&&o.wave==='D1S'&&Number(o.expiresAt)>now);
 if(active)return {waiting:true,userId:active.userId,expiresAt:Number(active.expiresAt)};
 for(const offer of offers)if(offer.status==='OFFERED')await em.update('DispatchOffer',offer.$id,{status:'EXPIRED'});
 const [accounts,locations,busy]=await Promise.all([client.query('SELECT * FROM app."UserAccount"'),client.query('SELECT * FROM app."ActiveDriverLocation"'),client.query(`SELECT "acceptedById","acceptedBy" FROM app."RideOrder" WHERE status IN ('accepted','assigned','in_progress','started','driving') AND "isManualTrip" IS NOT TRUE`)]);
 const chosen=chooseCandidate(order,accounts.rows,locations.rows,offers,busy.rows,now);
 const settings=(await client.query('SELECT offer_seconds FROM customer_dispatch_settings WHERE singleton=true')).rows[0];const seconds=Number(settings?.offer_seconds||10);
 if(!chosen){await em.update('RideOrder',orderId,{dispatchWave:'D1S_WAIT',dispatchStartedAt:now,customerOfferTimeoutSeconds:seconds});return {waitingForEligibleDriver:true};}
 const id=offerId(orderId,chosen.userId),window=offerWindow(order,seconds,now);const data={orderId,userId:chosen.userId,phone:chosen.phone,wave:'D1S',distanceMeters:Math.round(chosen.distance),isVip:false,offeredAt:now,audioDurationMs:window.audioDurationMs,acceptNotBefore:window.acceptNotBefore,revealNotBefore:window.acceptNotBefore,expiresAt:now+60000,customerAudioCompletedAt:0,status:'OFFERED'};
 if(offers.some(o=>o.$id===id))await em.update('DispatchOffer',id,data);else await em.create('DispatchOffer',id,data);
 await em.update('RideOrder',orderId,{dispatchWave:'D1S',dispatchStartedAt:now,customerOfferTimeoutSeconds:seconds,alertExpiresAt:Math.max(Number(order.alertExpiresAt)||0,now+120000)});
 await client.query(`INSERT INTO jobs(kind,payload,dedupe_key) VALUES('customer_offer_push',$1,$2) ON CONFLICT(dedupe_key) DO NOTHING`,[{orderId,userId:chosen.userId,offeredAt:now},`customer-offer:${orderId}:${chosen.userId}:${now}`]);
 return {offered:1,userId:chosen.userId,expiresAt:data.expiresAt};
}
export async function validateCustomerCommand(ctx,actor,body){
 const action=text(body.action).toUpperCase();
 if(action==='CREATE_ORDER'&&role(actor?.role)==='customer'){
  const d=body.orderData||{},vehicle=text(d.requestedVehicleClass).toUpperCase();
  if(!['EV','FIELDER','EV_FIELDER','EVFIELDER','OTHERS'].includes(vehicle))fail(400,'VEHICLE_CLASS_REQUIRED','Choose a vehicle class');
  const hasDestination=Number.isFinite(d.dropoffLat)&&Number.isFinite(d.dropoffLng)&&!(d.dropoffLat===0&&d.dropoffLng===0);
  if(!hasDestination&&!text(d.customerNote)&&!text(d.audioBase64))fail(400,'CUSTOMER_BOOKING_DETAILS_REQUIRED','A start-only booking requires a text note or voice recording');
 }
 if(action==='ACCEPT_ORDER'){
  const order=await ctx.em.get('RideOrder',text(body.orderId));if(order.customerPortalOrder!==true)return;
  await ctx.client.query('SELECT 1 FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[order.$id]);
  const latest=await ctx.em.get('RideOrder',order.$id);const offer=(await ctx.client.query('SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2',[order.$id,actor.userId])).rows[0];
  if(!offer||offer.status!=='OFFERED'||offer.wave!=='D1S'||Number(offer.expiresAt)<=Date.now()||Number(offer.offeredAt)!==Number(latest.dispatchStartedAt))fail(409,'CUSTOMER_OFFER_EXPIRED','This exclusive offer has expired or belongs to another driver');
  if(!Number(offer.customerAudioCompletedAt))fail(409,'CUSTOMER_AUDIO_CONFIRMATION_REQUIRED','Finish the order presentation before accepting');
 }
}
const admin=actor=>{if(!['admin','superadmin'].includes(role(actor.role)))fail(403,'ADMIN_REQUIRED','Admin or SuperAdmin required');};
async function getSettings(ctx,actor){admin(actor);const r=(await ctx.client.query('SELECT offer_seconds,revision FROM customer_dispatch_settings WHERE singleton=true')).rows[0];return {customerOfferTimeoutSeconds:Number(r.offer_seconds),revision:Number(r.revision)};}
async function updateSettings(ctx,actor,body){admin(actor);const seconds=Number(body.seconds);if(!Number.isInteger(seconds)||seconds<1||seconds>60)fail(400,'CUSTOMER_TIMEOUT_INVALID','Customer offer timeout must be 1–60 seconds');if(!Number.isSafeInteger(body.expectedRevision))fail(400,'SETTINGS_REVISION_REQUIRED','Refresh settings first');const r=await ctx.client.query('UPDATE customer_dispatch_settings SET offer_seconds=$1,revision=revision+1 WHERE singleton=true AND revision=$2 RETURNING revision',[seconds,body.expectedRevision]);if(!r.rowCount)fail(409,'CUSTOMER_SETTINGS_STALE','Settings changed; refresh and retry');return getSettings(ctx,actor);}
// The phone confirms actual playback completion, then the server opens +3 seconds and starts the full offer window.
// A silent/unreachable phone gets at most 60 seconds to complete presentation; it cannot hold the queue forever.
async function audioComplete(ctx,actor,body){
 const id=text(body.orderId);if(!id||id.length>128)fail(400,'ORDER_ID_REQUIRED','orderId is required');
 await ctx.client.query('SELECT 1 FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[id]);
 const o=await ctx.em.get('RideOrder',id),now=Date.now();
 const f=(await ctx.client.query('SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2',[id,actor.userId])).rows[0];
 if(!openCustomer(o)||!f||f.phone!==actor.phone||f.wave!=='D1S'||f.status!=='OFFERED'||Number(f.expiresAt)<=now||Number(f.offeredAt)!==Number(o.dispatchStartedAt))fail(409,'CUSTOMER_OFFER_EXPIRED','This offer has expired');
 if(!Number(f.customerAudioCompletedAt)){
  const acceptNotBefore=Math.max(Number(f.acceptNotBefore)||0,now+3000),expiresAt=acceptNotBefore+(Number(o.customerOfferTimeoutSeconds)||10)*1000;
  await ctx.em.update('DispatchOffer',f.$id,{customerAudioCompletedAt:now,acceptNotBefore,revealNotBefore:acceptNotBefore,expiresAt});
  await ctx.client.query(`INSERT INTO jobs(kind,payload,run_at,dedupe_key) VALUES('customer_dispatch',$1,$2,$3) ON CONFLICT(dedupe_key) DO NOTHING`,[{orderId:id},new Date(expiresAt),`customer-window:${id}:${f.offeredAt}:${expiresAt}`]);
  Object.assign(f,{customerAudioCompletedAt:now,acceptNotBefore,expiresAt});
 }
 return {orderId:id,serverNow:now,acceptNotBefore:Number(f.acceptNotBefore),expiresAt:Number(f.expiresAt),customerAudioCompletedAt:Number(f.customerAudioCompletedAt)};
}
export const CUSTOMER_DISPATCH_HANDLERS={CUSTOMER_DISPATCH_SETTINGS_GET:getSettings,CUSTOMER_DISPATCH_SETTINGS_UPDATE:updateSettings,CUSTOMER_OFFER_AUDIO_COMPLETE:audioComplete};

export async function decorateCustomerOffers(body,response,runNative,legacy){
 if(String(body.action).toUpperCase()!=='DISPATCH_MY_OFFERS'||response.status>=400||!response.body?.ok)return;
 const list=response.body.result?.offers||[],ids=list.map(i=>text(i.orderId));if(!ids.length)return;
 const rows=await runNative(async ctx=>{const actor=await legacy().actorFromSession(ctx.api,body);return (await ctx.client.query('SELECT * FROM app."DispatchOffer" WHERE "userId"=$1 AND "orderId"=ANY($2::text[])',[actor.userId,ids])).rows;});
 const m=new Map(rows.map(r=>[r.orderId,r])),now=Date.now();
 response.body.result.offers=list.filter(i=>{const f=m.get(i.orderId);return f?.wave!=='D1S'||f.status==='OFFERED'&&Number(f.expiresAt)>now;}).map(i=>{const f=m.get(i.orderId);return f?.wave==='D1S'?{...i,expiresAt:Number(f.expiresAt),customerAudioCompletedAt:Number(f.customerAudioCompletedAt)||0,serverNow:now}:i;});
}


export async function decorateCustomerViews(body,response,runNative,legacy){
 if(String(body.action).toUpperCase()!=='CUSTOMER_ORDERS_PAGE'||response.status>=400||!response.body?.ok)return response;
 const items=response.body.result?.items||[],ids=items.map(i=>String(i.id||i.$id||''));if(!ids.length)return response;
 const rows=await runNative(async ctx=>{const actor=await legacy().actorFromSession(ctx.api,body);return (await ctx.client.query('SELECT "$id","customerDemandFare" FROM app."RideOrder" WHERE "creatorId"=$1 AND "$id"=ANY($2::text[])',[actor.userId,ids])).rows;});
 const values=new Map(rows.map(r=>[r.$id,Number(r.customerDemandFare)||0]));for(const item of items)if(values.has(String(item.id||item.$id)))item.customerDemandFare=values.get(String(item.id||item.$id));return response;
}

export async function recoverCustomerDispatch(ctx){
 const orders=(await ctx.client.query(`SELECT * FROM app."RideOrder" WHERE "customerPortalOrder" IS TRUE AND "dispatchRevision"=1 AND "iceOrder" IS NOT TRUE AND coalesce("dispatchHasClaim",false)=false AND coalesce("acceptedBy",'')='' AND coalesce("acceptedById",'')='' AND status IN ('pending','available','new','active')`)).rows;
 for(const order of orders)await enqueueCustomerDispatch(ctx.client,order);return {reconciled:orders.length};
}
