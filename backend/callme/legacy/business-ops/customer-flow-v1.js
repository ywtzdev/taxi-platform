import crypto from 'node:crypto';

export const FLOW_COLLECTION='CustomerFlowRequestV1';
const str=v=>v==null?'':String(v);
const id=v=>crypto.createHash('sha256').update(v).digest('hex').slice(0,36);
const role=v=>str(v).replace(/[ _]/g,'').toLowerCase();
const staff=a=>['admin','superadmin','monitor'].includes(role(a.role));
const query=(method,attribute,values)=>JSON.stringify({method,...(attribute?{attribute}:{}),values});
export function createCustomerFlow(deps) {
 const {ClientError,customerWriteIdentity,canonicalActorAccount,customerPhoneMutex,customerRideClosed,parseStartPricing}=deps;
 const fail=(code,status=409)=>{throw new ClientError(code,status,code)};
 const phone=v=>{if(typeof v!=='string'||!/^09\d{7,9}$/.test(v))fail('PHONE_INVALID',400);return v;};
 const uuid=v=>{if(typeof v!=='string'||!/^[A-Za-z0-9:_-]{8,128}$/.test(v))fail('FLOW_OPERATION_KEY_REQUIRED',400);return v;};
 const payload=r=>{try{return JSON.parse(r.payload)}catch{fail('FLOW_STATE_INVALID')}};
 const transaction=async(api,fn)=>{
  const tx=await api.createTransaction();let committed=false;
  try {const result=await fn(tx.$id);await api.commit(tx.$id);committed=true;return result;}
  finally{if(!committed)try{await api.rollback(tx.$id)}catch{}}
 };
 async function alert(api,request,body,actor,tx,decision=false) {
  const isRoute=request.kind==='DESTINATION';
  const noticeId=id('flow-notice:'+request.$id+':'+(decision?request.state:'PENDING'));
  const category=isRoute?'private_messages':'system_notifications';
  const channelId=isRoute?request.orderId:decision?request.ownerUserId:'global';
  const content=isRoute?`ဆုံးမှတ်ပြောင်းရန် ${decision?request.state:'တောင်းဆိုထားပါသည်'} • ${body.destinationName}`:
   decision?`ဖုန်းနံပါတ်ပြောင်းရန်တောင်းဆိုချက် ${request.state}`:'Customer ဖုန်းနံပါတ်ပြောင်းရန် အတည်ပြုချက်လိုပါသည်။ Staff Settings မှစစ်ပါ။';
  await api.create('ChatMessage',noticeId,{customId:noticeId,chatCategory:category,channelId,
   senderId:isRoute?str(actor.userId):'system',senderName:isRoute?'Customer':'Call Me',
   senderPhone:str(actor.phone),senderRole:isRoute?str(actor.role):'Admin',
   text:content,message:content,imageBase64:'',audioBase64:'',timestamp:Date.now(),type:'text',isRead:false},tx);
 }
 async function open(api,actor,kind,proposal,operationKey,tx,account,order=null) {
  const owner=account.$id,resource=order?.$id||owner;
  const key=id('flow:'+kind+':'+owner+':'+uuid(operationKey));
  const same=await api.maybeGet(FLOW_COLLECTION,key,tx);
  if(same){if(same.kind!==kind||same.ownerAccountId!==owner||same.orderId!==(order?.$id||'')||JSON.stringify(payload(same).proposal)!==JSON.stringify(proposal))fail('FLOW_RETRY_CONFLICT');return {requestId:key,state:same.state,duplicate:true};}
  const slotId=id('flow-slot:'+kind+':'+resource),slot=await api.maybeGet(FLOW_COLLECTION,slotId,tx);
  if(slot){
   const pointer=payload(slot).pendingId;
   if(pointer){const pending=await api.maybeGet(FLOW_COLLECTION,pointer,tx);
    if(pending?.state==='PENDING'&&kind==='DESTINATION'&&order&&pending.assignedDriverId!==order.acceptedById){
     await api.update(FLOW_COLLECTION,pending.$id,{state:'CANCELLED',decidedAt:Date.now(),payload:JSON.stringify({...payload(pending),cancelReason:'DRIVER_CHANGED'})},tx);
    } else if(pending?.state==='PENDING'){
     if(pending.ownerAccountId===owner&&JSON.stringify(payload(pending).proposal)===JSON.stringify(proposal))return {requestId:pending.$id,state:'PENDING',duplicate:true};
     fail('FLOW_REQUEST_ALREADY_PENDING');
    }
   }
  }
  const stamp=Date.now();
  const data={kind,ownerAccountId:owner,ownerUserId:str(account.userId),orderId:order?.$id||'',
   assignedDriverId:str(order?.acceptedById),state:'PENDING',createdAt:stamp,decidedAt:0,
   payload:JSON.stringify({version:1,proposal,oldPhone:str(account.phone),orderMode:order?.isDongOrder===true?'DONG':'METER',
    driverPhone:str(order?.acceptedBy),originalDestination:order?{name:str(order.dropoffAddress),link:str(order.dropoffMapLink)}:null})};
  if(slot)await api.update(FLOW_COLLECTION,slotId,{state:'PENDING',payload:JSON.stringify({pendingId:key})},tx);
  else await api.create(FLOW_COLLECTION,slotId,{...data,kind:'LOCK',payload:JSON.stringify({pendingId:key})},tx);
  await api.create(FLOW_COLLECTION,key,data,tx);
  await alert(api,{$id:key,...data},proposal,actor,tx);
  return {requestId:key,state:'PENDING',duplicate:false};
 }
 async function requestPhone(api,actor,body) {
  return transaction(api,async tx=>{
   const account=await customerWriteIdentity(api,actor,tx),nextPhone=phone(body.phone);
   if(nextPhone===account.phone)fail('PHONE_UNCHANGED',400);
   return open(api,actor,'PHONE',{phone:nextPhone},body.operationKey,tx,account);
  });
 }
 function routeProposal(body) {
  const lat=body.lat,lng=body.lng,name=body.destinationName;
  if(typeof lat!=='number'||typeof lng!=='number'||!Number.isFinite(lat)||!Number.isFinite(lng)||Math.abs(lat)>90||Math.abs(lng)>180||(lat===0&&lng===0)||typeof name!=='string'||!name.trim()||name.length>512)fail('FLOW_DESTINATION_INVALID',400);
  return {lat,lng,destinationName:name.trim(),mapLink:`https://maps.google.com/?q=${lat},${lng}`};
 }
 function activeAssigned(order) {
  if(order.customerPortalOrder!==true||order.isManualTrip===true||order.iceOrder===true||customerRideClosed(order)||
   !['accepted','assigned','active','arrived','waiting','in_progress'].includes(str(order.status).toLowerCase())||!str(order.acceptedById)||!str(order.acceptedBy))fail('FLOW_RIDE_UNAVAILABLE');
 }
 async function requestDestination(api,actor,body) {
  const proposal=routeProposal(body);
  return transaction(api,async tx=>{
   const account=await customerWriteIdentity(api,actor,tx),order=await api.get('RideOrder',str(body.orderId),tx);
   activeAssigned(order);
   if(order.creatorId!==account.userId||order.createdBy!==account.phone)fail('CUSTOMER_ORDER_FORBIDDEN',403);
   if(await api.maybeGet('TripRecord',id('trip:'+order.$id),tx)||await api.maybeGet('TripRecord',order.$id,tx))fail('FLOW_TRIP_ALREADY_SETTLED');
   if(order.isDongOrder===true)parseStartPricing(str(order.specialPricingJson));
   // The order write fences completion/cancellation/assignment races in the same transaction.
   await api.update('RideOrder',order.$id,{dispatchRevision:order.dispatchRevision},tx);
   return open(api,actor,'DESTINATION',proposal,body.operationKey,tx,account,order);
  });
 }
 async function visibleRequest(api,actor,r,tx='') {
  if(r.kind==='LOCK')fail('FLOW_REQUEST_NOT_FOUND',404);
  const reference=await canonicalActorAccount(api,actor);
  const account=tx?await api.get(role(actor.role)==='customer'?'Customer':'UserAccount',reference.$id,tx):reference;
  if(account.phone!==actor.phone||role(account.role)!==role(actor.role))fail('FLOW_SESSION_STALE',401);
  if(r.ownerAccountId===account.$id)return account;
  if(r.kind==='PHONE'&&staff(actor))return account;
  if(r.kind==='DESTINATION'&&r.assignedDriverId===account.userId){
   const order=await api.get('RideOrder',r.orderId,tx);
   if(order.acceptedById===account.userId&&order.acceptedBy===account.phone)return account;
  }
  fail('FLOW_REQUEST_FORBIDDEN',403);
 }
 function view(r) {
  const p=payload(r);
  return {requestId:r.$id,kind:r.kind,state:r.state,ownerUserId:r.ownerUserId,orderId:r.orderId,
   assignedDriverId:r.assignedDriverId,createdAt:r.createdAt,decidedAt:r.decidedAt,
   proposal:p.proposal,oldPhone:r.kind==='PHONE'?p.oldPhone:undefined};
 }
 async function list(api,actor,body) {
  const account=await canonicalActorAccount(api,actor),filters=[query('equal','state',['PENDING'])];
  if(role(actor.role)==='customer')filters.push(query('equal','ownerAccountId',[account.$id]),query('equal','kind',['PHONE','DESTINATION']));
  else if(staff(actor)&&body.staffPhoneQueue===true)filters.push(query('equal','kind',['PHONE']));
  else filters.push(query('equal','assignedDriverId',[account.userId]),query('equal','kind',['DESTINATION']));
  filters.push(query('orderAsc','$id'),query('limit',undefined,[100]));
  if(body.cursor){if(!/^[a-f0-9]{36}$/.test(body.cursor))fail('FLOW_CURSOR_INVALID',400);filters.push(query('cursorAfter',undefined,[body.cursor]));}
  const rows=(await api.list(FLOW_COLLECTION,filters)).documents;
  if(!Array.isArray(rows))fail('FLOW_LIST_INVALID');
  const values=[];
  for(const r of rows){
   if(r.kind==='DESTINATION'){
    const order=await api.maybeGet('RideOrder',r.orderId);
    if(!order||customerRideClosed(order)||order.acceptedById!==r.assignedDriverId){
     await transaction(api,async tx=>{
      const fresh=await api.get(FLOW_COLLECTION,r.$id,tx),live=await api.maybeGet('RideOrder',r.orderId,tx);
      if(fresh.state==='PENDING'&&(!live||customerRideClosed(live)||live.acceptedById!==fresh.assignedDriverId))
       await api.update(FLOW_COLLECTION,r.$id,{state:'CANCELLED',decidedAt:Date.now(),payload:JSON.stringify({...payload(fresh),cancelReason:'RIDE_STATE_CHANGED'})},tx);
     });
     continue;
    }
   }
   await visibleRequest(api,actor,r);values.push(view(r));
  }
  return {requests:values,hasMore:rows.length===100,nextCursor:rows.length===100?rows.at(-1).$id:''};
 }
 async function decide(api,actor,body) {
  if(!['ACCEPT','REJECT'].includes(body.decision))fail('FLOW_DECISION_INVALID',400);
  return transaction(api,async tx=>{
   const r=await api.get(FLOW_COLLECTION,str(body.requestId),tx),account=await visibleRequest(api,actor,r,tx),p=payload(r);
   if(r.kind==='PHONE'&&!staff(actor))fail('FLOW_STAFF_REQUIRED',403);
   if(r.kind==='DESTINATION'&&(r.assignedDriverId!==account.userId||role(actor.role)==='customer'))fail('FLOW_DRIVER_REQUIRED',403);
   const state=body.decision==='ACCEPT'?'ACCEPTED':'REJECTED';
   if(r.state!=='PENDING'){
    if(r.state===state&&p.decidedBy===account.$id)return {requestId:r.$id,state,duplicate:true};
    fail('FLOW_REQUEST_ALREADY_DECIDED');
   }
   if(body.decision==='ACCEPT'){
    if(r.kind==='PHONE'){
     const customer=await api.get('Customer',r.ownerAccountId,tx),nextPhone=phone(p.proposal.phone);
     if(customer.userId!==r.ownerUserId||customer.phone!==p.oldPhone||role(customer.role)!=='customer')fail('FLOW_CUSTOMER_IDENTITY_CHANGED');
     await customerPhoneMutex(api,nextPhone,tx);
     for(const coll of ['Customer','UserAccount']){
      const rows=await api.list(coll,[query('equal','phone',[nextPhone]),query('limit',undefined,[2])],false,tx);
      if(rows.documents.some(x=>coll!=='Customer'||x.$id!==customer.$id))fail('PHONE_ALREADY_REGISTERED');
     }
     let cursor='';
     for(let page=0;page<100;page++){
      const q=[query('equal','creatorId',[customer.userId]),query('orderAsc','$id'),query('limit',undefined,[100])];if(cursor)q.push(query('cursorAfter',undefined,[cursor]));
      const rows=(await api.list('RideOrder',q,false,tx)).documents;
      if(rows.some(x=>x.customerPortalOrder===true&&!customerRideClosed(x)))fail('CUSTOMER_PHONE_ACTIVE_RIDE');
      if(rows.length<100)break;if(page===99)fail('CUSTOMER_PHONE_HISTORY_LIMIT');cursor=rows.at(-1).$id;
     }
     await api.update('Customer',customer.$id,{phone:nextPhone,updatedAt:Date.now()},tx);
     if(customer.legacyUserAccountId){const shadow=await api.maybeGet('UserAccount',customer.legacyUserAccountId,tx);
      if(shadow&&shadow.userId===customer.userId&&shadow.phone===customer.phone&&role(shadow.role)==='customer')await api.update('UserAccount',shadow.$id,{phone:nextPhone},tx);
     }
     for(const coll of ['CustomerSession','LegacySessionV2']){
      let cursor='';
      for(let page=0;page<100;page++){
       const q=[query('equal','userId',[customer.userId]),query('orderAsc','$id'),query('limit',undefined,[100])];if(cursor)q.push(query('cursorAfter',undefined,[cursor]));
       const rows=(await api.list(coll,q,false,tx)).documents;
       for(const session of rows)if(session.accountDocumentId===customer.$id||(session.phone===customer.phone&&role(session.role)==='customer'))await api.update(coll,session.$id,{revoked:true},tx);
       if(rows.length<100)break;if(page===99)fail('CUSTOMER_SESSION_LIMIT');cursor=rows.at(-1).$id;
      }
     }
    } else {
     const order=await api.get('RideOrder',r.orderId,tx);activeAssigned(order);
     if(order.acceptedById!==account.userId||order.acceptedBy!==account.phone||order.creatorId!==r.ownerUserId||order.acceptedBy!==p.driverPhone)fail('FLOW_DRIVER_CHANGED');
     if(await api.maybeGet('TripRecord',id('trip:'+order.$id),tx)||await api.maybeGet('TripRecord',order.$id,tx))fail('FLOW_TRIP_ALREADY_SETTLED');
     if(str(order.dropoffMapLink)!==str(p.originalDestination?.link)||str(order.dropoffAddress)!==str(p.originalDestination?.name))fail('FLOW_DESTINATION_CHANGED');
     const change={dropoffAddress:p.proposal.destinationName,dropoffMapLink:p.proposal.mapLink};
     if(order.isDongOrder===true){
      const capture=parseStartPricing(str(order.specialPricingJson));
      if(capture.type!=='CUSTOMER'||capture.ratePerKm<=0)fail('FLOW_CAPTURE_UNAVAILABLE');
      const nextCapture={...capture,customerMeterConversionV1:{requestId:r.$id,acceptedAt:Date.now(),driverId:account.userId}};
      const raw=JSON.stringify(nextCapture);if(Buffer.byteLength(raw)>4096)fail('FLOW_CAPTURE_TOO_LARGE');
      Object.assign(change,{isDongOrder:false,dongPrice:0,specialPricingJson:raw});
     }
     await api.update('RideOrder',order.$id,change,tx);
     const projection=await api.maybeGet('CustomerOrder',order.$id,tx);
     if(projection)await api.update('CustomerOrder',order.$id,{dropoffAddress:change.dropoffAddress,dropoffMapLink:change.dropoffMapLink,updatedAt:Date.now()},tx);
    }
   }
   const data={state,decidedAt:Date.now(),payload:JSON.stringify({...p,decidedBy:account.$id})};
   await api.update(FLOW_COLLECTION,r.$id,data,tx);
   await alert(api,{...r,...data},p.proposal,actor,tx,true);
   return {requestId:r.$id,state,duplicate:false};
  });
 }
 async function handle(api,actor,action,body) {
  if(action==='CUSTOMER_FLOW_FEATURE_LOCATION'){
   if(!['admin','superadmin'].includes(role(actor.role)))fail('FLOW_LOCATION_ADMIN_REQUIRED',403);
   if(typeof body.featured!=='boolean'||typeof body.locationId!=='string'||!/^[A-Za-z0-9_.-]{1,64}$/.test(body.locationId))fail('FLOW_LOCATION_INVALID',400);
   const location=await api.get('SavedLocation',body.locationId);
   if(location.enabled!==true)fail('FLOW_LOCATION_UNAVAILABLE');
   await api.update('SavedLocation',location.$id,{featured:body.featured,updatedAtMs:Date.now(),updatedByUserId:str(actor.userId)});
   return {locationId:location.$id,featured:body.featured};
  }
  if(action==='CUSTOMER_PHONE_CHANGE_REQUEST')return requestPhone(api,actor,body);
  if(action==='CUSTOMER_DESTINATION_CHANGE_REQUEST')return requestDestination(api,actor,body);
  if(action==='CUSTOMER_FLOW_LIST')return list(api,actor,body);
  if(action==='CUSTOMER_FLOW_GET'){
   const r=await api.get(FLOW_COLLECTION,str(body.requestId));await visibleRequest(api,actor,r);return {request:view(r)};
  }
  if(action==='CUSTOMER_FLOW_DECIDE')return decide(api,actor,body);
  fail('FLOW_ACTION_INVALID',400);
 }
 return {handle,requestPhone,requestDestination,list,decide};
}
