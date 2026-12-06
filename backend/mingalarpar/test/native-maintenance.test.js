import test from 'node:test';import assert from 'node:assert/strict';
import fs from 'node:fs';
import {RETENTION,STEPS,runStep,scheduledMaintenance} from '../src/native/maintenance.js';

const NOW=1_800_000_000_000;
// Fake transaction context: records every SQL + delete, returns the rows a step asks for.
function fakeCtx(rowsBySql=()=>[]){
 const calls={queries:[],deletes:[]};
 return {calls,client:{query:async(sql,params)=>{calls.queries.push({sql,params});return {rows:rowsBySql(sql)};}},
  em:{delete:async(c,id)=>{calls.deletes.push([c,id]);}}};
}
const step=key=>STEPS.find(s=>s.key===key);

test('retention windows and batch match Call Me final-freeze maintenance',()=>{
 assert.deepEqual({...RETENTION},{batch:50,revokedGraceMs:86_400_000,reservationMs:2_592_000_000,pushStateMs:1_209_600_000,offerBatch:500,offerMinAgeMs:600_000});
 assert.deepEqual(STEPS.map(s=>s.key),['expiredSessionsDeleted','revokedSessionsDeleted','oldReservationsDeleted','oldPushStatesDeleted','resolvedOffersDeleted']);
});

test('only retention collections are deleted from; no money, order, trip, account or claim table',()=>{
 const allowed=new Set(['LegacySessionV2','OrderIdV2Reservation','PushDeliveryState','DispatchOffer']);
 for(const s of STEPS){
  assert.ok(allowed.has(s.collection));
  assert.match(s.sql,new RegExp(`FROM app\\."${s.collection}"`));
  assert.match(s.sql,/^SELECT (o\.)?"\$id" FROM/);assert.match(s.sql,/LIMIT \$2 FOR UPDATE (OF o )?SKIP LOCKED$/);
  // DispatchOffer reads RideOrder (join) to decide; it never selects order rows for deletion.
  const sql=s.collection==='DispatchOffer'?s.sql.replace('JOIN app."RideOrder" r','').replace(/r\."[^"]+"/g,''):s.sql;
  assert.doesNotMatch(sql,/DELETE|INSERT|UPDATE\s+(app|"|[a-z_]+\s+SET)|UserAccount|RideOrder|TripRecord|Wallet|DispatchClaim|CustomerSession/i);
 }
});

test('each step uses its own cutoff and the bounded batch',async()=>{
 const expected={expiredSessionsDeleted:NOW,revokedSessionsDeleted:NOW-RETENTION.revokedGraceMs,
  oldReservationsDeleted:NOW-RETENTION.reservationMs,oldPushStatesDeleted:NOW-RETENTION.pushStateMs,resolvedOffersDeleted:NOW-RETENTION.offerMinAgeMs};
 for(const s of STEPS){const ctx=fakeCtx();assert.equal(await runStep(ctx,s,NOW),0);
  assert.deepEqual(ctx.calls.queries[0].params,[expected[s.key],s.batch??50]);assert.equal(ctx.calls.deletes.length,0);}
});

test('expired sessions: never-expiring (0) rows are excluded and selected rows are deleted through the emulator',async()=>{
 const s=step('expiredSessionsDeleted');assert.match(s.sql,/"expiresAt" > 0 AND "expiresAt" < \$1/);
 const ctx=fakeCtx(()=>[{$id:'a'},{$id:'b'}]);
 assert.equal(await runStep(ctx,s,NOW),2);
 assert.deepEqual(ctx.calls.deletes,[['LegacySessionV2','a'],['LegacySessionV2','b']]);
});

test('revoked sessions keep the 24 h grace; reservations must be bound to an order or trip',()=>{
 assert.match(step('revokedSessionsDeleted').sql,/revoked IS TRUE AND "\$updatedAt" < to_timestamp\(\$1::double precision \/ 1000\)/);
 const r=step('oldReservationsDeleted').sql;
 assert.match(r,/"createdAt" < \$1/);assert.match(r,/"orderDocumentId"/);assert.match(r,/"tripDocumentId"/);assert.match(r,/ OR /);
});

test('an invalid clock deletes nothing',async()=>{
 const ctx=fakeCtx(()=>[{$id:'a'}]);
 for(const bad of [0,-1,NaN,1.5])await assert.rejects(()=>runStep(ctx,STEPS[0],bad),/clock/);
 assert.equal(ctx.calls.queries.length,0);assert.equal(ctx.calls.deletes.length,0);
});

test('every step runs in its own READ COMMITTED transaction; one failure does not stop the rest',async()=>{
 const seen=[],logs=[];
 const runNative=async(fn,opts)=>{seen.push(opts.isolation);
  if(seen.length===2)throw new Error('deadlock detected');
  return fn(fakeCtx(()=>[{$id:'x'}]));};
 const r=await scheduledMaintenance(runNative,{now:NOW,log:m=>logs.push(m)});
 assert.deepEqual(seen,Array(5).fill('READ COMMITTED'));
 assert.deepEqual(r,{ok:false,service:'mingalarpar-native-maintenance-v1',failed:['revokedSessionsDeleted'],
  expiredSessionsDeleted:1,revokedSessionsDeleted:0,oldReservationsDeleted:1,oldPushStatesDeleted:1,resolvedOffersDeleted:1});
 assert.equal(logs.length,1);assert.match(logs[0],/revokedSessionsDeleted skipped: deadlock detected/);
});

test('clean run reports ok with zero counts',async()=>{
 const r=await scheduledMaintenance(async fn=>fn(fakeCtx()),{now:NOW});
 assert.equal(r.ok,true);assert.deepEqual(r.failed,[]);
 for(const s of STEPS)assert.equal(r[s.key],0);
});

test('worker uses the native maintenance and no longer sends an Appwrite schedule trigger to business-ops',()=>{
 const worker=fs.readFileSync(new URL('../src/worker.js',import.meta.url),'utf8');
 const profile=fs.readFileSync(new URL('../src/job-handlers.js',import.meta.url),'utf8');
 assert.match(profile,/const \{scheduledMaintenance\} = await import\('\.\/native\/maintenance\.js'\);/);
 assert.match(profile,/await scheduledMaintenance\(runNative,/);
 assert.doesNotMatch(profile+worker,/'x-appwrite-trigger'/);
 assert.match(worker,/await WORKER_PROFILE\.hourly\(/);
 assert.match(worker,/3600_000 - \(Date\.now\(\) % 3600_000\)/); // still aligned to the hour
});

test('captured legacy functions are not edited by this fix',()=>{
 const legacy=fs.readFileSync(new URL('../legacy/business-ops/main.js',import.meta.url),'utf8');
 assert.doesNotMatch(legacy,/MINGALARPAR_NATIVE_HOURLY_RETENTION_V1|x-appwrite-trigger/);
});
