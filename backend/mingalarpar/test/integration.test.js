import test,{before,after} from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import {pool} from '../src/db.js';
import {bootstrap} from '../scripts/bootstrap.js';
import {migrate} from '../scripts/migrate.js';
const sha=s=>crypto.createHash('sha256').update(s).digest('hex');
const BO='/v1/fn/callmetaxi-v39-business-ops-v1';
let app,em,t1,t2,admin;
const call=async(url,body,token)=>{
  const r=await app.inject({method:'POST',url,payload:body,headers:token?{'x-callme-session':token}:{}});
  return {status:r.statusCode,body:r.json(),headers:r.headers};
};
const action=(action,data={},token=t1)=>call(BO,{action,...data,sessionToken:token});
function required(c,overrides={}){
  const schema=JSON.parse(fs.readFileSync(new URL(`../schema/${c}.json`,import.meta.url)));
  return Object.assign(Object.fromEntries(schema.attributes.filter(a=>a.required).map(a=>[a.key,
    a.array?[]:a.type==='boolean'?false:['integer','bigint','float','double'].includes(a.type)?Math.max(0,a.min||0):''])),overrides);
}
before(async()=>{
  assert.match(new URL(process.env.DATABASE_URL).pathname, /_test$/, 'Refuse to reset a non-test database');
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public');
  await bootstrap(); await migrate();
  process.env.PUBLIC_API_ENABLED='true'; process.env.PUSH_DELIVERY_ENABLED='false';
  process.env.STORAGE_DIR='/tmp/mingalar-test-storage';
  const {buildApp}=await import('../src/app.js');
  app=await buildApp({logger:false});
  em=(await import('../src/compat/registry.js')).getEmulator();
  await em.create('AppSettings','settings',required('AppSettings',{
    appCommission:300,adminOrderFee:500,orderIdV2Enabled:true,financeV2Enabled:true,
    cashWithdrawalEnabled:true,adminCommissionEnabled:true,perKmRate:1000,waitingRatePerMin:150,
    extraChargeStart:7000,customExtraCharges:'[]',customHoursPricing:'[]',
  }));
  await em.create('AdminCommissionAccountV2','global',required('AdminCommissionAccountV2',{balance:0,lifetimeEarned:0,lifetimeCleared:0,updatedAt:0,lastLedgerAt:0}));
  await em.create('DispatchRuntimeConfig','dispatch',required('DispatchRuntimeConfig',{distanceWaveSeconds:15,globalStaffSeconds:30}));
  for(const [id,phone,role,userId] of [['d1','09111001','Driver','1001'],['d2','09111002','Driver','1002'],['a1','09111003','Admin','1003'],['c1','09111004','Customer','CID001']]){
    await em.create('UserAccount',id,required('UserAccount',{phone,role,userId,name:id,passcode:sha('fixture-only'),balance:50000,coinBalance:20000,customerTripBalance:20000,vehicleClass:'FIELDER',bannedUntil:0}));
    if(role!=='Customer')await em.create('DriverProfile',`p-${id}`,required('DriverProfile',{phone,name:id,carNo:'TEST-ONLY',vehicleClass:'FIELDER'}));
  }
  const login=async phone=>{
    const r=await call(BO,{action:'ISSUE_SESSION',phone,passcodeProof:sha('fixture-only'),deviceId:'test-device'});
    assert.equal(r.status,200,JSON.stringify(r.body)); return r.body.result.sessionToken;
  };
  t1=await login('09111001');t2=await login('09111002');admin=await login('09111003');
});
after(async()=>{await app?.close();await pool.end();});

