import {rideStageOf} from './stage.js';
import crypto from 'node:crypto';
import {Federation,fail,uuid,terminal} from './engine.js';
import {createNetwork} from './network.js';
import {commissionTerms,termsOf,fareKsOf,completedDestination,completedOrigin,recordCancelPenalty,receiveSettlement,pumpSettlement} from './commission.js';
import {
 CANCEL_CHOICE,COMPENSATION_KS,normalizeChoice,isLockedRideStage,displayIdOf,
 assertNotArrivedOrDeparted,readLiveCommissionPlan,findUserAccount,lockAccountsById,
 applyCreatorPenaltyDebit,applyDriverCancelFinance,emitCancelNotifications,cancelPendingOffers,
} from '../native/order-cancel.js';
let runtime=null;
let acceptsInFlight=0;
export const federationEnabled=()=>process.env.FEDERATION_ENABLED==='true';
export const federation=()=>runtime;
const cleanRole=value=>String(value||'').toLowerCase().replace(/[ _-]/g,'');
const label=tenant=>tenant==='callme'?'CallMe':'Mingalarpar';
const staff=actor=>['admin','monitor','superadmin'].includes(cleanRole(actor.role));
const fields=['transferId','transferDirection','transferOrigin','transferDestination','transferStatus','transferRideStage','transferCreatorPhone','transferDriverPhone'];
const receiptFields=['driverName','driverPhone','driverId','carNo','startPoint','endPoint','distance','cost','date','timestamp','startTime','endTime','waitingFare','distanceFare','isDongOrder','dongPrice','visibleOrderId','orderDisplayIdV2','demandFare','totalExtraChargesFare','extraChargesMap','extraChargesRemovedMap','fareAuditJson','startLat','startLng','endLat','endLng','routePath','locations','minusStops','minusDemandFare','serviceFee','customServiceFee','appCommission','isAdminOrder','adminOrderCommission','domeFee','isManualTrip','settlementVersion','orderIdSchemeVersion'];
const safeFields=['customerName','customerPhone','pickupAddress','dropoffAddress','mapLink','pickupMapLink','dropoffMapLink','audioBase64',
 'pickupLat','pickupLng','dropoffLat','dropoffLng','isDongOrder','dongPrice','dispatchType','dispatchCenterLat','dispatchCenterLng',
 'dispatchCenterName','dispatchCenterSource','dispatchCenterRef','audioDurationMs','requestedVehicleClass','customerNote'];
