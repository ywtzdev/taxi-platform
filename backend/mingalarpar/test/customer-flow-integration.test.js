import test,{before,after} from 'node:test';import assert from 'node:assert/strict';import crypto from 'node:crypto';import fs from 'node:fs';
import {pool} from '../src/db.js';import {bootstrap} from '../scripts/bootstrap.js';import {migrate} from '../scripts/migrate.js';
let app,em,runNative,driver,admin,customer;const sha=s=>crypto.createHash('sha256').update(s).digest('hex');
const required=(c,data)=>Object.assign(Object.fromEntries(JSON.parse(fs.readFileSync(new URL('../schema/'+c+'.json',import.meta.url))).attributes.filter(a=>a.required).map(a=>[a.key,a.array?[]:a.type==='boolean'?false:['integer','bigint','double','float'].includes(a.type)?Math.max(0,a.min||0):''])),data);
const action=async(action,data={},token=driver,fn='callmetaxi-v39-business-ops-v1')=>{const r=await app.inject({method:'POST',url:'/v1/fn/'+fn,payload:{action,...data,sessionToken:token}});return {status:r.statusCode,body:r.json()};};
before(async()=>{
 assert.match(new URL(process.env.DATABASE_URL).pathname,/_test$/);await pool.query('DROP SCHEMA IF EXISTS app CASCADE;DROP SCHEMA public CASCADE;CREATE SCHEMA public');await bootstrap();await migrate();process.env.PUBLIC_API_ENABLED='true';process.env.PUSH_DELIVERY_ENABLED='false';process.env.STORAGE_DIR='/tmp/customer-flow-test-storage';
 app=await(await import('../src/app.js')).buildApp({logger:false});em=(await import('../src/compat/registry.js')).getEmulator();runNative=(await import('../src/compat/functions.js')).runNative;
 await em.create('AppSettings','settings',required('AppSettings',{appCommission:300,adminOrderFee:500,orderIdV2Enabled:true,financeV2Enabled:true,adminCommissionEnabled:true,perKmRate:1000,waitingRatePerMin:150,extraChargeStart:7000,customExtraCharges:'[]',customHoursPricing:'[]'}));
 await em.create('AdminCommissionAccountV2','global',required('AdminCommissionAccountV2',{balance:0,lifetimeEarned:0,lifetimeCleared:0,updatedAt:0,lastLedgerAt:0}));
 for(const [id,phone,role,userId] of [['d1','09111001','Driver','1001'],['a1','09111003','Admin','1003'],['c1','09111004','Customer','CID-001']])await em.create('UserAccount',id,required('UserAccount',{phone,role,userId,name:id,passcode:sha('fixture'),balance:50000,coinBalance:2000,customerTripBalance:20000,vehicleClass:'FIELDER',bannedUntil:0,firstLogin:false}));
 const login=async phone=>{const r=await action('ISSUE_SESSION',{phone,passcodeProof:sha('fixture'),deviceId:'test-device'},'');assert.equal(r.status,200,JSON.stringify(r.body));return r.body.result.sessionToken;};driver=await login('09111001');admin=await login('09111003');customer=await login('09111004');
});after(async()=>{await app?.close();await pool.end();});
test('nearest Customer offers are durable, one at a time, expiry-safe and independent from native Staff orders',async()=>{
 const {dispatchStep}=await import('../src/customer/dispatch.js'),now=Date.now();
 for(const [name,phone,uid,vehicle,lng] of [['near','09999111101','SEQ-NEAR','EV',96.2001],['far','09999111102','SEQ-FAR','FIELDER',96.201],['other','09999111103','SEQ-OTHER','OTHERS',96.20001]]){
  await em.create('UserAccount','seq-'+name,required('UserAccount',{phone,userId:uid,role:'Driver',name,passcode:sha('seq-fixture'),balance:50000,vehicleClass:vehicle,bannedUntil:0}));
  await em.create('ActiveDriverLocation','seq-'+name+'-gps',required('ActiveDriverLocation',{phone,role:'Driver',lat:16.5,lng,lastUpdated:now,isTracking:false}));
 }
 const id='customer-sequential';await em.create('RideOrder',id,required('RideOrder',{status:'pending',customerPortalOrder:true,dispatchRevision:1,dispatchType:'DISTANCE',dispatchWave:'',dispatchStartedAt:now,dispatchCenterLat:16.5,dispatchCenterLng:96.2,requestedVehicleClass:'EV_FIELDER',creatorId:'CID-001',createdBy:'09111004',isManualTrip:false,iceOrder:false,dispatchHasClaim:false,acceptedBy:'',acceptedById:'',audioDurationMs:0}));
 assert.ok((await pool.query("SELECT 1 FROM jobs WHERE kind='customer_dispatch' AND payload->>'orderId'=$1",[id])).rowCount);
 assert.equal((await pool.query("SELECT 1 FROM jobs WHERE kind='fn_event' AND payload->>'fn'='callmetaxi-push-events-v2' AND payload->'doc'->>'$id'=$1",[id])).rowCount,0);
 const step=at=>runNative(ctx=>dispatchStep(ctx,id,at),{isolation:'READ COMMITTED'});
 assert.equal((await step(now)).userId,'SEQ-NEAR');assert.equal((await step(now+1000)).waiting,true);
 assert.equal((await pool.query(`SELECT count(*)::int n FROM app."DispatchOffer" WHERE "orderId"=$1 AND status='OFFERED'`,[id])).rows[0].n,1);
 assert.equal((await step(now+60001)).userId,'SEQ-FAR');
 const rows=(await pool.query('SELECT * FROM app."DispatchOffer" WHERE "orderId"=$1',[id])).rows;assert.equal(rows.find(r=>r.userId==='SEQ-NEAR').status,'EXPIRED');assert.equal(rows.filter(r=>r.status==='OFFERED').length,1);assert.equal(rows.find(r=>r.status==='OFFERED').expiresAt,now+120001);
 assert.equal((await action('ACCEPT_ORDER',{orderId:id,operationKey:'not-the-exclusive-driver',acceptanceLat:16.5,acceptanceLng:96.2,acceptanceFixAt:Date.now()},admin)).body.code,'CUSTOMER_OFFER_EXPIRED');
 await em.update('RideOrder',id,{status:'cancelled'});assert.equal((await step(now+30000)).stopped,true);
 await em.create('RideOrder','native-dispatch-control',required('RideOrder',{status:'pending',customerPortalOrder:false,dispatchRevision:1,dispatchType:'GLOBAL',creatorId:'1003',createdBy:'09111003',isAdminOrder:true,isManualTrip:false,iceOrder:false}));
 assert.equal((await pool.query("SELECT 1 FROM jobs WHERE kind='customer_dispatch' AND payload->>'orderId'='native-dispatch-control'")).rowCount,0);assert.ok((await pool.query("SELECT 1 FROM jobs WHERE kind='fn_event' AND payload->>'fn'='callmetaxi-push-events-v2' AND payload->'doc'->>'$id'='native-dispatch-control'")).rowCount);
});
test('Customer timeout defaults to 10 seconds and settings require Admin plus current revision',async()=>{
 assert.equal((await action('CUSTOMER_DISPATCH_SETTINGS_GET')).status,403);const first=await action('CUSTOMER_DISPATCH_SETTINGS_GET',{},admin);assert.equal(first.status,200);assert.equal(first.body.result.customerOfferTimeoutSeconds,10);
 const saved=await action('CUSTOMER_DISPATCH_SETTINGS_UPDATE',{seconds:12,expectedRevision:first.body.result.revision,operationKey:'timeout-save'},admin);assert.equal(saved.status,200);
 assert.equal((await action('CUSTOMER_DISPATCH_SETTINGS_UPDATE',{seconds:13,expectedRevision:first.body.result.revision,operationKey:'timeout-stale'},admin)).status,409);assert.equal((await action('CUSTOMER_DISPATCH_SETTINGS_UPDATE',{seconds:0,expectedRevision:saved.body.result.revision,operationKey:'timeout-invalid'},admin)).status,400);
 assert.equal((await action('CUSTOMER_DISPATCH_SETTINGS_UPDATE',{seconds:10,expectedRevision:saved.body.result.revision,operationKey:'timeout-reset'},admin)).status,200);
});
test('fixed Customer Demand is visible, assigned-driver-only, and settles once without forged extras',async()=>{
 const id='customer-demand',now=Date.now();await em.create('RideOrder',id,required('RideOrder',{status:'in_progress',timestamp:now,customerPortalOrder:true,isDongOrder:true,dongPrice:12000,adminOrderCommission:500,appCommission:300,creatorId:'CID-001',createdBy:'09111004',acceptedById:'1001',acceptedBy:'09111001',isManualTrip:false,isAdminOrder:false,iceOrder:false,paymentMethod:'CASH'}));
 const update={orderId:id,demandFare:1800,summary:'Extra luggage',operationKey:'demand-set'};assert.equal((await action('CUSTOMER_DEMAND_UPDATE',update,admin)).status,403);
 const demand=await action('CUSTOMER_DEMAND_UPDATE',update);assert.equal(demand.status,200,JSON.stringify(demand.body));assert.equal(demand.body.result.total,14300);assert.equal((await action('CUSTOMER_DEMAND_UPDATE',update)).status,200);
 const page=await action('CUSTOMER_ORDERS_PAGE',{view:'CURRENT'},customer);assert.equal(page.status,200,JSON.stringify(page.body));assert.equal(page.body.result.items.find(i=>i.id===id).customerDemandFare,1800);
 const trip={id,driverId:'1001',driverPhone:'09111001',driverName:'d1',carNo:'TEST-ONLY',startPoint:'A',endPoint:'B',startLat:16.8,startLng:96.1,endLat:16.81,endLng:96.11,distance:1,distanceSteps100m:0,ratePerKm:0,distanceFare:0,startFare:0,waitingSeconds:0,waitingRatePerMinute:0,waitingFare:0,extraLines:[],totalExtraChargesFare:0,extraChargesMap:{},extraChargesRemovedMap:{},demandFare:1800,minusDemandFare:0,minusStops:0,locations:2,timestamp:now,startTime:now-10000,endTime:now,date:'2026-11-13',routePath:[],isManualTrip:false,isAdminOrder:false,isDongOrder:true,dongPrice:12000,adminOrderCommission:500,appCommission:300,serviceFee:0,customServiceFee:0,domeFee:0,cost:14300,paymentMethod:'CASH'};
 const settle=trip=>action('SETTLE_TRIP',{deviceId:'test-device',trip},driver,'callmetaxi-trip-settlement-v1');assert.equal((await settle({...trip,demandFare:1900,cost:14400})).status,409);
 const first=await settle(trip);assert.equal(first.status,200,JSON.stringify(first.body));const again=await settle(trip);assert.equal(again.status,200);assert.equal(first.body.tripDocumentId,again.body.tripDocumentId);const stored=await em.get('TripRecord',first.body.tripDocumentId);assert.equal(stored.cost,14300);assert.equal(stored.demandFare,1800);
});