test('all nine live handlers load; public health contains no secret',async()=>{
  const r=await app.inject('/healthz'); assert.equal(r.statusCode,200);
  assert.ok(!r.body.includes('fixture-only'));
  const {FUNCTIONS}=await import('../src/compat/functions.js');assert.equal(Object.keys(FUNCTIONS).length,9);
  assert.match((await em.get('UserAccount','d1')).passcode,/^\$argon2id\$/);
  const {legacy}=await import('../src/compat/functions.js');
  const {Api}=legacy();
  const media=new Api({endpoint:'http://mingalarpar-runtime.invalid/v1',project:'6ae4b0900030be62d5e3',key:'in-process'});
  assert.ok(media.publicFileView('pickup_media_bucket','file-01').startsWith(
    (process.env.PUBLIC_API_URL||'https://api.kaitykoko.net').replace(/\/$/,'')+'/v1/storage/'));
});
test('anonymous reads and staff generic money/role writes are blocked',async()=>{
  const base='/v1/databases/mingalarpartaxi/collections/UserAccount/documents';
  assert.equal((await app.inject(base)).statusCode,401);
  for(const token of [t1,admin])for(const data of [{balance:99999},{role:'SuperAdmin'},{coinBalance:99999},{passcode:'replacement'}]){
    const r=await app.inject({method:'PATCH',url:`${base}/d1`,headers:{'x-callme-session':token},payload:{data}});
    assert.equal(r.statusCode,401);
  }
  const own=await app.inject({url:base,headers:{'x-callme-session':t1}});
  assert.equal(own.json().documents.length,1);assert.equal('passcode' in own.json().documents[0],false);
});
test('cold SDK startup without test access gets a numeric 503, not a fatal cast',async()=>{
  const before=process.env.PUBLIC_API_ENABLED;
  try {
    process.env.PUBLIC_API_ENABLED='false';
    for(const url of ['/v1/databases/mingalarpartaxi/collections/AppSettings/documents','/v1/functions/callmetaxi-v39-business-ops-v1/executions']) {
      const r=await app.inject({method:url.includes('/functions/')?'POST':'GET',url,
        headers:{'x-mingalar-transport':'explicit'},...(url.includes('/functions/')?{payload:{body:'{}'}}:{})});
      assert.equal(r.statusCode,503);assert.equal(r.json().code,503);assert.equal(r.json().type,'API_NOT_OPEN');
    }
  } finally {process.env.PUBLIC_API_ENABLED=before;}
});
test('explicit transport authenticates only its header and never sets account cookies',async()=>{
  const url='/v1/databases/mingalarpartaxi/collections/UserAccount/documents';
  const headers={'x-mingalar-transport':'explicit',cookie:`callme_session=${admin}`};
  assert.equal((await app.inject({url,headers})).statusCode,401);
  const own=await app.inject({url,headers:{...headers,'x-callme-session':t1}});
  assert.equal(own.statusCode,200);assert.equal(own.json().documents.length,1);
  assert.equal(own.headers['set-cookie'],undefined);
  const login=await app.inject({method:'POST',url:BO,headers,payload:{action:'ISSUE_SESSION',phone:'09111001',passcodeProof:sha('fixture-only'),deviceId:'test-device'}});
  assert.equal(login.statusCode,200);assert.equal(login.headers['set-cookie'],undefined);
});
test('coin redeem is atomic under retries and rejects operation-key payload changes',async()=>{
  const before=await em.get('UserAccount','d1');
  const body={mode:'WALLET',operationKey:'test-coin-00001'};
  const results=await Promise.all(Array.from({length:6},()=>action('COIN_REDEEM',body)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const after=await em.get('UserAccount','d1');
  assert.equal(after.coinBalance,before.coinBalance-10000);assert.equal(after.balance,before.balance+10000);
  const changed=await action('COIN_REDEEM',{...body,mode:'CODE'});assert.equal(changed.status,409);
  assert.equal(changed.body.code,'IDEMPOTENCY_CONFLICT');
});
test('settlement requires a session and refuses another driver',async()=>{
  const url='/v1/fn/callmetaxi-trip-settlement-v1';
  const payload={action:'SETTLE_TRIP',deviceId:'test-device',trip:{id:'no-order',driverId:'1002',driverPhone:'09111002'}};
  assert.equal((await call(url,payload)).status,401);
  assert.equal((await call(url,payload,t1)).status,403);
});
test('Android manual settlement links its separate trip key to the canonical order and settles once',async()=>{
  const created=await action('CREATE_MANUAL_TRIP',{orderDocumentId:'manual-test',operationKey:'manual-create-01',mode:'meter',dongPrice:0,driverName:'d1',carNo:'TEST-ONLY'});
  assert.equal(created.status,200,JSON.stringify(created.body));
  const order=await em.get('RideOrder','manual-test'),now=Date.now();
  // Actual release payload: the phone's settlement key is NOT the RideOrder document ID.
  const trip={id:`manual:1001:${order.timestamp}`,rideOrderId:'manual-test',driverId:'1001',driverPhone:'09111001',driverName:'d1',carNo:'TEST-ONLY',
    startPoint:'Test A',endPoint:'Test B',startLat:16.8,startLng:96.1,endLat:16.81,endLng:96.11,
    distance:1.2,distanceSteps100m:12,ratePerKm:1000,distanceFare:1200,startFare:7000,
    waitingSeconds:0,waitingRatePerMinute:150,waitingFare:0,extraLines:[],totalExtraChargesFare:0,
    extraChargesMap:{},extraChargesRemovedMap:{},demandFare:0,minusDemandFare:0,minusStops:0,locations:2,
    timestamp:now,startTime:Number(order.timestamp),endTime:now,date:'2026-11-08',routePath:[],
    isManualTrip:true,isAdminOrder:true,isDongOrder:false,dongPrice:0,
    adminOrderCommission:order.adminOrderCommission,appCommission:order.appCommission,
    serviceFee:0,customServiceFee:0,domeFee:0,visibleOrderId:created.body.result.displayId,
    cost:8200+Number(order.adminOrderCommission||0)};
  const before=await em.get('UserAccount','d1');
  const payload={action:'SETTLE_TRIP',deviceId:'test-device',trip};
  const sdkSettle=async(body,token=t1)=>{
    const r=await app.inject({method:'POST',url:'/v1/functions/callmetaxi-trip-settlement-v1/executions',
      headers:{'x-mingalar-transport':'explicit','x-callme-session':token},payload:{body:JSON.stringify(body),async:false}});
    assert.equal(r.statusCode,201);
    return {status:r.json().responseStatusCode,body:JSON.parse(r.json().responseBody)};
  };
  const foreign=await sdkSettle({...payload,trip:{...trip,driverId:'1002',driverPhone:'09111002'}},t2);
  assert.equal(foreign.status,403);assert.equal(foreign.body.code,'SETTLEMENT_DRIVER_MISMATCH');
  const missing=await sdkSettle({...payload,trip:{...trip,rideOrderId:'missing-manual-order'}});
  assert.equal(missing.status,409);assert.equal(missing.body.code,'SETTLEMENT_ORDER_REQUIRED');
  const altered=await sdkSettle({...payload,trip:{...trip,appCommission:order.appCommission+1}});
  assert.equal(altered.status,409);assert.equal(altered.body.code,'SETTLEMENT_COMMISSION_MISMATCH');
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance);
  const results=await Promise.all(Array.from({length:4},()=>sdkSettle(payload)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const after=await em.get('UserAccount','d1');
  assert.equal(after.balance,before.balance-Number(order.appCommission)-Number(order.adminOrderCommission));
  assert.equal(after.coinBalance,before.coinBalance+100);
  const trips=(await em.list('TripRecord',[])).docs;
  assert.equal(trips.length,1);assert.equal(trips[0].customId,'manual-test');
  assert.equal((await em.get('RideOrder','manual-test')).status,'completed');
  // Imported/reused display numbers must not override an exact audited link.
  for(let i=0;i<12;i++)await em.create('TripRecord','old-manual-'+i,required('TripRecord',{
    customId:'unrelated-old-'+i,driverId:'1001',driverPhone:'09111001',isManualTrip:true,
    visibleOrderId:created.body.result.displayId,startTime:now,endTime:now,timestamp:now,cost:8200}));
  const finish=await action('FINISH_MANUAL_TRIP',{orderId:'manual-test',operationKey:'manual-finish-01'});
  assert.equal(finish.status,200,JSON.stringify(finish.body));
  // The cached canonical command remains recoverable even after manual-order cleanup.
  assert.deepEqual(await sdkSettle(payload),results[0]);
  assert.deepEqual(await sdkSettle({...payload,trip:{...trip,id:'another-phone-local-key'}}),results[0]);
  assert.equal((await em.get('UserAccount','d1')).balance,after.balance);
  assert.equal((await em.get('UserAccount','d1')).coinBalance,after.coinBalance);
  const completed=await action('ORDER_SYSTEM_EVENT',{orderId:'manual-test',event:'completed',operationKey:'manual-completed-after-cleanup'});
  assert.equal(completed.status,200,JSON.stringify(completed.body));assert.equal(completed.body.result.duplicate,true);
});
test('private offer wake-up is owner-only, read-only, and never grants an orphan order',async()=>{
  const base='/v1/databases/mingalarpartaxi/collections/DispatchOffer/documents';
  await em.create('DispatchOffer','a-foreign-signal',required('DispatchOffer',{orderId:'no-real-order',userId:'1002',phone:'09111002',status:'OFFERED',distanceMeters:42}));
  await em.create('DispatchOffer','z-owned-signal',required('DispatchOffer',{orderId:'no-real-order',userId:'1001',phone:'09111001',status:'OFFERED',distanceMeters:42}));
  assert.equal((await app.inject(base)).statusCode,401);
  const page=await app.inject({url:base+'?queries[]='+encodeURIComponent(JSON.stringify({method:'limit',values:[1]})),headers:{'x-callme-session':t1}});
  assert.equal(page.statusCode,200);assert.equal(page.json().documents.length,1);
  const owned=page.json().documents[0];assert.equal(owned.userId,'1001');
  for(const k of ['phone','distanceMeters','wave','acceptNotBefore','revealNotBefore'])assert.equal(k in owned,false);
  assert.equal((await app.inject({url:base+'/a-foreign-signal',headers:{'x-callme-session':t1}})).statusCode,404);
  for(const method of ['POST','PATCH','DELETE']) {
    const r=await app.inject({method,url:base+(method==='POST'?'':'/z-owned-signal'),headers:{'x-callme-session':admin},
      ...(method==='DELETE'?{}:{payload:{documentId:'forged-offer',data:{status:'CLAIMED'}}})});
    assert.equal(r.statusCode,401);
  }
  const canonical=await action('DISPATCH_MY_OFFERS',{orderIds:['no-real-order']});
  assert.equal(canonical.status,200);assert.deepEqual(canonical.body.result.offers,[]);
  const url='/v1/realtime?channels[]=databases.mingalarpartaxi.collections.DispatchOffer.documents';
  const one=await app.injectWS(url,{headers:{'x-mingalar-transport':'explicit','x-callme-session':t1}});
  const other=await app.injectWS(url,{headers:{'x-mingalar-transport':'explicit','x-callme-session':admin}});
  const {realtimeStats}=await import('../src/public/realtime.js');
  const readyUntil=Date.now()+3000;
  while(realtimeStats().sockets<2&&Date.now()<readyUntil)await new Promise(r=>setTimeout(r,5));
  assert.equal(realtimeStats().sockets,2,'both subscriptions must authenticate before publishing');
  const leaked=[];other.on('message',raw=>{const m=JSON.parse(String(raw));if(m.type==='event')leaked.push(m);});
  try {
    const received=new Promise((resolve,reject)=>{
      const timeout=setTimeout(()=>reject(new Error('Private offer signal timeout')),3000);
      one.on('message',raw=>{const m=JSON.parse(String(raw));if(m.type==='event'&&m.data.payload.$id==='rt-owned-signal'){clearTimeout(timeout);resolve(m);}});
    });
    await em.create('DispatchOffer','rt-owned-signal',required('DispatchOffer',{orderId:'no-real-order',userId:'1001',phone:'09111001',status:'OFFERED',distanceMeters:42}));
    const event=await received;assert.equal(event.data.payload.userId,'1001');assert.equal('phone' in event.data.payload,false);
    await new Promise(r=>setTimeout(r,100));assert.equal(leaked.length,0);
  } finally {one.terminate();other.terminate();}
});
test('faster delivery preserves Mingalarpar offer assignment, accept deadline and exclusions',async()=>{
  const orderId='mingalar-rule-gate',deadline=Date.now()+60000;
  await em.create('RideOrder',orderId,required('RideOrder',{status:'pending',isManualTrip:false,iceOrder:false,
    creatorId:'1003',createdBy:'09111003',isAdminOrder:true,requestedVehicleClass:'FIELDER',
    dispatchType:'GLOBAL',dispatchWave:'GLOBAL_READY',dispatchRevision:1,dispatchStartedAt:Date.now(),paymentMethod:'CASH'}));
  for(const [id,phone]of [['gate-pos1','09111001'],['gate-pos2','09111002']])await em.create('ActiveDriverLocation',id,required('ActiveDriverLocation',{phone,lat:16.8,lng:96.1,lastUpdated:Date.now()}));
  await em.create('DispatchOffer',`sdo_${sha(`${orderId}:1001`).slice(0,30)}`,required('DispatchOffer',{
    orderId,userId:'1001',phone:'09111001',wave:'GLOBAL',status:'OFFERED',offeredAt:Date.now(),acceptNotBefore:deadline,revealNotBefore:deadline}));
  const locked=await action('ACCEPT_ORDER',{orderId,operationKey:'rule-gate-locked',driverName:'d1',carNo:'TEST-ONLY'});
  assert.equal(locked.status,409);assert.equal(locked.body.code,'ACCEPT_LOCKED');
  const absent=await action('ACCEPT_ORDER',{orderId,operationKey:'rule-gate-unoffered',driverName:'d2',carNo:'TEST-ONLY'},t2);
  assert.equal(absent.status,403);assert.equal(absent.body.code,'DISPATCH_NOT_OFFERED');
  await em.update('RideOrder',orderId,{excludedDriverIds:['1001']});
  const excluded=await action('ACCEPT_ORDER',{orderId,operationKey:'rule-gate-excluded',driverName:'d1',carNo:'TEST-ONLY'});
  assert.equal(excluded.status,403);assert.equal(excluded.body.code,'DISPATCH_EXCLUDED');
  const order=await em.get('RideOrder',orderId);assert.equal(order.status,'pending');assert.equal(order.dispatchWave,'GLOBAL_READY');
});
test('two drivers racing to accept the same order yield exactly one winner',async()=>{
  await em.create('RideOrder','race-order',required('RideOrder',{status:'pending',isManualTrip:false,iceOrder:false,
    creatorId:'1003',createdBy:'09111003',isAdminOrder:true,requestedVehicleClass:'FIELDER',
    dispatchType:'GLOBAL',dispatchWave:'GLOBAL_READY',dispatchRevision:1,dispatchStartedAt:Date.now(),paymentMethod:'CASH'}));
  for(const [id,phone] of [['pos1','09111001'],['pos2','09111002']])await em.create('ActiveDriverLocation',id,required('ActiveDriverLocation',{phone,lat:16.8,lng:96.1,lastUpdated:Date.now()}));
  for(const [userId,phone]of [['1001','09111001'],['1002','09111002']])await em.create('DispatchOffer',`sdo_${sha(`race-order:${userId}`).slice(0,30)}`,
    required('DispatchOffer',{orderId:'race-order',userId,phone,wave:'GLOBAL',status:'OFFERED',offeredAt:Date.now(),acceptNotBefore:0,revealNotBefore:0}));
  const results=await Promise.all([t1,t2].map((token,i)=>action('ACCEPT_ORDER',{orderId:'race-order',operationKey:`race-accept-${i}`,driverName:`d${i+1}`,carNo:'TEST-ONLY'},token)));
  assert.equal(results.filter(r=>r.status===200 && r.body.ok).length,1,JSON.stringify(results));
  const accepted=await em.get('RideOrder','race-order');assert.equal(accepted.dispatchHasClaim,true);
  const claims=(await em.list('DispatchClaim',[])).docs.filter(c=>c.orderId==='race-order');
  assert.equal(claims.length,1);assert.ok(['1001','1002'].includes(claims[0].winnerUserId));
});
test('driver deposit approval by repeated requests credits exactly once',async()=>{
  await em.create('TopUpRecord','deposit-test',required('TopUpRecord',{userId:'1002',driverPhone:'09111002',amount:5000,paymentMethod:'KPay',status:'pending',type:'deposit'}));
  const before=(await em.get('UserAccount','d2')).balance;
  const results=await Promise.all(Array.from({length:5},(_,i)=>action('REVIEW_WALLET_DEPOSIT',{requestId:'deposit-test',decision:'approve',operationKey:`deposit-review-${i}`},admin)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  assert.equal((await em.get('UserAccount','d2')).balance,before+5000);
  assert.equal((await em.get('TopUpRecord','deposit-test')).status,'completed');
});
test('customer partial wallet settlement keeps balances nonnegative and pays only the wallet portion',async()=>{
  await em.update('UserAccount','c1',{customerTripBalance:1500});
  await em.create('RideOrder','customer-pay',required('RideOrder',{status:'in_progress',isManualTrip:false,iceOrder:false,
    customerPortalOrder:true,creatorId:'CID001',createdBy:'09111004',acceptedById:'1002',acceptedBy:'09111002',
    requestedVehicleClass:'FIELDER',paymentMethod:'WALLET',isDongOrder:true,dongPrice:10000,appCommission:300,adminOrderCommission:500}));
  const now=Date.now(),before=await em.get('UserAccount','d2');
  const trip={id:'customer-pay',driverId:'1002',driverPhone:'09111002',driverName:'d2',carNo:'TEST-ONLY',
    startPoint:'A',endPoint:'B',startLat:16.8,startLng:96.1,endLat:16.81,endLng:96.11,
    distance:1,distanceSteps100m:10,ratePerKm:0,distanceFare:0,startFare:0,waitingSeconds:0,waitingRatePerMinute:0,waitingFare:0,
    extraLines:[],totalExtraChargesFare:0,extraChargesMap:{},extraChargesRemovedMap:{},demandFare:0,minusDemandFare:0,minusStops:0,locations:2,
    timestamp:now,startTime:now-10000,endTime:now,date:'2026-11-08',routePath:[],isManualTrip:false,isAdminOrder:false,
    isDongOrder:true,dongPrice:10000,adminOrderCommission:500,appCommission:300,serviceFee:0,customServiceFee:0,domeFee:0,
    cost:10500,paymentMethod:'WALLET'};
  const r=await call('/v1/fn/callmetaxi-trip-settlement-v1',{action:'SETTLE_TRIP',deviceId:'test-device',trip},t2);
  assert.equal(r.status,200,JSON.stringify(r.body));assert.equal(r.body.walletPaidKs,1500);assert.equal(r.body.cashDueKs,9000);
  assert.equal((await em.get('UserAccount','c1')).customerTripBalance,0);
  assert.equal((await em.get('UserAccount','d2')).balance,before.balance+1500-800);
  const audit=JSON.parse(r.body.fareAuditJson);assert.equal(audit.driverWalletSnapshotV1.amount,before.balance+700);
});
test('top-up validation rejects an orphan before inserting it',async()=>{
  await assert.rejects(em.create('TopUpRecord','bad-topup',required('TopUpRecord',{type:'deposit',status:'pending',amount:1000})),/identity/);
  assert.equal((await pool.query('SELECT 1 FROM app."TopUpRecord" WHERE "$id"=$1',['bad-topup'])).rowCount,0);
});
test('media is owner-scoped, private and traversal-safe',async()=>{
  async function upload(id){
    const form=new FormData();form.append('fileId',id);form.append('file',new Blob([Buffer.from([255,216,255,217])],{type:'image/jpeg'}),'fixture.jpg');
    const request=new Request('http://local/',{method:'POST',body:form});
    return app.inject({method:'POST',url:'/v1/storage/buckets/pickup_media_bucket/files',
      headers:{'content-type':request.headers.get('content-type'),'x-callme-session':t1},payload:Buffer.from(await request.arrayBuffer())});
  }
  const up=await upload('private-file');assert.equal(up.statusCode,201,up.body);
  const url='/v1/storage/buckets/pickup_media_bucket/files/private-file/view';
  assert.equal((await app.inject(url)).statusCode,401);
  assert.equal((await app.inject({url,headers:{'x-callme-session':t2}})).statusCode,401);
  const own=await app.inject({url,headers:{'x-callme-session':t1}});assert.equal(own.statusCode,200);assert.equal(own.headers['cache-control'],'private, no-store');
  assert.equal((await upload('../escape')).statusCode,404);
  const stolen=await app.inject({method:'POST',url:'/v1/databases/mingalarpartaxi/collections/ChatMessage/documents',headers:{'x-callme-session':t2},
    payload:{documentId:'stolen-media-reference',data:required('ChatMessage',{senderId:'1002',senderPhone:'09111002',chatCategory:'public_messages',
      imageBase64:'https://api.kaitykoko.net'+url,text:'synthetic fixture'})}});
  assert.equal(stolen.statusCode,403,stolen.body);
  assert.equal((await app.inject({url,headers:{'x-callme-session':t2}})).statusCode,401);
  // AnnouncementV1 audio uploaded by staff is readable by signed-in drivers (not 401).
  const annForm=new FormData();annForm.append('fileId','ann-audio-1');annForm.append('file',new Blob([Buffer.from('ID3ann')],{type:'audio/mpeg'}),'ann.mp3');
  const annReq=new Request('http://local/',{method:'POST',body:annForm});
  const annUp=await app.inject({method:'POST',url:'/v1/storage/buckets/pickup_media_bucket/files',
    headers:{'content-type':annReq.headers.get('content-type'),'x-callme-session':admin},payload:Buffer.from(await annReq.arrayBuffer())});
  assert.equal(annUp.statusCode,201,annUp.body);
  const annUrl='/v1/storage/buckets/pickup_media_bucket/files/ann-audio-1/view';
  assert.equal((await app.inject({url:annUrl,headers:{'x-callme-session':t2}})).statusCode,401,'unreferenced file still denied');
  await em.create('AnnouncementV1','ann-doc-1',required('AnnouncementV1',{audioFileId:'ann-audio-1',audioUrl:'https://api.kaitykoko.net'+annUrl,status:'active',createdAt:Date.now()}));
  assert.equal((await app.inject({url:annUrl,headers:{'x-callme-session':t2}})).statusCode,200,'signed-in driver can read AnnouncementV1 audio');
  assert.equal((await app.inject(annUrl)).statusCode,401,'anonymous still denied');
});
test('deposit submission is canonical, atomic, retry-safe and requires an owned receipt',async()=>{
  const before=await em.get('UserAccount','d1');
  const body={amount:4321,slipFileId:'private-file',paymentMethod:'KBZPay',operationKey:'owned-deposit-submit',userId:'1002'};
  const results=await Promise.all(Array.from({length:4},()=>action('WALLET_DEPOSIT_SUBMIT',body)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const ids=results.map(r=>r.body.result.requestId);assert.equal(new Set(ids).size,1);
  const request=await em.get('TopUpRecord',ids[0]);
  assert.equal(request.userId,'1001');assert.equal(request.driverPhone,'09111001');assert.equal(request.status,'pending');
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance);
  assert.equal((await action('WALLET_DEPOSIT_SUBMIT',{...body,amount:5000})).status,409);
  assert.equal((await action('WALLET_DEPOSIT_SUBMIT',{...body,operationKey:'admin-stolen-slip'},admin)).status,403);
});
test('profile save commits account, profile and canonical vehicle together; stale edits roll back',async()=>{
  const before=await em.get('UserAccount','d1');
  const body={phone:'09111001',name:'Synthetic profile update',carType:'EV',carNo:'TEST-EV',township:'Fixture',
    vehicleClass:'EV',expectedVehicleClass:'FIELDER',operationKey:'atomic-profile-save'};
  const results=await Promise.all(Array.from({length:3},()=>action('PROFILE_SAVE',body)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const account=await em.get('UserAccount','d1'),profile=await em.get('DriverProfile','p-d1');
  assert.equal(account.name,body.name);assert.equal(profile.name,body.name);
  assert.equal(account.vehicleClass,'EV');assert.equal(profile.vehicleClass,'EV');
  assert.equal(account.balance,before.balance);
  assert.equal((await em.get('VehicleClassLockV1','d1')).vehicleClass,'EV');
  const stale=await action('PROFILE_SAVE',{...body,name:'Must roll back',vehicleClass:'OTHERS',operationKey:'stale-profile-save'});
  assert.equal(stale.status,409,JSON.stringify(stale.body));
  assert.equal((await em.get('UserAccount','d1')).name,body.name);
  assert.equal((await em.get('DriverProfile','p-d1')).name,body.name);
  assert.equal((await action('PROFILE_SAVE',{...body,phone:'09111002',operationKey:'cross-profile-save'})).status,403);
});
test('manual flag cannot fabricate an order or bypass canonical commission',async()=>{
  const r=await call('/v1/fn/callmetaxi-trip-settlement-v1',{action:'SETTLE_TRIP',deviceId:'test-device',
    trip:{id:'fabricated-trip',driverId:'1001',driverPhone:'09111001',isManualTrip:true}},t1);
  assert.equal(r.status,409);assert.equal(r.body.code,'SETTLEMENT_ORDER_REQUIRED');
});
test('write and event outbox commit together; rollback emits no phantom jobs',async()=>{
  const {runNative}=await import('../src/compat/functions.js');
  await assert.rejects(runNative(async({em})=>{await em.create('RideOrder','rollback-order',required('RideOrder',{status:'pending'}));throw new Error('fixture-rollback');}),/fixture-rollback/);
  assert.equal((await pool.query("SELECT 1 FROM jobs WHERE payload->'doc'->>'$id'='rollback-order'")).rowCount,0);
  await em.create('RideOrder','expired-order',required('RideOrder',{status:'pending',isManualTrip:false,iceOrder:false}));
  assert.ok((await pool.query("SELECT 1 FROM jobs WHERE payload->'doc'->>'$id'='expired-order'")).rowCount>=2);
  await pool.query('UPDATE app."RideOrder" SET "$createdAt"=now()-interval \'4 minutes\' WHERE "$id"=$1',['expired-order']);
  const {runFunction}=await import('../src/compat/functions.js');
  const out=await runFunction('mingalarpar-order-expiry-v2',{body:{orderId:'expired-order'}});
  assert.equal(out.status,200,JSON.stringify(out));assert.equal(out.body.frozen,true);
  assert.equal((await em.get('RideOrder','expired-order')).iceOrder,true);
});
test('a failed leased job is retained and an abandoned lease is recoverable',async()=>{
  await pool.query('DELETE FROM jobs');
  const {runOneJob}=await import('../src/jobs.js');
  await pool.query("INSERT INTO jobs(kind,payload) VALUES('fn_event',$1)",[{fn:'does-not-exist',doc:{}}]);
  assert.equal(await runOneJob(),true);
  let r=(await pool.query('SELECT * FROM jobs')).rows[0];assert.equal(r.attempts,1);assert.equal(r.locked_at,null);
  await pool.query("UPDATE jobs SET locked_at=now()-interval '3 minutes',locked_by='crashed',run_at=now()-interval '1 minute'");
  assert.equal(await runOneJob(),true);
  r=(await pool.query('SELECT * FROM jobs')).rows[0];assert.equal(r.attempts,2);assert.equal(r.locked_at,null);
});
test('realtime isolates private chats and closes a revoked session',async()=>{
  await em.create('RideOrder','private-chat-order',required('RideOrder',{status:'accepted',creatorId:'1001',createdBy:'09111001',acceptedById:'1003',acceptedBy:'09111003'}));
  const url='/v1/realtime?channels[]=databases.mingalarpartaxi.collections.ChatMessage.documents';
  const one=await app.injectWS(url,{headers:{cookie:`callme_session=${t1}`}});
  const two=await app.injectWS(url,{headers:{cookie:`callme_session=${t2}`}});
  const events=[];two.on('message',data=>{try{const m=JSON.parse(String(data));if(m.type==='event')events.push(m.data.payload.$id);}catch{}});
  const receive=(socket,id)=>new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{socket.off('message',listener);reject(new Error('Realtime event timeout'));},3000);
    const listener=data=>{const m=JSON.parse(String(data));if(m.type==='event' && m.data.payload.$id===id){clearTimeout(timer);socket.off('message',listener);resolve(m);}};
    socket.on('message',listener);
  });
  try{
    const wait=receive(one,'private-message');
    await em.create('ChatMessage','private-message',required('ChatMessage',{chatCategory:'private_messages',channelId:'private-chat-order',senderId:'1001',senderPhone:'09111001',text:'synthetic private fixture'}));
    await wait;await new Promise(r=>setTimeout(r,150));assert.equal(events.includes('private-message'),false);
    const closed=new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Revoked socket stayed open')),3000);two.once('close',()=>{clearTimeout(timer);resolve();});});
    const session=(await em.list('LegacySessionV2',[JSON.stringify({method:'equal',attribute:'tokenHash',values:[sha(t2)]})])).docs[0];
    await em.update('LegacySessionV2',session.$id,{revoked:true});await closed;
    const r=await app.inject({url:'/v1/databases/mingalarpartaxi/collections/UserAccount/documents',headers:{'x-callme-session':t2}});assert.equal(r.statusCode,401);
  }finally{one.terminate();two.terminate();}
});
test('public registration cannot select a staff role; approval is atomic and retry-safe',async()=>{
  const applicant={phone:'099990001',name:'Synthetic applicant',passcodeProof:sha('registration-only'),
    requestedRole:'Driver',vehicleClass:'EV',carNo:'TEST-REG',carType:'EV',township:'Fixture'};
  assert.equal((await action('PUBLIC_REGISTRATION_SUBMIT',{...applicant,requestedRole:'Admin'},'')).status,400);
  const submitted=await action('PUBLIC_REGISTRATION_SUBMIT',applicant,'');
  assert.equal(submitted.status,200,JSON.stringify(submitted.body));
  const requestId=submitted.body.result.requestId;
  assert.equal((await action('REGISTRATION_REVIEW',{requestId,decision:'approve',operationKey:'unauthorized-review'},t1)).status,403);
  const results=await Promise.all(Array.from({length:4},(_,i)=>action('REGISTRATION_REVIEW',{
    requestId,decision:'approve',selectedRole:'Driver',initialWallet:6000,operationKey:`registration-review-${i}`},admin)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const account=await em.get('UserAccount',results[0].body.result.accountId||results.find(r=>r.body.result.accountId).body.result.accountId);
  assert.equal(account.balance,6000);assert.equal(account.vehicleClass,'EV');assert.match(account.passcode,/^\$argon2id\$/);
  assert.equal((await pool.query('SELECT count(*)::int n FROM app."UserAccount" WHERE phone=$1',[applicant.phone])).rows[0].n,1);
  assert.equal((await pool.query('SELECT count(*)::int n FROM app."WalletHistory" WHERE "userId"=$1 AND type=$2',[account.userId,'initial_wallet'])).rows[0].n,1);
  assert.equal((await pool.query('SELECT count(*)::int n FROM app."DriverProfile" WHERE phone=$1',[applicant.phone])).rows[0].n,1);
  const newLogin=await call(BO,{action:'ISSUE_SESSION',phone:applicant.phone,passcodeProof:applicant.passcodeProof,deviceId:'registration-device'});
  assert.equal(newLogin.status,200,JSON.stringify(newLogin.body));
  const changed=await action('ACCOUNT_PASSCODE_CHANGE',{oldPasscodeProof:applicant.passcodeProof,newPasscodeProof:sha('new-registration-only'),operationKey:'passcode-change'},newLogin.body.result.sessionToken);
  assert.equal(changed.status,200,JSON.stringify(changed.body));
  assert.equal((await app.inject({url:'/v1/databases/mingalarpartaxi/collections/UserAccount/documents',headers:{'x-callme-session':newLogin.body.result.sessionToken}})).statusCode,401);
  assert.equal((await call(BO,{action:'ISSUE_SESSION',phone:applicant.phone,passcodeProof:applicant.passcodeProof,deviceId:'registration-device'})).status,401);
  assert.equal((await call(BO,{action:'ISSUE_SESSION',phone:applicant.phone,passcodeProof:sha('new-registration-only'),deviceId:'registration-device'})).status,200);
});
test('account delete is permanent: history rows stay, login ends, phone is free, User ID is never reused (owner rule)',async()=>{
  const id='delete-fixture',phone='09999900009',userId='9999';
  await em.create('UserAccount',id,required('UserAccount',{phone,userId,role:'Driver',name:'Synthetic delete fixture',
    passcode:sha('delete-only'),balance:4321,vehicleClass:'FIELDER',bannedUntil:0}));
  await em.create('WalletHistory','delete-history',required('WalletHistory',{userId,amount:4321,type:'fixture',description:'Retained fixture',timestamp:Date.now()}));
  const login=await call(BO,{action:'ISSUE_SESSION',phone,passcodeProof:sha('delete-only'),deviceId:'delete-device'});
  assert.equal(login.status,200);
  const body={accountId:id,reason:'Synthetic delete verification',operationKey:'delete-fixture-command'};
  assert.equal((await action('ACCOUNT_ADMIN_ARCHIVE',body,t1)).status,403);
  const result=await action('ACCOUNT_ADMIN_ARCHIVE',body,admin);assert.equal(result.status,200,JSON.stringify(result.body));
  assert.equal(result.body.result.deleted,true);
  assert.equal((await action('ACCOUNT_ADMIN_ARCHIVE',body,admin)).status,200); // same command replayed
  await assert.rejects(em.get('UserAccount',id),e=>e.status===404);
  assert.equal((await em.get('WalletHistory','delete-history')).amount,4321);
  const get='/v1/databases/mingalarpartaxi/collections/UserAccount/documents';
  assert.equal((await app.inject({url:get,headers:{'x-callme-session':login.body.result.sessionToken}})).statusCode,401);
  assert.notEqual((await call(BO,{action:'ISSUE_SESSION',phone,passcodeProof:sha('delete-only'),deviceId:'delete-device'})).status,200);
  assert.equal((await pool.query('SELECT 1 FROM backend_retired_user_id WHERE user_id=$1',[userId])).rowCount,1);
  const {retiredIdentifierNumbers}=await import('../src/native/retired-ids.js');
  assert.ok((await retiredIdentifierNumbers('numeric')).includes(9999));
  await em.create('UserAccount','delete-fixture-2',required('UserAccount',{phone,userId:'9998',role:'Customer',name:'New owner of the phone',
    passcode:sha('x'),balance:0,bannedUntil:0}));
  await em.delete('UserAccount','delete-fixture-2');
});
test('customer delete removes the customer from staff search',async()=>{
  await em.create('UserAccount','archive-customer',required('UserAccount',{phone:'09999900011',userId:'ARC001',role:'Customer',
    name:'Synthetic Delete Customer',passcode:sha('delete-only'),balance:0,customerTripBalance:2345,bannedUntil:0}));
  assert.equal((await action('CUSTOMER_ADMIN_LIST',{search:'Synthetic Delete Customer'},t1)).status,403);
  const before=await action('CUSTOMER_ADMIN_LIST',{search:'Synthetic Delete Customer'},admin);
  assert.equal(before.status,200,JSON.stringify(before.body));assert.equal(before.body.result.items.length,1);
  const deleted=await action('CUSTOMER_ADMIN_DELETE',{userId:'ARC001',operationKey:'delete-customer-fixture'},admin);
  assert.equal(deleted.status,200,JSON.stringify(deleted.body));assert.equal(deleted.body.result.deleted,true);
  const after=await action('CUSTOMER_ADMIN_LIST',{search:'Synthetic Delete Customer'},admin);
  assert.equal(after.body.result.items.length,0);assert.equal(after.body.result.total,0);
});
test('native driver redeem retries have one debit/credit and reject altered payloads',async()=>{
  const before=await em.get('UserAccount','d1');
  const body={amount:3000,operationKey:'driver-redeem-generate'};
  const results=await Promise.all(Array.from({length:4},()=>action('DRIVER_REDEEM_GENERATE',body)));
  for(const r of results)assert.equal(r.status,200,JSON.stringify(r.body));
  const code=results[0].body.result.code;assert.ok(results.every(r=>r.body.result.code===code));
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance-3000);
  assert.equal((await action('DRIVER_REDEEM_GENERATE',{...body,amount:4000})).status,409);
  const apply={code,operationKey:'driver-redeem-apply'};
  const credits=await Promise.all(Array.from({length:4},()=>action('DRIVER_REDEEM_APPLY',apply)));
  for(const r of credits)assert.equal(r.status,200,JSON.stringify(r.body));
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance);
});
test('direct wallet adjustment selects the target wallet and cash rejection refunds once',async()=>{
  const customer=await em.get('UserAccount','c1');
  const credits=await Promise.all(Array.from({length:4},()=>action('DIRECT_DEPOSIT',{
    targetUserId:'CID001',amount:2500,operationKey:'direct-customer-credit'},admin)));
  for(const r of credits)assert.equal(r.status,200,JSON.stringify(r.body));
  const updated=await em.get('UserAccount','c1');
  assert.equal(updated.customerTripBalance,customer.customerTripBalance+2500);assert.equal(updated.balance,customer.balance);
  const before=await em.get('UserAccount','d1');
  const requests=await Promise.all(Array.from({length:4},()=>action('SUBMIT_CASH_WITHDRAWAL',{
    amount:2000,kpayNumber:'099990001',operationKey:'withdrawal-submit'})));
  for(const r of requests)assert.equal(r.status,200,JSON.stringify(r.body));
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance-2000);
  const requestId=requests[0].body.result.requestId;
  const reviews=await Promise.all(Array.from({length:4},(_,i)=>action('REVIEW_CASH_WITHDRAWAL',{
    requestId,decision:'reject',rejectReason:'synthetic test',operationKey:`withdrawal-reject-${i}`},admin)));
  for(const r of reviews)assert.equal(r.status,200,JSON.stringify(r.body));
  assert.equal((await em.get('UserAccount','d1')).balance,before.balance);
});
test('ownership is applied before list pagination and field selection',async()=>{
  await em.create('WalletHistory','aaa-other-wallet',{userId:'1002',amount:10,timestamp:Date.now()});
  await em.create('WalletHistory','zzz-own-wallet',{userId:'1001',amount:20,timestamp:Date.now()});
  const queries=[{method:'orderAsc',attribute:'$id'},{method:'limit',values:[1]},{method:'select',values:['amount']}];
  const url='/v1/databases/mingalarpartaxi/collections/WalletHistory/documents?'+queries.map(q=>'queries[]='+encodeURIComponent(JSON.stringify(q))).join('&');
  const r=await app.inject({url,headers:{'x-callme-session':t1}});
  assert.equal(r.statusCode,200,r.body);assert.equal(r.json().documents.length,1);
  const id=r.json().documents[0].$id;assert.notEqual(id,'aaa-other-wallet');
  assert.equal((await em.get('WalletHistory',id)).userId,'1001');
});
test('self-registration-only staff management enforces role limits and audited vehicle resets',async()=>{
  const body={phone:'099990002',passcodeProof:sha('staff-create-only'),role:'Driver',vehicleClass:'FIELDER',name:'Synthetic staff created',
    initialWallet:1234,operationKey:'staff-create-driver'};
  assert.equal((await action('ACCOUNT_ADMIN_CREATE',body,t1)).status,410);
  assert.equal((await action('ACCOUNT_ADMIN_CREATE',{...body,role:'Admin',operationKey:'staff-cannot-create-admin'},admin)).status,410);
  const disabled=await action('ACCOUNT_ADMIN_CREATE',body,admin);assert.equal(disabled.status,410);assert.equal(disabled.body.code,'SELF_REGISTRATION_REQUIRED');
  assert.equal((await pool.query('SELECT 1 FROM app."UserAccount" WHERE phone=$1',[body.phone])).rowCount,0);
  const id='staff-managed-fixture';
  const account=await em.create('UserAccount',id,required('UserAccount',{phone:body.phone,passcode:body.passcodeProof,role:'Driver',vehicleClass:'FIELDER',userId:'MANAGED-FIX',name:body.name,balance:1234,bannedUntil:0}));
  await em.create('DriverProfile','staff-managed-profile',required('DriverProfile',{phone:body.phone,name:body.name,vehicleClass:'FIELDER'}));
  const edit=await action('ACCOUNT_ADMIN_EDIT',{accountId:id,name:'Synthetic updated',profile:{carNo:'FIXTURE-ONLY',hasCng:true},
    expectedEpochMs:Date.parse(account.$updatedAt),operationKey:'staff-edit-driver'},admin);
  assert.equal(edit.status,200,JSON.stringify(edit.body));
  assert.equal((await em.get('UserAccount',id)).name,'Synthetic updated');
  const stale=await action('ACCOUNT_ADMIN_EDIT',{accountId:id,name:'Must roll back',expectedEpochMs:1,operationKey:'staff-stale-edit'},admin);
  assert.equal(stale.status,409);assert.equal(stale.body.code,'ACCOUNT_STATE_CHANGED');
  assert.equal((await action('MANAGE_USER_ROLE',{targetUserId:account.userId,newRole:'Admin',operationKey:'staff-promote-admin'},admin)).status,403);
  const reset=await action('ACCOUNT_ADMIN_RESET_PASSWORD',{accountId:id,newPasscodeProof:sha('unique-temporary-fixture'),reason:'Synthetic reset',operationKey:'staff-reset-driver'},admin);
  assert.equal(reset.status,200,JSON.stringify(reset.body));
  const old=await call(BO,{action:'ISSUE_SESSION',phone:body.phone,passcodeProof:body.passcodeProof,deviceId:'staff-fixture'});
  assert.equal(old.status,401);
  const logged=await call(BO,{action:'ISSUE_SESSION',phone:body.phone,passcodeProof:sha('unique-temporary-fixture'),deviceId:'staff-fixture'});
  assert.equal(logged.status,200,JSON.stringify(logged.body));
  const resetVehicle=await action('ACCOUNT_ADMIN_RESET_VEHICLE',{accountId:id,reason:'Synthetic class reset',operationKey:'staff-reset-vehicle'},admin);
  assert.equal(resetVehicle.status,200,JSON.stringify(resetVehicle.body));
  const next=await call(BO,{action:'ISSUE_SESSION',phone:body.phone,passcodeProof:sha('unique-temporary-fixture'),deviceId:'staff-fixture'});
  assert.equal(next.status,200,JSON.stringify(next.body));const token=next.body.result.sessionToken;
  const state=await action('PROFILE_VEHICLE_CLASS_STATE',{},token);assert.equal(state.status,200,JSON.stringify(state.body));assert.equal(state.body.result.promptRequired,true);
  const blocked=await action('CREATE_ORDER',{operationKey:'reset-driver-cannot-order'},token);assert.equal(blocked.status,428);
  const selected=await action('PROFILE_VEHICLE_CLASS_SET_ONCE',{vehicleClass:'EV',operationKey:'reset-driver-select'},token);
  assert.equal(selected.status,200,JSON.stringify(selected.body));assert.equal(selected.body.result.vehicleClass,'EV');
  assert.equal((await pool.query('SELECT 1 FROM backend_account_vehicle_reset WHERE account_id=$1',[id])).rowCount,0);
  assert.equal((await em.get('VehicleClassLockV1',id)).vehicleClass,'EV');
  await em.create('UserAccount','monitor-fixture',required('UserAccount',{phone:'099990003',userId:'MON-FIX',role:'Monitor',passcode:sha('monitor-fixture'),bannedUntil:0}));
  const monitor=await call(BO,{action:'ISSUE_SESSION',phone:'099990003',passcodeProof:sha('monitor-fixture'),deviceId:'monitor-fixture'});
  assert.equal(monitor.status,200,JSON.stringify(monitor.body));
  const monitorToken=monitor.body.result.sessionToken;
  assert.equal((await action('ACCOUNT_ADMIN_CREATE',{...body,phone:'099990004',operationKey:'monitor-cannot-create'},monitorToken)).status,410);
  assert.equal((await action('ACCOUNT_ADMIN_SET_BAN',{accountId:id,bannedUntil:0,reason:'Synthetic Monitor unban',operationKey:'monitor-may-unban-driver'},monitorToken)).status,200);
  assert.equal((await action('ACCOUNT_ADMIN_RESET_PASSWORD',{accountId:id,newPasscodeProof:sha('monitor-reset-fixture'),reason:'Synthetic Monitor reset',operationKey:'monitor-may-reset-driver'},monitorToken)).status,200);
  assert.equal((await action('ACCOUNT_ADMIN_SET_BAN',{accountId:'a1',bannedUntil:0,reason:'Forbidden staff target',operationKey:'monitor-cannot-ban-staff'},monitorToken)).status,403);
  assert.equal((await action('ACCOUNT_ADMIN_RESET_PASSWORD',{accountId:'a1',newPasscodeProof:sha('forbidden'),reason:'Forbidden staff target',operationKey:'monitor-cannot-reset-staff'},monitorToken)).status,403);
  assert.equal((await action('ACCOUNT_ADMIN_ARCHIVE',{accountId:id,reason:'Forbidden archive',operationKey:'monitor-cannot-archive'},monitorToken)).status,403);
  assert.equal((await action('CUSTOMER_ADMIN_SET_BAN',{userId:'CID001',bannedUntil:0,operationKey:'monitor-customer-unban'},monitorToken)).status,200);
  const customerReset=await action('CUSTOMER_ADMIN_RESET_PASSWORD',{userId:'CID001',passcodeProof:sha('monitor-customer-temporary'),operationKey:'monitor-customer-reset'},monitorToken);
  assert.equal(customerReset.status,200,JSON.stringify(customerReset.body));
  assert.equal((await em.get('UserAccount','c1')).firstLogin,true);
  assert.equal((await action('CUSTOMER_ADMIN_SET_BAN',{userId:'1003',bannedUntil:0,operationKey:'monitor-not-customer-staff'},monitorToken)).status,404);
  assert.equal((await action('ACCOUNT_ADMIN_RESET_PASSWORD',{accountId:'a1',newPasscodeProof:sha('forbidden'),reason:'Forbidden peer',operationKey:'admin-self-reset'},admin)).status,403);
  const drvReq=await action('PUBLIC_REGISTRATION_SUBMIT',{phone:'099990005',name:'Driver Applicant',passcodeProof:sha('123456'),requestedRole:'Driver',vehicleClass:'EV',carNo:'DRV-5',carType:'EV',township:'Yangon'},'');
  assert.equal(drvReq.status,200,JSON.stringify(drvReq.body));
  // Monitor cannot add initial wallet balance or escalate role to Admin/Monitor
  const monitorTopupBlocked=await action('REGISTRATION_REVIEW',{requestId:drvReq.body.result.requestId,decision:'approve',selectedRole:'Driver',initialWallet:5000,operationKey:'monitor-cannot-topup-driver'},monitorToken);
  assert.equal(monitorTopupBlocked.status,403,JSON.stringify(monitorTopupBlocked.body));
  assert.equal(monitorTopupBlocked.body.code,'MONITOR_TOPUP_FORBIDDEN');
  assert.equal((await action('REGISTRATION_REVIEW',{requestId:drvReq.body.result.requestId,decision:'approve',selectedRole:'Admin',operationKey:'monitor-cannot-assign-admin'},monitorToken)).status,403);
  assert.equal((await action('REGISTRATION_REVIEW',{requestId:drvReq.body.result.requestId,decision:'approve',selectedRole:'Monitor',operationKey:'monitor-cannot-assign-monitor'},monitorToken)).status,403);
  // Monitor CAN approve Driver registration with 0 initial wallet
  const drvApproved=await action('REGISTRATION_REVIEW',{requestId:drvReq.body.result.requestId,decision:'approve',selectedRole:'Driver',initialWallet:0,operationKey:'monitor-approves-driver'},monitorToken);
  assert.equal(drvApproved.status,200,JSON.stringify(drvApproved.body));
  assert.equal(drvApproved.body.result.role,'Driver');
  assert.equal(drvApproved.body.result.initialWallet,0);
  assert.equal((await em.get('UserAccount',drvApproved.body.result.accountId)).balance,0);
  // Monitor CAN decline Driver registration
  const drvDeclineReq=await action('PUBLIC_REGISTRATION_SUBMIT',{phone:'099990008',name:'Driver Decline Applicant',passcodeProof:sha('123456'),requestedRole:'Driver',vehicleClass:'FIELDER',carNo:'DRV-8',carType:'Fielder',township:'Yangon'},'');
  assert.equal(drvDeclineReq.status,200,JSON.stringify(drvDeclineReq.body));
  const drvDeclined=await action('REGISTRATION_REVIEW',{requestId:drvDeclineReq.body.result.requestId,decision:'decline',reason:'Declined by Monitor',operationKey:'monitor-declines-driver'},monitorToken);
  assert.equal(drvDeclined.status,200,JSON.stringify(drvDeclined.body));
  // Monitor CAN approve & decline Customer registrations
  const custReq=await action('PUBLIC_REGISTRATION_SUBMIT',{phone:'099990006',name:'Customer Applicant',passcodeProof:sha('123456'),requestedRole:'Customer',vehicleClass:'OTHERS'},'');
  assert.equal(custReq.status,200,JSON.stringify(custReq.body));
  const custApproved=await action('REGISTRATION_REVIEW',{requestId:custReq.body.result.requestId,decision:'approve',selectedRole:'Customer',operationKey:'monitor-approves-customer'},monitorToken);
  assert.equal(custApproved.status,200,JSON.stringify(custApproved.body));
  assert.equal(custApproved.body.result.role,'Customer');
  const custDeclineReq=await action('PUBLIC_REGISTRATION_SUBMIT',{phone:'099990007',name:'Customer Decline Applicant',passcodeProof:sha('123456'),requestedRole:'Customer',vehicleClass:'OTHERS'},'');
  assert.equal(custDeclineReq.status,200,JSON.stringify(custDeclineReq.body));
  const custDeclined=await action('REGISTRATION_REVIEW',{requestId:custDeclineReq.body.result.requestId,decision:'decline',reason:'Declined by Monitor',operationKey:'monitor-declines-customer'},monitorToken);
  assert.equal(custDeclined.status,200,JSON.stringify(custDeclined.body));
});
test('order system events derive canonical state and identity, deduplicate, and reject forgery',async()=>{
  await em.create('RideOrder','system-event-order',required('RideOrder',{status:'accepted',creatorId:'1003',createdBy:'09111003',acceptedById:'1001',acceptedBy:'09111001',
    visibleOrderId:'FIXTURE-ORDER',isManualTrip:false,iceOrder:false,cost:4321}));
  const body={orderId:'system-event-order',event:'accepted',text:'Forged text must not persist',fare:99999,operationKey:'system-accepted-fixture'};
  assert.equal((await action('ORDER_SYSTEM_EVENT',body,admin)).status,403);
  const first=await action('ORDER_SYSTEM_EVENT',body);assert.equal(first.status,200,JSON.stringify(first.body));
  const again=await action('ORDER_SYSTEM_EVENT',{...body,operationKey:'system-accepted-other-key'});assert.equal(again.status,200);assert.equal(again.body.result.duplicate,true);
  const message=await em.get('ChatMessage',first.body.result.messageId);
  assert.equal(message.senderId,'system');assert.equal(message.senderPhone,'09111001');assert.equal(message.type,'order_accepted');
  assert.ok(!message.text.includes('Forged'));assert.ok(message.text.includes('FIXTURE-ORDER'));
  assert.equal((await action('ORDER_SYSTEM_EVENT',{orderId:body.orderId,event:'completed',operationKey:'cannot-complete-event'})).status,409);
  const warning=await action('ORDER_SYSTEM_EVENT',{orderId:body.orderId,event:'contact_required',operationKey:'contact-countdown'});
  assert.equal(warning.body.result.suppressed,true);
  const contacting=await action('ORDER_SYSTEM_EVENT',{orderId:body.orderId,event:'customer_contacting',operationKey:'contacting-fixture'});assert.equal(contacting.status,200);
  await pool.query('UPDATE app."ChatMessage" SET timestamp=timestamp-16000 WHERE "$id"=$1',[first.body.result.messageId]);
  const suppressed=await action('ORDER_SYSTEM_EVENT',{orderId:body.orderId,event:'contact_required',operationKey:'contact-already-started'});
  assert.equal(suppressed.body.result.reason,'already_contacting');
  const frozen=await action('SET_ORDER_FREEZE',{orderId:body.orderId,operationKey:'fixture-freeze-server-notice'},admin);
  assert.equal(frozen.status,200,JSON.stringify(frozen.body));
  const notices=await pool.query('SELECT text FROM app."ChatMessage" WHERE "customId"=$1',[`system:freeze_notice:${body.orderId}`]);
  assert.equal(notices.rowCount,1);assert.ok(notices.rows[0].text.startsWith('FREEZE_NOTI|FIXTURE-ORDER|'));
  assert.equal((await action('SET_ORDER_FREEZE',{orderId:body.orderId,operationKey:'fixture-freeze-again'},admin)).status,200);
  assert.equal((await pool.query('SELECT 1 FROM app."ChatMessage" WHERE "customId"=$1',[`system:freeze_notice:${body.orderId}`])).rowCount,1);
  const denied=await app.inject({method:'POST',url:'/v1/databases/mingalarpartaxi/collections/ChatExpiration/documents',headers:{'x-callme-session':t1},
    payload:{documentId:'forged-expiry',data:{orderId:'system-event-order',expiryTime:1}}});assert.equal(denied.statusCode,401);
});

test('Customer tracking API uses only self-hosted routing, switches target at START, and authorizes before routing',async()=>{
  const keys=['SELF_HOSTED_GEO_ENABLED','GEO_LOCAL_TEST','GEO_UPSTREAM_BASE','GEO_BACKEND_TOKEN','FEDERATION_TENANT'];const old=Object.fromEntries(keys.map(k=>[k,process.env[k]]));const previousFetch=globalThis.fetch;let calls=[],external=0;
  try{
    Object.assign(process.env,{SELF_HOSTED_GEO_ENABLED:'true',GEO_LOCAL_TEST:'true',GEO_UPSTREAM_BASE:'http://127.0.0.1:12345',GEO_BACKEND_TOKEN:'b'.repeat(64),FEDERATION_TENANT:'mingalarpar'});
    globalThis.fetch=async(url,options)=>{
      const value=String(url);
      if(value.startsWith('http://127.0.0.1:12345/')){
        assert.equal(value,'http://127.0.0.1:12345/v1/route');const body=JSON.parse(options.body);calls.push(body);
        return new Response(JSON.stringify({features:[{geometry:{type:'LineString',coordinates:[[body.start.lng,body.start.lat],[body.end.lng,body.end.lat]]},properties:{summary:{distance:1200,duration:180}}}]}),{status:200,headers:{'content-type':'application/json'}});
      }
      if(!value.startsWith('http://mingalarpar-runtime.invalid/')){external++;throw Error('Hosted request forbidden in tracking test');}
      return previousFetch(url,options);
    };
    await em.create('UserAccount','route-customer',required('UserAccount',{phone:'09999190101',userId:'RQC01',role:'Customer',name:'Routing fixture',passcode:sha('route-fixture'),bannedUntil:0}));
    const login=await call(BO,{action:'ISSUE_SESSION',phone:'09999190101',passcodeProof:sha('route-fixture'),deviceId:'route-device'});assert.equal(login.status,200);const token=login.body.result.sessionToken;
    const allowed=(c,data)=>Object.fromEntries(Object.entries(data).filter(([key])=>em.col(c).attrs.has(key)));
    const data=required('RideOrder',allowed('RideOrder',{customId:'route-order',status:'accepted',customerPortalOrder:true,creatorId:'RQC01',createdBy:'09999190101',acceptedBy:'09999190102',acceptedById:'RQD01',pickupLat:16.8,pickupLng:96.15,dropoffMapLink:'https://maps.google.com/?q=16.81,96.16'}));
    await em.create('RideOrder','route-order',data);
    if(!em.col('RideOrder').attrs.has('pickupLat'))await em.create('CustomerOrder','route-order',required('CustomerOrder',allowed('CustomerOrder',{rideOrderId:'route-order',creatorId:'RQC01',pickupLat:16.8,pickupLng:96.15})));
    await em.create('ActiveDriverLocation','route-location',required('ActiveDriverLocation',{phone:'09999190102',lat:16.79,lng:96.14,lastUpdated:Date.now(),role:'Driver',isTracking:true}));
    const body={orderId:'route-order',includeRoute:true,includeDriverInfo:false,routeProvider:'self-hosted-only'};
    let response=await action('CUSTOMER_DRIVER_TRACKING',body,token);assert.equal(response.status,200,JSON.stringify(response.body));assert.equal(response.body.result.route.provider,'self-hosted-ors');assert.equal(response.body.result.route.target,'pickup');assert.equal(calls.length,1);
    await em.update('RideOrder','route-order',{status:'in_progress'});
    response=await action('CUSTOMER_DRIVER_TRACKING',body,token);assert.equal(response.status,200,JSON.stringify(response.body));assert.equal(response.body.result.route.target,'destination');assert.deepEqual(calls.at(-1).end,{lat:16.81,lng:96.16});assert.equal(calls.length,2);
    response=await action('CUSTOMER_DRIVER_TRACKING',{...body,includeRoute:false},token);assert.equal(response.status,200);assert.equal(response.body.result.route,null);assert.equal(calls.length,2);
    response=await action('CUSTOMER_DRIVER_TRACKING',{...body,orderId:'customer-pay'},token);assert.ok([403,404].includes(response.status));assert.equal(calls.length,2);
    process.env.SELF_HOSTED_GEO_ENABLED='false';response=await action('CUSTOMER_DRIVER_TRACKING',body,token);assert.equal(response.status,200);assert.equal(response.body.result.route.reason,'SELF_HOSTED_ONLY');assert.equal(calls.length,2);assert.equal(external,0);
  }finally{globalThis.fetch=previousFetch;for(const key of keys)if(old[key]===undefined)delete process.env[key];else process.env[key]=old[key];}
});
// MINGALARPAR_AUTO_FREEZE_SETTINGS_V1 / _SCHEDULE_V1 (prepared for Appwrite Cloud; same code via auto-freeze-patches.json)
test('Admin adjusts auto freeze; a Myanmar-time window can cancel instead of freeze',async()=>{
  const denied=await action('AUTO_FREEZE_SETTINGS_GET',{},t1);assert.equal(denied.status,403);
  const initial=await action('AUTO_FREEZE_SETTINGS_GET',{},admin);assert.equal(initial.status,200,JSON.stringify(initial.body));
  assert.equal(initial.body.result.defaultMinutes,3);assert.equal(initial.body.result.rules.length,4);
  const mmt=m=>{const d=new Date(Date.now()+390*60000+m*60000);return `${String(d.getUTCHours()).padStart(2,'0')}:${String(d.getUTCMinutes()).padStart(2,'0')}`;};
  const off={enabled:false,from:'00:00',to:'05:00',action:'FREEZE',minutes:3};
  const saved=await action('AUTO_FREEZE_SETTINGS_UPDATE',{defaultMinutes:5,rules:[{enabled:true,from:mmt(-60),to:mmt(60),action:'CANCEL',minutes:2},off,off,off]},admin);
  assert.equal(saved.status,200,JSON.stringify(saved.body));assert.equal(saved.body.result.rules[0].action,'CANCEL');
  const bad=await action('AUTO_FREEZE_SETTINGS_UPDATE',{defaultMinutes:0,rules:[]},admin);assert.equal(bad.status,400);
  const {runFunction}=await import('../src/compat/functions.js');
  try{
    await em.create('RideOrder','af-cancel',required('RideOrder',{status:'pending',isManualTrip:false,iceOrder:false}));
    await pool.query('UPDATE app."RideOrder" SET "$createdAt"=now()-interval \'150 seconds\' WHERE "$id"=$1',['af-cancel']);
    const out=await runFunction('mingalarpar-order-expiry-v2',{body:{orderId:'af-cancel'}});
    assert.equal(out.status,200,JSON.stringify(out));assert.equal(out.body.cancelled,true);
    const cancelled=await em.get('RideOrder','af-cancel');assert.equal(cancelled.status,'cancelled');assert.equal(cancelled.iceOrder,false);
    // window off: the 5-minute default applies, so a 4-minute-old order is not frozen yet (re-run at its deadline)
    await action('AUTO_FREEZE_SETTINGS_UPDATE',{defaultMinutes:5,rules:[off,off,off,off]},admin);
    await em.create('RideOrder','af-default',required('RideOrder',{status:'pending',isManualTrip:false,iceOrder:false}));
    await pool.query('UPDATE app."RideOrder" SET "$createdAt"=now()-interval \'4 minutes\' WHERE "$id"=$1',['af-default']);
    const early=await runFunction('mingalarpar-order-expiry-v2',{body:{orderId:'af-default'}});
    assert.equal(early.status,200,JSON.stringify(early));assert.notEqual(early.body.frozen,true);
    assert.equal((await em.get('RideOrder','af-default')).iceOrder,false);
    await pool.query('UPDATE app."RideOrder" SET "$createdAt"=now()-interval \'301 seconds\' WHERE "$id"=$1',['af-default']);
    const due=await runFunction('mingalarpar-order-expiry-v2',{body:{orderId:'af-default'}});
    assert.equal(due.body.frozen,true,JSON.stringify(due));assert.equal((await em.get('RideOrder','af-default')).status,'frozen');
  }finally{
    for(const id of ['mp-auto-freeze-default-v1',...[1,2,3,4].map(i=>`mp-auto-freeze-rule-${i}-v1`)])await em.delete('SystemCounters',id).catch(()=>{});
  }
});
