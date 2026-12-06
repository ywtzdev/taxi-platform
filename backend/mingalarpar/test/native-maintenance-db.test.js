// Runs the hourly retention against a real PostgreSQL (scratch *_test database only).
import test,{before,after} from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {pool} from '../src/db.js';
import {bootstrap} from '../scripts/bootstrap.js';
import {migrate} from '../scripts/migrate.js';
import {scheduledMaintenance,RETENTION} from '../src/native/maintenance.js';

const DAY=86_400_000;
let app,runNative,now;
function required(c,overrides={}){
  const schema=JSON.parse(fs.readFileSync(new URL(`../schema/${c}.json`,import.meta.url)));
  return Object.assign(Object.fromEntries(schema.attributes.filter(a=>a.required).map(a=>[a.key,
    a.array?[]:a.type==='boolean'?false:['integer','bigint','float','double'].includes(a.type)?Math.max(0,a.min||0):''])),overrides);
}
const ids=async c=>(await pool.query(`SELECT "$id" FROM app."${c}" ORDER BY 1`)).rows.map(r=>r.$id);

before(async()=>{
  assert.match(new URL(process.env.DATABASE_URL).pathname,/_test$/,'Refuse to reset a non-test database');
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public');
  await bootstrap(); await migrate();
  process.env.PUBLIC_API_ENABLED='true'; process.env.PUSH_DELIVERY_ENABLED='false';
  process.env.STORAGE_DIR='/tmp/mingalar-test-storage';
  // Same start/stop as the API so realtime listeners are closed and the test process can exit.
  app=await (await import('../src/app.js')).buildApp({logger:false});
  ({runNative}=await import('../src/compat/functions.js'));
  now=Date.now();
  const session=(id,data)=>runNative(ctx=>ctx.em.create('LegacySessionV2',id,required('LegacySessionV2',
    {tokenHash:id,accountDocumentId:'a1',userId:'1001',phone:'0990000001',role:'Driver',issuedAt:now-8*DAY,revoked:false,...data})));
  await session('s-expired',{expiresAt:now-1000});
  await session('s-live',{expiresAt:now+DAY});
  await session('s-revoked-old',{expiresAt:now+DAY,revoked:true});
  await session('s-revoked-new',{expiresAt:now+DAY,revoked:true});
  await pool.query(`UPDATE app."LegacySessionV2" SET "$updatedAt"=now()-interval '2 days' WHERE "$id"='s-revoked-old'`);
  const reservation=(id,data)=>runNative(ctx=>ctx.em.create('OrderIdV2Reservation',id,required('OrderIdV2Reservation',
    {operationKeyHash:id,displayId:id,prefix:'App',dayKey:'20260101',number:1,...data})));
  await reservation('r-old-bound',{createdAt:now-31*DAY,orderDocumentId:'order-1'});
  await reservation('r-old-unbound',{createdAt:now-31*DAY});
  await reservation('r-new-bound',{createdAt:now-DAY,tripDocumentId:'trip-1'});
  const push=(id,updatedAt)=>runNative(ctx=>ctx.em.create('PushDeliveryState',id,required('PushDeliveryState',
    {fingerprint:id,resourceType:'RideOrder',resourceId:id,updatedAt})));
  await push('p-old',now-15*DAY); await push('p-new',now-DAY);
  const order=(id,status,ice,minutesAgo)=>pool.query(`INSERT INTO app."RideOrder" ("$id","$createdAt","$updatedAt",status,"iceOrder")
    VALUES ($1,now(),now()-make_interval(mins=>$4),$2,$3)`,[id,status,ice,minutesAgo]);
  await order('o-open','pending',false,60); await order('o-done','accepted',false,60); await order('o-recent','cancelled',false,2);
  const offer=(id,orderId)=>pool.query(`INSERT INTO app."DispatchOffer" ("$id","$createdAt","$updatedAt","orderId","userId",status)
    VALUES ($1,now(),now(),$2,'u-'||$1,'OFFERED')`,[id,orderId]);
  for(const [id,o] of [['f-open','o-open'],['f-done-1','o-done'],['f-done-2','o-done'],['f-recent','o-recent']])await offer(id,o);
});
after(async()=>{await app?.close();await pool.end();});

test('retention deletes exactly the stale rows on real PostgreSQL and is idempotent',async()=>{
  const first=await scheduledMaintenance(runNative,{now});
  assert.deepEqual(first,{ok:true,service:'mingalarpar-native-maintenance-v1',failed:[],
    expiredSessionsDeleted:1,revokedSessionsDeleted:1,oldReservationsDeleted:1,oldPushStatesDeleted:1,resolvedOffersDeleted:2});
  assert.deepEqual(await ids('DispatchOffer'),['f-open','f-recent']);
  assert.equal((await ids('RideOrder')).length,3,'orders are never deleted');
  assert.deepEqual(await ids('LegacySessionV2'),['s-live','s-revoked-new']);
  assert.deepEqual(await ids('OrderIdV2Reservation'),['r-new-bound','r-old-unbound']);
  assert.deepEqual(await ids('PushDeliveryState'),['p-new']);
  const second=await scheduledMaintenance(runNative,{now});
  assert.equal(second.ok,true);
  for(const k of ['expiredSessionsDeleted','revokedSessionsDeleted','oldReservationsDeleted','oldPushStatesDeleted','resolvedOffersDeleted'])assert.equal(second[k],0);
});

test('each run is bounded by the batch size',async()=>{
  const many=RETENTION.batch+7;
  await pool.query(`INSERT INTO app."PushDeliveryState"("$id","$createdAt","$updatedAt",fingerprint,"resourceType","resourceId","updatedAt")
    SELECT 'bulk-'||g, now(), now(), 'bulk-'||g, 'RideOrder', 'bulk-'||g, $1 FROM generate_series(1,$2) g`,[now-20*DAY,many]);
  assert.equal((await scheduledMaintenance(runNative,{now})).oldPushStatesDeleted,RETENTION.batch);
  assert.equal((await scheduledMaintenance(runNative,{now})).oldPushStatesDeleted,7);
  assert.deepEqual(await ids('PushDeliveryState'),['p-new']);
});