test('Customer start-only and destination bookings enforce details, fixed mode and fastest actual-distance quote',async()=>{
 const keys=['SELF_HOSTED_GEO_ENABLED','GEO_LOCAL_TEST','GEO_UPSTREAM_BASE','GEO_BACKEND_TOKEN','FEDERATION_TENANT','CALLMETAXI_CUSTOMER_QUOTE_SECRET'];const old=Object.fromEntries(keys.map(k=>[k,process.env[k]]));const savedFetch=globalThis.fetch;let routes=0;
 try{
  Object.assign(process.env,{SELF_HOSTED_GEO_ENABLED:'true',GEO_LOCAL_TEST:'true',GEO_UPSTREAM_BASE:'http://127.0.0.1:12345',GEO_BACKEND_TOKEN:'b'.repeat(64),FEDERATION_TENANT:'mingalarpar',CALLMETAXI_CUSTOMER_QUOTE_SECRET:'c'.repeat(64)});
  globalThis.fetch=async(url,options)=>{
   if(String(url).startsWith('http://127.0.0.1:12345/')){const body=JSON.parse(options.body);assert.equal(body.preference,'fastest');routes++;return new Response(JSON.stringify({features:[{geometry:{type:'LineString',coordinates:[[96.2,16.5],[96.21,16.51]]},properties:{summary:{distance:4500,duration:800}}}]}),{status:200,headers:{'content-type':'application/json'}});}
   assert.ok(String(url).startsWith('http://mingalarpar-runtime.invalid/'),'Customer flow must not contact hosted providers');return savedFetch(url,options);
  };
  const startId=crypto.randomUUID(),fixedId=crypto.randomUUID();
  const points={dispatchType:'DISTANCE',requestedVehicleClass:'EV_FIELDER',pickupLat:16.5,pickupLng:96.2};
  const quote=await action('CUSTOMER_FARE_QUOTE',{...points,orderDocumentId:startId},customer);assert.equal(quote.status,200,JSON.stringify(quote.body));assert.equal(quote.body.result.fixed,false);
  const create={orderDocumentId:startId,quoteToken:quote.body.result.quoteToken,orderData:{...points,pickupAddress:'Gate 2'}};
  assert.equal((await action('CREATE_ORDER',{...create,operationKey:'booking-missing-details'},customer)).body.code,'CUSTOMER_BOOKING_DETAILS_REQUIRED');
  const booked=await action('CREATE_ORDER',{...create,operationKey:'booking-with-note',orderData:{...create.orderData,customerNote:'Gate 2'}},customer);assert.equal(booked.status,200,JSON.stringify(booked.body));
  const start=await em.get('RideOrder',create.orderDocumentId);assert.equal(start.isDongOrder,false);assert.equal(start.dispatchType,'DISTANCE');assert.equal(start.customerPortalOrder,true);
  await em.update('RideOrder',create.orderDocumentId,{status:'cancelled'});
  const fixedPoints={...points,orderDocumentId:fixedId,dropoffLat:16.51,dropoffLng:96.21};const fixed=await action('CUSTOMER_FARE_QUOTE',fixedPoints,customer);assert.equal(fixed.status,200,JSON.stringify(fixed.body));assert.equal(fixed.body.result.fixed,true);assert.equal(routes,1);
  assert.equal(fixed.body.result.baseFareKs,fixed.body.result.startFare+4500);assert.equal(fixed.body.result.route.provider,'self-hosted-ors');
  const created=await action('CREATE_ORDER',{orderDocumentId:fixedPoints.orderDocumentId,quoteToken:fixed.body.result.quoteToken,operationKey:'booking-with-destination',orderData:fixedPoints},customer);assert.equal(created.status,200,JSON.stringify(created.body));const order=await em.get('RideOrder',fixedPoints.orderDocumentId);assert.equal(order.isDongOrder,true);assert.equal(order.dongPrice,fixed.body.result.baseFareKs);assert.equal(order.dispatchType,'DISTANCE');
 }finally{globalThis.fetch=savedFetch;for(const key of keys)if(old[key]===undefined)delete process.env[key];else process.env[key]=old[key];}
});


