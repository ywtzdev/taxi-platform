import test,{before,after} from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {pool} from '../src/db.js';
import fs from 'node:fs';import os from 'node:os';import path from 'node:path';
import {migrate} from '../scripts/migrate.js';import {importExport} from '../scripts/import-appwrite.js';
let app,em,customer,admin,driver;const sha=s=>crypto.createHash('sha256').update(s).digest('hex');
const action=async(action,data={},token=customer)=>{const r=await app.inject({method:'POST',url:'/v1/fn/callmetaxi-v39-business-ops-v1',payload:{action,...data,sessionToken:token}});return {status:r.statusCode,body:r.json()};};
const required=(c,data)=>Object.assign(Object.fromEntries([...em.col(c).attrs].filter(([,a])=>a.required).map(([k,a])=>[k,a.array?[]:a.type==='boolean'?false:['integer','double'].includes(a.type)?Math.max(0,a.min||0):''])),Object.fromEntries(Object.entries(data).filter(([k])=>em.col(c).attrs.has(k))));
before(async()=>{
 assert.match(new URL(process.env.DATABASE_URL).pathname,/_test$/);
 await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
 await migrate();
 const exp=fs.mkdtempSync(path.join(os.tmpdir(),'cm-exp-'));
 fs.cpSync(new URL('./fixtures/appwrite-schema',import.meta.url).pathname,path.join(exp,'schema'),{recursive:true});
 fs.mkdirSync(path.join(exp,'data'));await importExport(exp,{log:()=>{}});
 await migrate();
 process.env.PUBLIC_API_ENABLED='true';process.env.PUSH_DELIVERY_ENABLED='false';process.env.STORAGE_DIR='/tmp/customer-booking-test';
 app=await(await import('../src/app.js')).buildApp({logger:false});em=(await import('../src/compat/registry.js')).getEmulator();
 await em.create('AppSettings','settings',required('AppSettings',{appCommission:300,adminOrderFee:300,orderIdV2Enabled:true,financeV2Enabled:true,adminCommissionEnabled:true,perKmRate:1000,waitingRatePerMin:150,extraChargeStart:7000,customExtraCharges:'[]',customHoursPricing:'[]'}));
 await em.create('AdminCommissionAccountV2','global',required('AdminCommissionAccountV2',{balance:0,lifetimeEarned:0,lifetimeCleared:0,updatedAt:0,lastLedgerAt:0}));
 for(const [col,id,phone,role,userId] of [['UserAccount','a1','09911001','SuperAdmin','0000'],['UserAccount','d1','09911002','Driver','0002'],['Customer','c1','09911004','Customer','CID-001']])await em.create(col,id,required(col,{phone,role,userId,name:id,passcode:sha('fixture'),balance:50000,walletBalance:50000,coinBalance:2000,bannedUntil:0,firstLogin:false,fcmToken:'synthetic-'+id}));
 const login=async phone=>{const r=await action('ISSUE_SESSION',{phone,passcodeProof:sha('fixture'),deviceId:'test-device'},'');assert.equal(r.status,200,JSON.stringify(r.body));return r.body.result.sessionToken;};customer=await login('09911004');admin=await login('09911001');driver=await login('09911002');
});
after(async()=>{await app?.close();await pool.end();});
test('destination quote passes the same actual-distance verifier at CREATE_ORDER; replay does not duplicate',async()=>{
 const keys=['SELF_HOSTED_GEO_ENABLED','GEO_LOCAL_TEST','GEO_UPSTREAM_BASE','GEO_BACKEND_TOKEN','FEDERATION_TENANT','CALLMETAXI_CUSTOMER_QUOTE_SECRET'];const old=Object.fromEntries(keys.map(k=>[k,process.env[k]]));const savedFetch=globalThis.fetch;let routes=0;
 try{
  Object.assign(process.env,{SELF_HOSTED_GEO_ENABLED:'true',GEO_LOCAL_TEST:'true',GEO_UPSTREAM_BASE:'http://127.0.0.1:12345',GEO_BACKEND_TOKEN:'b'.repeat(64),FEDERATION_TENANT:'callme',CALLMETAXI_CUSTOMER_QUOTE_SECRET:'c'.repeat(64)});
  globalThis.fetch=async(url,options)=>{
   if(String(url).startsWith('http://127.0.0.1:12345/')){assert.equal(JSON.parse(options.body).preference,'fastest');routes++;return new Response(JSON.stringify({features:[{geometry:{type:'LineString',coordinates:[[96.2,16.5],[96.21,16.51]]},properties:{summary:{distance:4500,duration:800}}}]}),{status:200,headers:{'content-type':'application/json'}});}
   return savedFetch(url,options);
  };
  const id=crypto.randomUUID(),points={orderDocumentId:id,dispatchType:'DISTANCE',pickupLat:16.5,pickupLng:96.2,dropoffLat:16.51,dropoffLng:96.21};
  const q=await action('CUSTOMER_FARE_QUOTE',points);assert.equal(q.status,200,JSON.stringify(q.body));assert.equal(q.body.result.baseFareKs,11500);assert.equal(q.body.result.totalFareKs,11800);assert.equal(routes,1);
  const body={orderDocumentId:id,quoteToken:q.body.result.quoteToken,operationKey:'fixed-booking',orderData:{...points,pickupAddress:'Gate',dropoffAddress:'Destination'}};
  const forged=await action('CREATE_ORDER',{...body,quoteToken:q.body.result.quoteToken+'x',operationKey:'forged-quote'});assert.equal(forged.status,409);
  const created=await action('CREATE_ORDER',body);assert.equal(created.status,200,JSON.stringify(created.body));assert.equal(created.body.result.orderId,id);
  const again=await action('CREATE_ORDER',body);assert.equal(again.status,200,JSON.stringify(again.body));assert.equal(again.body.result.orderId,id);
  const order=await em.get('RideOrder',id);assert.equal(order.dongPrice,11500);assert.equal(order.adminOrderCommission,300);assert.equal(order.isDongOrder,true);
  assert.equal((await pool.query('SELECT count(*)::int n FROM app."RideOrder" WHERE "$id"=$1',[id])).rows[0].n,1);
  await em.update('RideOrder',id,{status:'cancelled'});
  const start=crypto.randomUUID();const only=await action('CREATE_ORDER',{orderDocumentId:start,operationKey:'start-only',orderData:{pickupLat:16.5,pickupLng:96.2,pickupAddress:'Gate',customerNote:'Main entrance',dispatchType:'DISTANCE'}});assert.equal(only.status,200,JSON.stringify(only.body));assert.equal((await em.get('RideOrder',start)).isDongOrder,false);
 }finally{globalThis.fetch=savedFetch;for(const key of keys)if(old[key]===undefined)delete process.env[key];else process.env[key]=old[key];}
});
test('App Order relay authorizes creator, persists async acceptance, keeps public event function closed',async()=>{
 const payload={testDisclosure:'TEST',orderSuffix:'123',acceptedUserId:'0989',locationLink:'https://www.google.com/maps/search/?api=1&query=16.88%2C96.13',audioBase64:Buffer.concat([Buffer.from([0,0,0,24]),Buffer.from('ftypM4A '),Buffer.alloc(40)]).toString('base64'),recordedAudioDurationMs:1000,introAudioDurationMs:0,operationKey:'presentation-one'};
 const denied=await action('CREATE_TEST_ORDER_V1',payload,driver);assert.equal(denied.status,403,JSON.stringify(denied.body));
 const publicCall=await app.inject({method:'POST',url:'/v1/functions/callmetaxi-push-events-v2/executions',payload:{body:JSON.stringify({...payload,action:'CREATE_TEST_ORDER_V1',sessionToken:admin})}});assert.equal(publicCall.statusCode,404);
 const before=(await pool.query('SELECT count(*)::int n FROM app."RideOrder"')).rows[0].n;
 const first=await action('CREATE_TEST_ORDER_V1',payload,admin);assert.equal(first.status,200,JSON.stringify(first.body));assert.equal(first.body.result.displayId,'App-M123');
 const again=await action('CREATE_TEST_ORDER_V1',payload,admin);assert.equal(again.status,200);assert.equal(first.body.result.eventId,again.body.result.eventId);
 const jobs=(await pool.query("SELECT * FROM jobs WHERE payload->>'event'='internal.presentation.accept'")).rows;assert.equal(jobs.length,1);
 assert.equal((await pool.query('SELECT count(*)::int n FROM app."RideOrder"')).rows[0].n,before);
 const {runEventJob}=await import('../src/compat/functions.js');const result=await runEventJob(jobs[0].payload,()=>{});assert.equal(result.status,200,JSON.stringify(result.body));assert.equal(result.body.result.status,'ACCEPTED');
 const rejected=await em.internalExecution('callmetaxi-push-events-v2',{body:JSON.stringify({action:'AUTO_ACCEPT_TEST_ORDER_V1',testDisclosure:'TEST'}),async:false});assert.equal(rejected.status,403);
});
