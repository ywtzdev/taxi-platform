import test from 'node:test';import assert from 'node:assert/strict';
import {fixedCustomerFare} from '../src/geo/fixed-fare.js';
test('actual route distance is priced without the former 0.5km/1km additions',()=>{
 for(const [meters,expected] of [[1000,1000],[4500,4500],[4999,5000],[5000,5000],[6000,6000]]){
  const fare=fixedCustomerFare({distanceMeters:meters,startFare:0,ratePerKm:1000,adminCommission:300});assert.equal(fare.baseFareKs,expected);assert.equal(fare.totalFareKs,expected+300);assert.equal(fare.distanceMeters,meters);
 }
});
test('currency rounding and invalid tariff/distance boundaries remain guarded',()=>{
 assert.equal(fixedCustomerFare({distanceMeters:1050,startFare:0,ratePerKm:1000,adminCommission:0}).baseFareKs,1000);
 for(const distanceMeters of [0,-1,NaN,Infinity])assert.throws(()=>fixedCustomerFare({distanceMeters,startFare:0,ratePerKm:1000,adminCommission:0}));
});

import {fetchCustomerRoadRoute} from '../src/geo/quote.js';
test('disabled self-hosted routing fails closed without contacting a hosted quota service',async()=>{
 const old=process.env.SELF_HOSTED_GEO_ENABLED,savedFetch=globalThis.fetch;let calls=0;
 try{process.env.SELF_HOSTED_GEO_ENABLED='false';globalThis.fetch=async()=>{calls++;throw Error('Hosted fallback forbidden')};await assert.rejects(()=>fetchCustomerRoadRoute(null,'customer','order',{lat:16.8,lng:96.1},{lat:16.81,lng:96.11},()=>''));assert.equal(calls,0);}
 finally{globalThis.fetch=savedFetch;if(old===undefined)delete process.env.SELF_HOSTED_GEO_ENABLED;else process.env.SELF_HOSTED_GEO_ENABLED=old;}
});
test('outside coverage routing returns 422 CUSTOMER_ROUTE_OUTSIDE_COVERAGE instead of 503 unavailable',async()=>{
 const saved={SELF_HOSTED_GEO_ENABLED:process.env.SELF_HOSTED_GEO_ENABLED,GEO_LOCAL_TEST:process.env.GEO_LOCAL_TEST,
  DATABASE_URL:process.env.DATABASE_URL,FEDERATION_TENANT:process.env.FEDERATION_TENANT,
  GEO_UPSTREAM_BASE:process.env.GEO_UPSTREAM_BASE,GEO_BACKEND_TOKEN:process.env.GEO_BACKEND_TOKEN};
 const savedFetch=globalThis.fetch;
 try{
  process.env.SELF_HOSTED_GEO_ENABLED='true';process.env.GEO_LOCAL_TEST='true';
  process.env.DATABASE_URL='postgres://u:p@127.0.0.1:5432/mingalarpar_test';process.env.FEDERATION_TENANT='mingalarpar';
  process.env.GEO_UPSTREAM_BASE='http://127.0.0.1:8093';process.env.GEO_BACKEND_TOKEN='a'.repeat(64);
  globalThis.fetch=async()=>new Response(JSON.stringify({ok:false,code:'OUTSIDE_COVERAGE'}),{status:422,headers:{'Content-Type':'application/json'}});
  await assert.rejects(()=>fetchCustomerRoadRoute(null,'customer','order',{lat:13.75,lng:100.5},{lat:16.81,lng:96.11},()=>''),
   err=>err.publicCode==='CUSTOMER_ROUTE_OUTSIDE_COVERAGE'&&err.status===422);
 }finally{
  globalThis.fetch=savedFetch;
  for(const [k,v] of Object.entries(saved)){if(v===undefined)delete process.env[k];else process.env[k]=v;}
 }
});