test('actual audio completion opens one full 10-second acceptance window and replay cannot extend it',async()=>{
 const id='customer-window-actual',now=Date.now();
 await em.create('RideOrder',id,required('RideOrder',{status:'pending',customerPortalOrder:true,dispatchRevision:1,dispatchType:'DISTANCE',dispatchWave:'D1S',dispatchStartedAt:now,customerOfferTimeoutSeconds:10,creatorId:'CID-001',createdBy:'09111004',isManualTrip:false,iceOrder:false,dispatchHasClaim:false,acceptedBy:'',acceptedById:''}));
 const {offerId}=await import('../src/customer/dispatch.js');
 await em.create('DispatchOffer',offerId(id,'1001'),required('DispatchOffer',{orderId:id,userId:'1001',phone:'09111001',wave:'D1S',status:'OFFERED',offeredAt:now,acceptNotBefore:now-100,revealNotBefore:now-100,expiresAt:now+60000,customerAudioCompletedAt:0,isVip:false,audioDurationMs:0,distanceMeters:0}));
 assert.equal((await action('ACCEPT_ORDER',{orderId:id,operationKey:'window-early'})).body.code,'CUSTOMER_AUDIO_CONFIRMATION_REQUIRED');
 assert.equal((await action('CUSTOMER_OFFER_AUDIO_COMPLETE',{orderId:id,operationKey:'wrong-actor-audio'},admin)).status,409);
 const opened=await action('CUSTOMER_OFFER_AUDIO_COMPLETE',{orderId:id,operationKey:'audio-complete'});assert.equal(opened.status,200,JSON.stringify(opened.body));
 const v=opened.body.result;assert.equal(v.expiresAt-v.acceptNotBefore,10000);assert.ok(v.acceptNotBefore>=v.serverNow+3000);
 const replay=await action('CUSTOMER_OFFER_AUDIO_COMPLETE',{orderId:id,operationKey:'audio-complete-replay'});assert.equal(replay.body.result.expiresAt,v.expiresAt);
 const list=await action('DISPATCH_MY_OFFERS',{orderIds:[id]});assert.equal(list.body.result.offers[0].customerAudioCompletedAt,v.customerAudioCompletedAt);assert.equal(list.body.result.offers[0].expiresAt,v.expiresAt);
 await em.update('DispatchOffer',offerId(id,'1001'),{expiresAt:Date.now()-1});assert.equal((await action('CUSTOMER_OFFER_AUDIO_COMPLETE',{orderId:id,operationKey:'late-audio'})).status,409);
 assert.equal((await action('DISPATCH_MY_OFFERS',{orderIds:[id]})).body.result.offers.length,0);
 await em.update('RideOrder',id,{status:'cancelled'});
});