const bases={callme:'https://callme.kaitykoko.net',mingalarpar:'https://api.kaitykoko.net'};
function mediaReference(value,tenant){
 if(typeof value!=='string')return null;
 try{const url=new URL(value),base=new URL(bases[tenant]);
  if(url.origin!==base.origin)return null;
  const prefix=base.pathname.replace(/\/+$/,'')+'/v1/storage/buckets/';if(!url.pathname.startsWith(prefix))return null;
  const tail=url.pathname.slice(prefix.length).split('/').map(decodeURIComponent);
  if(tail.length<3||tail[1]!=='files'||!['pickup_media_bucket','AppGuideUsageImageV1'].includes(tail[0])||!/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(tail[2]))return null;
  return {bucket:tail[0],id:tail[2]};
 }catch{return null;}
}
export async function initializeFederation({em,pool,runNative,legacy,als}){
 if(!federationEnabled())return null;
 if(runtime)return runtime;
 const tenant=process.env.FEDERATION_TENANT,peer=tenant==='callme'?'mingalarpar':'callme';
 const db=new URL(process.env.DATABASE_URL).pathname.slice(1);
 if(!((tenant==='callme'&&db==='callme')||(tenant==='mingalarpar'&&db==='mingalarpar')||
   process.env.FEDERATION_LOCAL_TEST==='true'&&db.endsWith('_test')))throw Error('Federation requires this company primary database');
 const transaction=fn=>runNative(fn,{isolation:'READ COMMITTED',maxAttempts:3});
 const network=createNetwork({tenant,peer,pool,secret:process.env.FEDERATION_HMAC_SECRET,url:process.env.FEDERATION_PEER_URL});
 // Add optional sidecar projection fields without modifying captured legacy code.
 if(process.env.FEDERATION_MIGRATE_SCHEMA==='true')await transaction(async ctx=>{
  await ctx.client.query("SELECT pg_advisory_xact_lock(hashtextextended('federation-schema',0))");
  for(const field of fields){
   await ctx.client.query('ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "'+field+'" varchar(128)');
   await ctx.client.query(`UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||$2::jsonb)
    WHERE collection='RideOrder' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'=$1)`,
    [field,JSON.stringify([{key:field,type:'string',status:'available',required:false,array:false,size:128,default:null}])]);
  }
  await ctx.client.query('ALTER TABLE app."ChatMessage" ADD COLUMN IF NOT EXISTS "transferId" varchar(128)');
  await ctx.client.query(`UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||$1::jsonb)
   WHERE collection='ChatMessage' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'='transferId')`,
   [JSON.stringify([{key:'transferId',type:'string',status:'available',required:false,array:false,size:128,default:null}])]);
 });
 await em.load();
 for(const field of fields)if(!em.col('RideOrder').attrs.has(field))throw Error('Federation projection migration is required');
 if(!em.col('ChatMessage').attrs.has('transferId'))throw Error('Federation chat migration is required');
 const internal=fn=>als.run({...als.getStore(),federationInternal:true},fn);
 const filtered=(c,data)=>Object.fromEntries(Object.entries(data).filter(([key])=>em.col(c).attrs.has(key)));
 async function allowMedia(ctx,row,data){
  for(const value of Object.values(data)){
   const ref=mediaReference(value,tenant);if(!ref)continue;
   // Existence/ownership/reference validation already ran on the native public
   // write. The transfer grants access only to this explicit immutable file ID.
   await em.fileGet(ref.bucket,ref.id);
   await ctx.client.query('INSERT INTO federation_media_acl VALUES($1,$2,$3) ON CONFLICT DO NOTHING',[row.id,ref.bucket,ref.id]);
  }
 }
 function incomingMedia(row,data){
  return Object.fromEntries(Object.entries(data).map(([key,value])=>{
   const ref=mediaReference(value,peer);
   return [key,ref?bases[tenant]+'/v1/federation/media/'+row.id+'/'+ref.bucket+'/'+ref.id:value];
  }));
 }
 async function queueChat(ctx,row,doc){
  if(doc.chatCategory!=='private_messages')return;
  if(String(doc.type||'').trim().toLowerCase()==='admin_connect_request')return;
  await allowMedia(ctx,row,doc);
  const data=Object.fromEntries(['customId','senderId','senderName','senderPhone','senderRole','text','message','imageBase64','audioBase64','timestamp','type','isRead']
   .filter(key=>doc[key]!==undefined).map(key=>[key,doc[key]]));
  if(doc.senderId==='system'&&['driver_arrived','trip_departed'].includes(doc.type)&&row.local_role==='destination')
   await runtime.engine.progress(ctx,row,row.state,{rideStage:doc.type==='driver_arrived'?'arrived':'departed'});
  const isStaffMsg=doc.senderId!=='system'&&staff({role:doc.senderRole});
  await runtime.engine.enqueue(ctx,row,'chat',{transferId:row.id,messageId:doc.$id,message:data,system:doc.senderId==='system',staff:isStaffMsg});
 }
 const adapter={
  order:(_ctx,id)=>em.get('RideOrder',id),
  async creator(ctx,order,actor){
   if(order.creatorId===actor.userId||order.createdBy===actor.phone)return {id:actor.userId,phone:actor.phone,name:actor.name||actor.userId,role:actor.role};
   for(const collection of ['UserAccount','Customer']){
    if(!em.schema.has(collection))continue;
    const result=await ctx.client.query('SELECT * FROM app."'+collection+'" WHERE "userId"=$1 OR phone=$2 LIMIT 2',[order.creatorId,order.createdBy]);
    if(result.rowCount===1){const a=result.rows[0];return {id:a.userId,phone:a.phone,name:a.name||a.userId,role:a.role||'Customer'};}
   }
   fail(409,'TRANSFER_CREATOR_UNRESOLVED','The original creator identity could not be verified');
  },
  async exportOrder(ctx,order,creator,body={}){
   const data=Object.fromEntries(safeFields.filter(k=>order[k]!==undefined).map(k=>[k,order[k]]));
   const origType=String(order.dispatchType||'GLOBAL').trim().toUpperCase();
   const reqType=String(body?.dispatchType||'').trim().toUpperCase();
   const effectiveType=(origType==='DISTANCE'||reqType==='DISTANCE')?'DISTANCE':'GLOBAL';
   data.dispatchType=effectiveType;
   if(effectiveType==='DISTANCE'){
    const validCoord=(lat,lng)=>Number.isFinite(lat)&&Number.isFinite(lng)&&Math.abs(lat)<=90&&Math.abs(lng)<=180&&!(lat===0&&lng===0);
    const bodyLat=Number(body?.dispatchCenterLat??body?.pickupLat??0);
    const bodyLng=Number(body?.dispatchCenterLng??body?.pickupLng??0);
    const useBody=validCoord(bodyLat,bodyLng);
    const centerLat=useBody?bodyLat:Number(order.dispatchCenterLat||order.pickupLat||0);
    const centerLng=useBody?bodyLng:Number(order.dispatchCenterLng||order.pickupLng||0);
    if(!validCoord(centerLat,centerLng)){
     fail(400,'TRANSFER_PICKUP_REQUIRED','Distance Order လွှဲရန် စမှတ် (Pickup Location) ထည့်သွင်းရန် လိုအပ်ပါသည်။');
    }
    data.dispatchCenterLat=centerLat;
    data.dispatchCenterLng=centerLng;
    data.pickupLat=centerLat;
    data.pickupLng=centerLng;
    const centerName=String((useBody?body?.dispatchCenterName:'')||order.dispatchCenterName||order.pickupAddress||'').trim();
    if(centerName)data.dispatchCenterName=centerName;
    const centerSource=String((useBody?body?.dispatchCenterSource:'')||order.dispatchCenterSource||(useBody?'TRANSFER_PICKUP':'')).trim();
    if(centerSource)data.dispatchCenterSource=centerSource;
    const centerRef=String((useBody?body?.dispatchCenterRef:'')||order.dispatchCenterRef||'').trim();
    if(centerRef)data.dispatchCenterRef=centerRef;
    if(!String(data.pickupAddress||'').trim()&&centerName)data.pickupAddress=centerName;
   }
   // TRANSFER_COMMISSION_V1: the origin fixes the commission by its own rules (same as its native order).
   data._commission=commissionTerms(tenant,order,creator);
   // MINGALARPAR_TRANSFER_APP_ONLY_V1: engine.start rejects customerPortalOrder before export,
   // so no Customer projection/fare special-casing is needed here anymore.
   // Destination prices/commissions & distance dispatch rules come from destination's own settings, not origin.
   return data;
  },
  async arrive(ctx,row){
   const h=legacy().federationHelpers,source=row.order_data;
   if(!h)throw Error('Missing hash-verified order-ID helpers');
   const type=String(source.dispatchType||'GLOBAL').toUpperCase()==='DISTANCE'?'DISTANCE':'GLOBAL';
   const centerLat=type==='DISTANCE'?Number(source.dispatchCenterLat||source.pickupLat||0):0;
   const centerLng=type==='DISTANCE'?Number(source.dispatchCenterLng||source.pickupLng||0):0;
   if(type==='DISTANCE'&&(!Number.isFinite(centerLat)||!Number.isFinite(centerLng)||Math.abs(centerLat)>90||Math.abs(centerLng)>180||(centerLat===0&&centerLng===0))){
    fail(400,'TRANSFER_PICKUP_REQUIRED','Distance Order transfer is missing valid pickup coordinates');
   }
   const origVehicle=String(source.requestedVehicleClass||'').trim().toUpperCase();
   const destVehicle=origVehicle==='EV'?'EV':(tenant==='callme'?'OTHERS':'FIELDER');
   const prefix=h.prefixFor(type==='DISTANCE'?'distance':'app',source.isDongOrder?'dong':'meter',type),day=h.yangonDayKey();
   const counterKey=day+':'+prefix,id=h.orderCounterDocumentId(counterKey);
   await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['order-counter:'+counterKey]);
   await ctx.client.query('SELECT "$id" FROM app."OrderIdV2Counter" WHERE "$id"=$1 FOR UPDATE',[id]);
   let counter;try{counter=await em.get('OrderIdV2Counter',id);}catch(e){if(e.status!==404)throw e;}
   const number=Number(counter?.count||0)+1;if(number>999)fail(409,'TRANSFER_ORDER_COUNTER_FULL','Destination daily order counter is full');
   if(counter)await em.update('OrderIdV2Counter',id,{count:number,updatedAt:Date.now()});
   else await em.create('OrderIdV2Counter',id,{counterKey,count:number,updatedAt:Date.now()});
   const display=prefix+String(number).padStart(3,'0');
   const operationKeyHash=crypto.createHash('sha256').update('federation:'+row.id).digest('hex');
   await em.create('OrderIdV2Reservation',h.orderReservationDocumentId(operationKeyHash),{
    operationKeyHash,displayId:display,prefix,dayKey:day,number,orderDocumentId:row.local_order_id,tripDocumentId:'',createdAt:Date.now()});
   const settings=(await em.list('AppSettings',[])).docs[0]||{};
   const data=filtered('RideOrder',{
    ...incomingMedia(row,source),customId:row.local_order_id,createdBy:row.origin+':'+row.creator.phone,
    creatorId:row.origin+':'+row.creator.id,creatorName:row.creator.name,
    status:row.state==='expired'?'cancelled':'pending',acceptedBy:'',acceptedById:'',acceptedByName:'',carNo:'',iceOrder:false,
    timestamp:Date.now(),isManualTrip:false,isScheduled:false,scheduledAt:0,visibleOrderId:display,orderDisplayIdV2:display,orderIdSchemeVersion:2,
    dispatchRevision:1,dispatchType:type,dispatchWave:'',dispatchStartedAt:Date.now(),dispatchHasClaim:false,dispatchClaimRevealAt:0,
    dispatchCenterLat:centerLat,
    dispatchCenterLng:centerLng,
    pickupLat:type==='DISTANCE'?centerLat:Number(source.pickupLat||0),
    pickupLng:type==='DISTANCE'?centerLng:Number(source.pickupLng||0),
    requestedVehicleClass:destVehicle,
    alertRevision:1,alertRequestedAt:Date.now(),alertExpiresAt:Date.now()+120000,
    appCommission:Number(settings.appCommission)||0,adminOrderCommission:0,isAdminOrder:false,serviceFee:0,customServiceFee:fareKsOf(row),domeFee:0,
    // TRANSFER_COMMISSION_DISPLAY_V1: kind + amount the accepting driver pays (shown in popup/chat info).
    transferCommissionKind:termsOf(row)?.kind||'',transferCommissionKs:termsOf(row)?(termsOf(row).kind==='CUSTOM'?termsOf(row).fareKs:termsOf(row).amountKs):0,
    customerPortalOrder:false,paymentMethod:'CASH',excludedDriverIds:[],isLocked:false,transferId:row.id,transferDirection:'in',
    transferOrigin:row.origin,transferDestination:row.destination,transferStatus:row.state,transferCreatorPhone:row.creator.phone
   });
   await internal(()=>em.create('RideOrder',row.local_order_id,data));
  },
  async project(ctx,row){
   const outgoing=row.local_role==='origin';
   const status=outgoing?(['completed','cancelled','expired'].includes(row.state)?(row.state==='expired'?'cancelled':row.state):'transferred'):
    (row.state==='expired'?'cancelled':row.state==='accepting'?'pending':row.state);
   const patch={status,transferId:row.id,transferDirection:outgoing?'out':'in',transferOrigin:row.origin,transferDestination:row.destination,
    transferStatus:row.state,transferRideStage:rideStageOf(row),transferCreatorPhone:row.creator.phone,transferDriverPhone:row.state==='accepting'?'':row.driver?.phone||''};
   if(status==='cancelled')patch.iceOrder=false;
   if(outgoing&&row.driver&&row.state!=='accepting')Object.assign(patch,{acceptedBy:row.destination+':'+row.driver.phone,
    acceptedById:row.destination+':'+row.driver.id,acceptedByName:row.driver.name,carNo:row.driver.carNo||''});
   if(outgoing&&row.state==='completed'&&row.order_data._completion)patch.cost=row.order_data._completion.cost;
   await internal(()=>em.update('RideOrder',row.local_order_id,filtered('RideOrder',patch)));
   // MINGALARPAR_ORIGIN_TRIP_HISTORY_V1: staff Trip History reads TripRecord only. A completed
   // outbound transfer left no local TripRecord, so the trip vanished from History Orders.
   // Write a projection receipt on the origin with the remote driver's id prefixed
   // (destination:id) so it never matches a local driverId/driverPhone earnings query and
   // isVerifiedSettledTrip (driverWalletSnapshotV1.driverId === driverId) stays false, i.e.
   // this row is history-only and never booked into the origin's own financial ledgers.
   if(outgoing&&row.state==='completed'&&em.schema.has('TripRecord')){
    const completion=row.order_data._completion||{},receipt=completion.receipt||{};
    const cost=Number.isSafeInteger(Number(completion.cost))?Number(completion.cost):Number(receipt.cost)||0;
    if(!((await ctx.client.query('SELECT 1 FROM app."TripRecord" WHERE "customId"=$1 LIMIT 1',[row.local_order_id])).rowCount)){
     const driverId=row.driver?row.destination+':'+row.driver.id:(receipt.driverId||'');
     const now=Date.now(),tripData=filtered('TripRecord',{
      customId:row.local_order_id,
      // driverPhone is intentionally blank: a TripRecord whose driverPhone matched a local
      // driver would surface in that driver's personal Trip History. driverId carries the
      // prefixed remote id (destination:id) for staff display instead.
      driverPhone:'',driverName:receipt.driverName||row.driver?.name||'',
      driverId,carNo:receipt.carNo||row.driver?.carNo||'',
      startPoint:receipt.startPoint??'',endPoint:receipt.endPoint??'',
      cost,date:receipt.date||new Date(now).toISOString().slice(0,10),timestamp:Number(receipt.timestamp)||now,
      startTime:Number(receipt.startTime)||0,endTime:Number(receipt.endTime)||0,
      waitingFare:Number(receipt.waitingFare)||0,distanceFare:Number(receipt.distanceFare)||0,
      isManualTrip:false,isDongOrder:receipt.isDongOrder===true,dongPrice:Number(receipt.dongPrice)||0,
      visibleOrderId:receipt.visibleOrderId||'',orderDisplayIdV2:receipt.orderDisplayIdV2||'',
      orderIdSchemeVersion:Number(receipt.orderIdSchemeVersion)||0,
      demandFare:Number(receipt.demandFare)||0,locations:Number(receipt.locations)||0,
      startLat:Number.isFinite(receipt.startLat)?receipt.startLat:0,startLng:Number.isFinite(receipt.startLng)?receipt.startLng:0,
      endLat:Number.isFinite(receipt.endLat)?receipt.endLat:0,endLng:Number.isFinite(receipt.endLng)?receipt.endLng:0,
      distance:Number.isFinite(receipt.distance)?receipt.distance:0,
      minusStops:Number(receipt.minusStops)||0,minusDemandFare:Number(receipt.minusDemandFare)||0,
      totalExtraChargesFare:Number(receipt.totalExtraChargesFare)||0,serviceFee:Number(receipt.serviceFee)||0,
      customServiceFee:Number(receipt.customServiceFee)||0,appCommission:0,isAdminOrder:false,
      adminOrderCommission:0,domeFee:0,routePath:typeof receipt.routePath==='string'?receipt.routePath:'[]',
      extraChargesMap:'{}',extraChargesRemovedMap:'{}',paymentMethod:receipt.paymentMethod||'CASH',
      pickupMapLink:receipt.pickupMapLink||'',dropoffMapLink:receipt.dropoffMapLink||'',
      requestedVehicleClass:receipt.requestedVehicleClass||'',coinAwarded:0
     });
     try{await internal(()=>em.create('TripRecord',crypto.randomUUID().replaceAll('-','').slice(0,32),tripData));}
     catch(e){if(e.status!==409)throw e;} // duplicate projection (replay) is harmless
    }
   }
   if(outgoing&&row.state==='transferring'){
    await allowMedia(ctx,row,row.order_data);
    // Close private wake-up offers (including Smart Dispatch 'OFFERED' / 'claimed' offers) so
    // already-open source phones remove the order immediately instead of leaving stale popups.
    await cancelPendingOffers(ctx,em,row.local_order_id);
   }
  },
  completedDestination:(ctx,row)=>completedDestination(ctx,em,row),
  completedOrigin:(ctx,row)=>completedOrigin(ctx,em,row,tenant),
  async cancelledOrigin(ctx,row,cancelFinance){
   if(row.order_data?._originCancelApplied===true)return row;
   const choice=normalizeChoice(cancelFinance?.choice||CANCEL_CHOICE.NO_FEE);
   const order=await em.get('RideOrder',row.local_order_id);
   const originDisplay=displayIdOf(order,row.local_order_id);
   if(choice===CANCEL_CHOICE.COMPENSATE_2000){
    const creator=await findUserAccount(ctx,em,{userId:row.creator?.id,phone:row.creator?.phone});
    if(creator){
     await lockAccountsById(ctx,[creator.$id]);
     await applyCreatorPenaltyDebit(ctx,em,{
      creator,
      orderId:row.local_order_id,
      displayId:originDisplay,
      descriptionSuffix:` (Transferred to ${label(row.destination)})`,
     });
    }
    await recordCancelPenalty(ctx,row,originDisplay,cancelFinance?.destinationDisplay||'');
   }
   const updated=await runtime.engine.change(ctx,row,'cancelled',{
    target_sequence:Math.max(Number(row.target_sequence),Number(cancelFinance?.targetSequence)||0),
    order_data:{...row.order_data,_cancelFinance:cancelFinance||{},_originCancelApplied:true},
   });
   await cancelPendingOffers(ctx,em,row.local_order_id);
   await emitCancelNotifications(ctx,em,order,cancelFinance?.actorName||'System');
   return updated;
  },
  async afterAccept(ctx,row){for(const doc of als.getStore()?.pendingFederationChats||[])await queueChat(ctx,row,doc);},
  async receiveChat(ctx,row,data){
   if(!['accepted','in_progress'].includes(row.state)&&!data.system)fail(409,'TRANSFER_CHAT_CLOSED','Private chat is not open');
   if(!data.message||typeof data.messageId!=='string'||data.messageId.length>128)fail(400,'TRANSFER_INVALID','Invalid chat message');
   const known=(await ctx.client.query('SELECT 1 FROM federation_chat WHERE sender_tenant=$1 AND message_id=$2',[peer,data.messageId])).rowCount;
   if(known)return {duplicate:true};
   const message=data.message;
   const isRemoteStaff=data.staff===true&&staff({role:message.senderRole});
   if(!data.system&&!isRemoteStaff){
    const expected=row.local_role==='origin'?row.driver:row.creator;
    if(!expected||message.senderId!==expected.id||message.senderPhone!==expected.phone)fail(403,'TRANSFER_CHAT_SENDER_DENIED','Remote sender is not an order participant');
   }else if(data.system&&message.senderId!=='system')fail(403,'TRANSFER_CHAT_SENDER_DENIED','Invalid system sender');
   const id='f'+crypto.createHash('sha256').update(peer+':'+data.messageId).digest('hex').slice(0,32);
   const remoteDisplay=isRemoteStaff?`${message.senderName||message.senderId||'Admin'} (Admin - ${label(peer)})`:message.senderId+' ('+label(peer)+')';
   const content=filtered('ChatMessage',{...incomingMedia(row,message),customId:id,channelId:row.local_order_id,chatCategory:'private_messages',transferId:row.id,
    senderId:data.system?'system':peer+':'+message.senderId,senderPhone:data.system?'':peer+':'+message.senderPhone,
    senderName:data.system?'System':remoteDisplay,senderRole:message.senderRole||(isRemoteStaff?'Admin':''),isRead:false});
   await internal(()=>em.create('ChatMessage',id,content));
   await ctx.client.query('INSERT INTO federation_chat VALUES($1,$2,$3,$4)',[row.id,data.messageId,peer,id]);return {messageId:id};
  }
 };
 const engine=new Federation({tenant,peer,pool,transaction,adapter,send:network.send});
 runtime={engine,network,pool,em,als,transaction,tenant,peer,legacy:legacy()};
 // Persistence-layer guards also cover event functions and direct document API,
 // not just the new transfer buttons. Every sidecar/outbox write shares its TX.
 for(const method of ['create','update','delete']){
  const original=em[method].bind(em);
  em[method]=async(c,id,data)=>{
   if(!['RideOrder','ChatMessage'].includes(c)||als.getStore()?.federationInternal)return original(c,id,data);
   if(!als.getStore()?.client){
    const auto=als.getStore()?.mode==='auto';
    return transaction(()=>als.run({...als.getStore(),federationAuto:auto},()=>em[method](c,id,data)));
   }
   const ctx={client:als.getStore().client};
   const key=c==='RideOrder'?id:data?.channelId;
   const row=key?(await ctx.client.query('SELECT * FROM federation_transfer WHERE local_order_id=$1 FOR UPDATE',[key])).rows[0]:null;
   if(!row)return original(c,id,data);
   if(c==='RideOrder'){
    if(method==='delete')fail(409,'TRANSFER_HISTORY_RETAINED','Transferred order history cannot be deleted');
    if(method==='update'){
     if(row.local_role==='origin'){
      // A queued event function (dispatch wave, alert, expiry) can still write after the order moved.
      // The origin row belongs to the transfer now: skip that stale write instead of failing the job
      // forever (retries -> dead-letter -> readiness alert). Requests from people are still refused.
      if(als.getStore().mode==='auto'||als.getStore().federationAuto)return em.get(c,id);
      fail(409,'TRANSFER_ORIGIN_AUTHORITY','Use the transfer action for this source order');
     }
     const status=String(data?.status||'').toLowerCase();
     if(status==='accepted'&&row.state!=='accepted'&&!als.getStore().federationAccept){
      const nativeReveal=row.state==='accepting'&&(als.getStore().mode==='auto'||als.getStore().federationAuto)&&data.acceptedById===row.driver?.id&&data.acceptedBy===row.driver?.phone&&
       (await ctx.client.query("SELECT 1 FROM federation_accept_intent WHERE id=$1 AND state='committed'",[row.order_data._acceptIntent])).rowCount===1;
      if(!nativeReveal)fail(409,'TRANSFER_CLAIM_REQUIRED','Origin confirmation and the native reveal deadline are required');
     }
     if(['pending','accepting'].includes(row.state)&&['cancelled','frozen','completed'].includes(status)){
      if(als.getStore().mode==='auto')return em.get(c,id); // origin expiry owns pending cancellation
      fail(409,'TRANSFER_ORIGIN_ONLY','Cancel an unaccepted transfer in its original app');
     }
     const result=await original(c,id,data),details={cost:result.cost,rideStage:result.distanceOver100m?'departed':result.status==='in_progress'?'started':''};
     if(status==='completed'&&em.schema.has('TripRecord')){
      const r=await ctx.client.query('SELECT to_jsonb(t) AS data FROM app."TripRecord" t WHERE "customId"=$1 AND "driverId"=$2 LIMIT 2',[id,row.driver?.id||'']);
      if(r.rowCount===1&&r.rows[0].data.settlementVersion&&Number(r.rows[0].data.cost)===Number(result.cost)){
       const trip=r.rows[0].data;
       details.receipt={id:trip.$id,...Object.fromEntries(receiptFields.filter(k=>trip[k]!==undefined).map(k=>[k,trip[k]]))};
       if(JSON.stringify(details.receipt).length>500000)details.receipt.routePath=[];
      }
     }
     await engine.progress(ctx,row,status,details);return result;
    }
   }
   if(c==='ChatMessage'&&method==='create')data={...data,transferId:row.id};
   const result=await original(c,id,data);
   if(c==='ChatMessage'&&method==='create'){
    if(als.getStore().federationAccept){(als.getStore().pendingFederationChats??=[]).push(result);}
    else await queueChat(ctx,row,result);
   }
   return result;
  };
 }
 return runtime;
}
export async function publicChatGuard(actor,data){
 if(!runtime||data.chatCategory!=='private_messages')return;
 const row=await runtime.engine.byOrder(String(data.channelId||''));if(!row)return;
 const participant=row.local_role==='origin'?row.creator:row.driver;
 if(!staff(actor)&&(!participant||participant.id!==actor.userId||participant.phone!==actor.phone))fail(403,'TRANSFER_CHAT_ACCESS_DENIED','Only the local order participant or Staff may send private chat');
 if(!['accepted','in_progress'].includes(row.state))fail(409,'TRANSFER_CHAT_CLOSED','Private chat is only open until the trip is completed');
 if(data.senderId==='system')fail(403,'TRANSFER_CHAT_SENDER_DENIED','System messages are server-owned');
}
export async function publicChatMutationGuard(actor,before,data){
 if(!runtime||before.chatCategory!=='private_messages')return;
 const row=await runtime.engine.byOrder(String(before.channelId||''));if(!row)return;
 runtime.engine.authorized(actor,row);
 if(!data||Object.keys(data).some(k=>k!=='isRead'))fail(409,'TRANSFER_CHAT_IMMUTABLE','Federated chat history is immutable; read receipts are allowed');
}
export function federatedReadScope(collection,actor,em){
 if(!runtime||staff(actor)||!actor.userId)return null;
 if(collection==='RideOrder')return p=>`(coalesce("transferDirection",'')<>'out' OR "creatorId"=${p(actor.userId)} OR "createdBy"=${p(actor.phone)})`;
 if(collection==='ChatMessage')return p=>`(coalesce("transferId",'')='' OR EXISTS(SELECT 1 FROM app."RideOrder" r
  WHERE r."$id"=app."ChatMessage"."channelId" AND (r."creatorId"=${p(actor.userId)} OR r."acceptedById"=${p(actor.userId)}
  OR r."createdBy"=${p(actor.phone)} OR r."acceptedBy"=${p(actor.phone)})))`;
 return null;
}
 export async function interceptFederation({functionId,body,invoke,runNative,legacy,als}){
  if(!runtime||functionId!=='callmetaxi-v39-business-ops-v1')return null;
  const action=String(body.action||'').trim().toUpperCase(),engine=runtime.engine;
  const interesting=['TRANSFER_ORDER','ORDER_TRANSFER_STATUS','ORDER_TRANSFER_LIST','ACCEPT_ORDER','CANCEL_ORDER','CUSTOMER_CANCEL_ORDER','CUSTOMER_CANCEL_SEARCH','STAFF_CANCEL_FINANCE_PREVIEW','STAFF_CANCEL_ORDER_WITH_FINANCE'];
  if(!interesting.includes(action))return null;
  const row=body.orderId?await engine.byOrder(body.orderId):null;
  if(['ACCEPT_ORDER','CANCEL_ORDER','CUSTOMER_CANCEL_ORDER','CUSTOMER_CANCEL_SEARCH','STAFF_CANCEL_FINANCE_PREVIEW','STAFF_CANCEL_ORDER_WITH_FINANCE'].includes(action)&&!row)return null;
  try{
   const actor=await runNative(ctx=>legacy().actorFromSession(ctx.api,body),{isolation:'READ COMMITTED'});
   let result;
   if(action==='TRANSFER_ORDER')result=await engine.start(actor,body);
   else if(action==='ORDER_TRANSFER_LIST'){
    const rows=await runtime.pool.query(`SELECT * FROM federation_transfer WHERE $1 OR
     (local_role='origin' AND creator->>'id'=$2) OR (local_role='destination' AND driver->>'id'=$2)
     ORDER BY created_at DESC LIMIT 200`,[staff(actor),actor.userId]);result={transfers:rows.rows.map(row=>engine.view(row))};
   }else if(action==='ORDER_TRANSFER_STATUS'){
    if(!row)return {status:200,body:{ok:true,action,result:{transferred:false}}};engine.authorized(actor,row);result=engine.view(row);
   }else if(action==='STAFF_CANCEL_FINANCE_PREVIEW'){
    result=await federationCancelPreview(actor,row,body.orderId);
   }else if(action==='STAFF_CANCEL_ORDER_WITH_FINANCE'){
    result=await federationCancelWithFinance(actor,row,body);
   }else if(action.includes('CANCEL'))result=await engine.cancel(actor,body.orderId);
  else if(row.local_role==='origin')fail(409,'TRANSFER_ORDER_MOVED','This order has been transferred to the other app');
  else {
   // Leave DB-pool headroom for the other VPS's authority RPCs. Simultaneous
   // transfers in both directions must not exhaust both pools waiting on peers.
   if(acceptsInFlight>=2)fail(503,'TRANSFER_ACCEPT_BUSY','Acceptance is busy; retry shortly');
   acceptsInFlight++;
   try{result=await engine.accept(actor,body,async ctx=>{
    als.getStore().federationAccept=true;als.getStore().pendingFederationChats=[];return invoke(ctx);
   });}finally{acceptsInFlight--;}
  }
  return {status:200,body:{ok:true,action,result}};
 }catch(error){
  if(error.publicCode)return {status:error.status||409,body:{ok:false,code:error.publicCode,message:error.message}};
  throw error;
 }
}
async function peerCancelPreview(data){
 return runtime.transaction(async ctx=>{
  const row=await runtime.engine.row(ctx,String(data.transferId||''),false);
  if(row.local_role!=='destination')fail(403,'TRANSFER_ACCESS_DENIED','Wrong cancellation preview authority');
  if(['completed','cancelled','expired'].includes(row.state))fail(409,'ORDER_CANCEL_STATE_INVALID','Order is already closed');
  if(row.state==='in_progress'||isLockedRideStage(rideStageOf(row)))
   fail(409,'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED','ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။');
  if(row.state!=='accepted'||!row.driver)fail(409,'STAFF_CANCEL_ORDER_STATE_INVALID','Order has no accepted driver');
  const order=await runtime.em.get('RideOrder',row.local_order_id);
  await assertNotArrivedOrDeparted(ctx,order);
  const plan=await readLiveCommissionPlan(ctx);
  return {
   orderId:row.local_order_id,
   displayId:displayIdOf(order,row.local_order_id),
   driverUserId:runtime.tenant+':'+row.driver.id,
   driverName:row.driver.name||row.driver.id,
   compensationAmount:COMPENSATION_KS,
   appCommission:plan.appCommission,
   adminCommission:plan.adminCommission,
   deductionAmount:plan.deductionAmount,
   isTransfer:true,
  };
 });
}
async function commitDestinationAcceptedCancel(ctx,row,data){
 if(row.local_role!=='destination')fail(403,'TRANSFER_ACCESS_DENIED','Wrong cancellation authority');
 const choice=normalizeChoice(data.choice);
 if(row.state==='cancelled'&&row.order_data?._cancelFinance){
  return {...row.order_data._cancelFinance,duplicate:true};
 }
 if(['completed','expired'].includes(row.state))fail(409,'ORDER_CANCEL_STATE_INVALID','Order is already closed');
 if(row.state==='in_progress'||isLockedRideStage(rideStageOf(row)))
  fail(409,'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED','ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။');
 if(row.state!=='accepted'||!row.driver)fail(409,'STAFF_CANCEL_ORDER_STATE_INVALID','Order has no accepted driver');
 await ctx.client.query('SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[row.local_order_id]);
 const order=await runtime.em.get('RideOrder',row.local_order_id);
 await assertNotArrivedOrDeparted(ctx,order);
 const driver=await findUserAccount(ctx,runtime.em,{userId:row.driver.id,phone:row.driver.phone});
 if(!driver)fail(409,'STAFF_CANCEL_DRIVER_MISSING','Accepted driver account not found');
 await lockAccountsById(ctx,[driver.$id]);
 const lockedDriver=await runtime.em.get('UserAccount',driver.$id);
 const destDisplay=displayIdOf(order,row.local_order_id);
 const originDisplay=termsOf(row)?.originDisplay||'';
 const finance=await applyDriverCancelFinance(ctx,runtime.em,{
  order,
  driver:lockedDriver,
  choice,
  expectedAppCommission:data.expectedAppCommission,
  expectedAdminCommission:data.expectedAdminCommission,
  displayId:destDisplay,
  originLabel:label(row.origin),
 });
 if(choice===CANCEL_CHOICE.COMPENSATE_2000){
  await recordCancelPenalty(ctx,row,originDisplay,destDisplay);
 }
 const nextSeq=Number(row.target_sequence)+1;
 const summary={
  choice:finance.choice,
  amount:finance.amount,
  appCommission:finance.appCommission,
  adminCommission:finance.adminCommission,
  walletDelta:finance.walletDelta,
  destinationDisplay:destDisplay,
  actorName:String(data.actorName||'System').slice(0,120),
  targetSequence:nextSeq,
 };
 row=await runtime.engine.change(ctx,row,'cancelled',{
  target_sequence:nextSeq,
  order_data:{...row.order_data,_cancelFinance:summary},
 });
 await cancelPendingOffers(ctx,runtime.em,row.local_order_id);
 await emitCancelNotifications(ctx,runtime.em,order,summary.actorName);
 await runtime.engine.enqueue(ctx,row,'cancel_settled',{
  transferId:row.id,
  intentId:row.order_data._acceptIntent,
  targetSequence:nextSeq,
  cancelFinance:summary,
 });
 return {...summary,duplicate:false};
}
async function peerCancelAccepted(data){
 return runtime.transaction(async ctx=>{
  const row=await runtime.engine.row(ctx,String(data.transferId||''));
  return commitDestinationAcceptedCancel(ctx,row,data);
 });
}
async function federationCancelPreview(actor,row,orderId){
 runtime.engine.authorized(actor,row,{manage:true});
 if(['completed','cancelled','expired'].includes(row.state))fail(409,'ORDER_CANCEL_STATE_INVALID','Order is already closed');
 if(row.state==='in_progress'||isLockedRideStage(rideStageOf(row)))
  fail(409,'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED','ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။');
 if(row.state!=='accepted'||!row.driver)fail(409,'STAFF_CANCEL_ORDER_STATE_INVALID','Order has no accepted driver');
 if(row.local_role==='destination')return peerCancelPreview({transferId:row.id});
 const remote=await runtime.network.send({id:uuid(),kind:'cancel_preview',data:{transferId:row.id}});
 const originOrder=await runtime.transaction(()=>runtime.em.get('RideOrder',row.local_order_id));
 return {...remote,orderId,displayId:displayIdOf(originOrder,orderId)};
}
async function federationCancelWithFinance(actor,row,body){
 runtime.engine.authorized(actor,row,{manage:true});
 const choice=normalizeChoice(body.financeChoice);
 if(row.local_role==='destination'){
  const res=await runtime.transaction(async ctx=>{
   const locked=await runtime.engine.row(ctx,row.id);
   return commitDestinationAcceptedCancel(ctx,locked,{
    choice,
    expectedAppCommission:body.expectedAppCommission,
    expectedAdminCommission:body.expectedAdminCommission,
    actorName:actor.name||actor.userId||'System',
   });
  });
  return {orderId:body.orderId,status:'cancelled',choice:res.choice,amount:res.amount,appCommission:res.appCommission,adminCommission:res.adminCommission,walletDelta:res.walletDelta,duplicate:Boolean(res.duplicate)};
 }
 if(row.state==='cancelled'&&row.order_data?._originCancelApplied){
  const prev=row.order_data._cancelFinance||{};
  return {orderId:body.orderId,status:'cancelled',choice:prev.choice||choice,amount:Number(prev.amount||0),appCommission:Number(prev.appCommission||0),adminCommission:Number(prev.adminCommission||0),walletDelta:Number(prev.walletDelta||0),duplicate:true};
 }
 if(['completed','expired'].includes(row.state))fail(409,'ORDER_CANCEL_STATE_INVALID','Order is already closed');
 if(row.state==='in_progress'||isLockedRideStage(rideStageOf(row)))
  fail(409,'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED','ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။');
 if(row.state!=='accepted'||!row.driver)fail(409,'STAFF_CANCEL_ORDER_STATE_INVALID','Order has no accepted driver');
 const remote=await runtime.network.send({id:uuid(),kind:'cancel_accepted',data:{
  transferId:row.id,
  choice,
  expectedAppCommission:body.expectedAppCommission,
  expectedAdminCommission:body.expectedAdminCommission,
  actorName:actor.name||actor.userId||'System',
 }});
 await runtime.transaction(async ctx=>{
  const locked=await runtime.engine.row(ctx,row.id);
  await runtime.engine.adapter.cancelledOrigin(ctx,locked,remote);
 });
 return {orderId:body.orderId,status:'cancelled',choice:remote.choice,amount:remote.amount,appCommission:remote.appCommission,adminCommission:remote.adminCommission,walletDelta:remote.walletDelta,duplicate:Boolean(remote.duplicate)};
}
async function peerTracking(data){
 return runtime.transaction(async ctx=>{
  const row=await runtime.engine.row(ctx,String(data.transferId||''),false);
  if(row.local_role!=='destination'||row.creator.id!==data.creatorId)fail(403,'TRANSFER_ACCESS_DENIED','Wrong tracking authority');
  if(!['accepted','in_progress'].includes(row.state)||!row.driver)return {driver:null,driverLocationState:terminal(row.state)?'closed':'not_accepted'};
  const order=await runtime.em.get('RideOrder',row.local_order_id);
  const result={driver:null,driverLocationState:'missing',rideStage:order.distanceOver100m?'departed':'approaching',driverInfo:{userId:runtime.tenant+':'+row.driver.id,name:row.driver.name,carNo:row.driver.carNo||'',profileImageUrl:'',profilePicBase64:''}};
  if(!order.distanceOver100m&&(await ctx.client.query('SELECT 1 FROM app."ChatMessage" WHERE "channelId"=$1 AND type=\'driver_arrived\' AND "senderId"=\'system\' LIMIT 1',[row.local_order_id])).rowCount)result.rideStage='arrived';
  const r=await ctx.client.query('SELECT * FROM app."ActiveDriverLocation" WHERE phone=$1 ORDER BY "lastUpdated" DESC LIMIT 1',[row.driver.phone]);
  const p=r.rows[0],age=Date.now()-Number(p?.lastUpdated);
  if(!p)return result;
  if(!Number.isFinite(p.lat)||!Number.isFinite(p.lng)||Math.abs(p.lat)>90||Math.abs(p.lng)>180||!Number.isFinite(age)||age< -30000){result.driverLocationState='invalid';return result;}
  if(age>180000){result.driverLocationState='stale';return result;}
  result.driverLocationState='fresh';result.driver={phone:row.driver.phone,lat:p.lat,lng:p.lng,bearing:Number(p.bearing)||0,lastUpdated:Number(p.lastUpdated)};
  return result;
 });
}
export async function decorateFederationResponse(functionId,body,response){
 if(!runtime||functionId!=='callmetaxi-v39-business-ops-v1'||response.status>=400||response.body?.ok!==true)return response;
 const action=String(body.action||'').toUpperCase();
 if(!['CUSTOMER_ORDERS_PAGE','CUSTOMER_DRIVER_TRACKING','CUSTOMER_RIDE_RECEIPT'].includes(action))return response;
 const actor=await runtime.transaction(ctx=>runtime.legacy.actorFromSession(ctx.api,body));
 const result=response.body.result;
 if(action==='CUSTOMER_ORDERS_PAGE'){
  for(const item of result.items||[]){
   const row=await runtime.engine.byOrder(item.id);if(!row||row.local_role!=='origin'||row.creator.id!==actor.userId)continue;
   const order=await runtime.transaction(()=>runtime.em.get('RideOrder',item.id));for(const f of fields)if(order[f]!==undefined)item[f]=order[f];
  }
  return response;
 }
 const row=await runtime.engine.byOrder(String(body.orderId||''));
 if(!row||row.local_role!=='origin'||row.creator.id!==actor.userId)return response;
 runtime.engine.authorized(actor,row);
 if(action==='CUSTOMER_RIDE_RECEIPT'){
  const receipt=row.order_data._completion?.receipt;
  if(row.state==='completed'&&receipt){result.ready=true;result.receipt={...receipt,driverId:row.destination+':'+row.driver.id,driverPhone:row.driver.phone};}
  return response;
 }
 result.transferStatus=row.state;result.driverLocationState=terminal(row.state)?'closed':'not_accepted';
 if(!['accepted','in_progress'].includes(row.state))return response;
 try{
  const remote=await runtime.network.send({id:uuid(),kind:'tracking',data:{transferId:row.id,creatorId:actor.userId}});
  Object.assign(result,remote);
  if(body.includeRoute!==false&&remote.driver&&result.pickup&&remote.rideStage!=='departed'){
   const {fetchCustomerRoadRoute}=await import('../geo/quote.js');
   const encode=points=>{let lat=0,lng=0,out='';const part=v=>{v=v<0?~(v<<1):v<<1;let s='';while(v>=32){s+=String.fromCharCode((32|(v&31))+63);v>>=5;}return s+String.fromCharCode(v+63);};
    for(const p of points){const a=Math.round(p[0]*1e5),b=Math.round(p[1]*1e5);out+=part(a-lat)+part(b-lng);lat=a;lng=b;}return out;};
   try{result.route=await fetchCustomerRoadRoute(null,actor.userId,row.local_order_id,remote.driver,result.pickup,encode);}catch{result.route={available:false,reason:'CUSTOMER_ROUTE_UNAVAILABLE'};}
  }
 }catch{result.driver=null;result.route=null;result.driverLocationState='missing';}
 return response;
}
export async function registerFederation(app,{actorFor,tokenFrom}){
 if(!runtime)return;
 const {engine,network,pool,em,tenant}=runtime;
 const respond=(error,reply)=>reply.code(error.publicCode?error.status||400:503).send({ok:false,code:error.publicCode||'TRANSFER_TEMPORARILY_UNAVAILABLE',message:error.publicCode?error.message:'Transfer is temporarily unavailable'});
 app.post('/v1/federation/peer',{bodyLimit:2*1024*1024},async(req,reply)=>{
  try{
   const m=await network.authenticate(req.body,req.headers['x-federation-signature']);
   if(m.kind==='tracking')return {ok:true,result:await peerTracking(m.data)};
   if(m.kind==='cancel_preview')return {ok:true,result:await peerCancelPreview(m.data)};
   if(m.kind==='cancel_accepted')return {ok:true,result:await peerCancelAccepted(m.data)};
   if(String(m.kind).startsWith('settlement_'))return {ok:true,result:await receiveSettlement(runtime,m)};
   return {ok:true,result:await engine.receive(m.sender,m)};
  }
  catch(error){return respond(error,reply);}
 });
 app.post('/v1/federation/peer-media',{bodyLimit:8192},async(req,reply)=>{
  try{
   const m=await network.authenticate(req.body,req.headers['x-federation-signature']);if(m.kind!=='media')fail(403,'TRANSFER_MEDIA_DENIED','Invalid media request');
   const {transferId,bucket,fileId}=m.data;
   const allowed=await pool.query('SELECT 1 FROM federation_media_acl a JOIN federation_transfer t ON t.id=a.transfer_id WHERE a.transfer_id=$1 AND a.bucket=$2 AND a.file_id=$3 AND (t.origin=$4 OR t.destination=$4)',[transferId,bucket,fileId,m.sender]);
   if(!allowed.rowCount)fail(403,'TRANSFER_MEDIA_DENIED','File is not part of this transfer');
   const f=await em.fileBytes(bucket,fileId);if(f.bytes.length>30000000)fail(413,'TRANSFER_MEDIA_TOO_LARGE','Media is too large');
   return reply.type(f.meta.mime||'application/octet-stream').header('Cache-Control','private,no-store').send(f.bytes);
  }catch(error){return respond(error,reply);}
 });
 app.get('/v1/federation/media/:transfer/:bucket/:file',async(req,reply)=>{
  try{
   const actor=await actorFor(tokenFrom(req.headers)),row=await runtime.transaction(ctx=>engine.row(ctx,req.params.transfer,false));
   try{engine.authorized(actor,row);}catch(error){
    // Before acceptance only the native offered recipient may hear the initial
    // order audio. This grants no access to later private-chat attachments.
    const ref=mediaReference(row.order_data.audioBase64,runtime.peer);
    const initial=row.local_role==='destination'&&['pending','accepting'].includes(row.state)&&actor.kind==='user'&&
     new Date(row.expires_at).getTime()>Date.now()&&ref?.bucket===req.params.bucket&&ref?.id===req.params.file;
    const offered=initial&&(await pool.query(`SELECT 1 FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2 AND phone=$3
      AND upper(status) IN ('OFFERED','CLAIMED') AND "offeredAt"<=$4 LIMIT 1`,[row.local_order_id,actor.userId,actor.phone,Date.now()])).rowCount>0;
    if(!offered)throw error;
   }
   const data=await network.media({transferId:row.id,bucket:req.params.bucket,fileId:req.params.file});
   return reply.type(data.mime).header('Cache-Control','private,no-store').send(data.bytes);
  }catch(error){return respond(error,reply);}
 });
}
export function startFederationWorker(){
 if(!runtime)return ()=>{};
 let stopped=false,busy=false,lastMaintenance=0;
 const tick=async()=>{
  if(busy||stopped)return;busy=true;
  try{if(Date.now()-lastMaintenance>5000){await runtime.engine.maintain();lastMaintenance=Date.now();}
   for(let i=0;i<20&&!stopped;i++)if(!await runtime.engine.pump())break;
   for(let i=0;i<10&&!stopped;i++)if(!await pumpSettlement(runtime))break;
  }catch(error){console.error('federation worker:',error.publicCode||'temporary failure');}finally{busy=false;}
 };
 const timer=setInterval(tick,300);timer.unref();tick();return ()=>{stopped=true;clearInterval(timer);};
}

export {mediaReference as mediaReferenceForTest};