test('an acknowledged Customer offer accepts once through the native single-winner claim and publishes the driver',async()=>{
 const id='customer-window-accept',now=Date.now();
 const {offerId}=await import('../src/customer/dispatch.js');
 await em.create('RideOrder',id,required('RideOrder',{status:'pending',timestamp:now,customerPortalOrder:true,dispatchRevision:1,dispatchType:'DISTANCE',dispatchWave:'D1S',dispatchStartedAt:now,customerOfferTimeoutSeconds:10,requestedVehicleClass:'EV_FIELDER',creatorId:'CID-001',createdBy:'09111004',isManualTrip:false,iceOrder:false,dispatchHasClaim:false,acceptedBy:'',acceptedById:'',excludedDriverIds:[],alertExpiresAt:now+120000}));
 await em.create('DispatchOffer',offerId(id,'1001'),required('DispatchOffer',{orderId:id,userId:'1001',phone:'09111001',wave:'D1S',status:'OFFERED',offeredAt:now,acceptNotBefore:now-100,revealNotBefore:now-100,expiresAt:now+60000,customerAudioCompletedAt:0,isVip:false,audioDurationMs:0,distanceMeters:0}));
 const opened=await action('CUSTOMER_OFFER_AUDIO_COMPLETE',{orderId:id,operationKey:'accept-audio'});assert.equal(opened.status,200,JSON.stringify(opened.body));
 const args={orderId:id,operationKey:'actual-exclusive-accept',acceptanceLat:16.5,acceptanceLng:96.2,acceptanceCapturedAt:Date.now(),acceptanceAccuracyMeters:5,driverName:'d1',carNo:'QA-ONLY'};
 assert.equal((await action('ACCEPT_ORDER',args)).body.code,'ACCEPT_LOCKED');
 await new Promise(r=>setTimeout(r,Math.max(0,opened.body.result.acceptNotBefore-Date.now()+30)));
 args.acceptanceCapturedAt=Date.now();const accepted=await action('ACCEPT_ORDER',args);assert.equal(accepted.status,200,JSON.stringify(accepted.body));assert.equal((await action('ACCEPT_ORDER',args)).status,200);
 const claims=(await pool.query('SELECT * FROM app."DispatchClaim" WHERE "orderId"=$1',[id])).rows;assert.equal(claims.length,1);assert.equal(claims[0].winnerUserId,'1001');
 const {runFunction}=await import('../src/compat/functions.js');const order=await em.get('RideOrder',id);
 const published=await runFunction('callmetaxi-push-events-v2',{body:order,headers:{'x-appwrite-event':'databases.mingalarpartaxi.collections.RideOrder.documents.'+id+'.update'}});assert.equal(published.status,200,JSON.stringify(published.body));
 const assigned=await em.get('RideOrder',id);assert.equal(assigned.status,'accepted');assert.equal(assigned.acceptedById,'1001');
 await em.update('RideOrder',id,{status:'cancelled'});
});
