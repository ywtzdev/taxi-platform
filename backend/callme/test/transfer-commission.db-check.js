// Real Postgres check of TRANSFER_COMMISSION_V1 with BOTH companies (two throwaway databases).
//   CHECK_DB_CALLME=postgres://.../x_callme CHECK_DB_MINGALARPAR=postgres://.../x_ming \
//   CHECK_MIGRATIONS_CALLME=/path/015,/path/020 CHECK_MIGRATIONS_MINGALARPAR=... node test/transfer-commission.db-check.js
// Never point it at a company database: it creates and fills tables.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import pg from 'pg';
import {completedDestination,completedOrigin,settlementHandlers,receiveSettlement,pumpSettlement} from '../src/federation/commission.js';

const urls={callme:process.env.CHECK_DB_CALLME,mingalarpar:process.env.CHECK_DB_MINGALARPAR};
for(const u of Object.values(urls))if(!/_ctest$/.test(new URL(u).pathname))throw Error('Refusing: database name must end with _ctest');
const pools={callme:new pg.Pool({connectionString:urls.callme}),mingalarpar:new pg.Pool({connectionString:urls.mingalarpar})};
const tx=async(pool,fn)=>{const client=await pool.connect();try{await client.query('BEGIN');const r=await fn({client});await client.query('COMMIT');return r;}
 catch(e){await client.query('ROLLBACK');throw e;}finally{client.release();}};
const emFor=client=>({
 get:async(c,id)=>{const r=await client.query(`SELECT * FROM app."${c}" WHERE "$id"=$1`,[id]);if(!r.rowCount)throw Object.assign(Error('nf'),{status:404});return r.rows[0];},
 increment:async(c,id,attr,delta)=>client.query(`UPDATE app."${c}" SET "${attr}"="${attr}"+$2 WHERE "$id"=$1`,[id,delta]),
 create:async(c,_id,d)=>client.query(`INSERT INTO app."${c}"("$id","userId",amount,type,description) VALUES(md5(random()::text),$1,$2,$3,$4)`,[d.userId,d.amount,d.type,d.description])
});
let peerDown=false;
const rt={};
for(const [tenant,peer] of [['callme','mingalarpar'],['mingalarpar','callme']])rt[tenant]={tenant,peer,pool:pools[tenant],transaction:fn=>tx(pools[tenant],fn),
 network:{send:async m=>{if(peerDown)throw Object.assign(Error('down'),{publicCode:'TRANSFER_PEER_UNAVAILABLE'});
  return receiveSettlement(rt[peer],{...m,sender:tenant,recipient:peer});}}};
const H={callme:settlementHandlers(()=>rt.callme),mingalarpar:settlementHandlers(()=>rt.mingalarpar)};
const call=(t,action,actor,body={})=>tx(pools[t],ctx=>H[t][action](ctx,actor,body));
const code=async(p,c)=>assert.rejects(p,e=>{assert.equal(e.publicCode,c);return true;});
const pumpAll=async()=>{for(const t of ['callme','mingalarpar'])while(await pumpSettlement(rt[t]));};
const one=async(t,sql,args=[])=>(await pools[t].query(sql,args)).rows[0];

async function setup(t){
 const c=pools[t];
 await c.query('DROP SCHEMA IF EXISTS app CASCADE;DROP TABLE IF EXISTS transfer_settlement_outbox,transfer_commission,transfer_settlement,federation_chat,federation_media_acl,federation_operation,federation_accept_intent,federation_nonce,federation_inbox,federation_outbox,federation_transfer CASCADE');
 await c.query(`CREATE SCHEMA app;CREATE TABLE app."UserAccount"("$id" text PRIMARY KEY,"userId" text,balance bigint DEFAULT 0,"cashWallet" bigint DEFAULT 0);
  CREATE TABLE app."WalletHistory"("$id" text PRIMARY KEY,"userId" text,amount bigint,type text,description text);
  CREATE TABLE app."RideOrder"("$id" text PRIMARY KEY,"visibleOrderId" text,"orderDisplayIdV2" text);
  CREATE TABLE app._schema(collection text PRIMARY KEY,schema jsonb)`);
 for(const f of String(process.env['CHECK_MIGRATIONS_'+t.toUpperCase()]).split(','))await c.query(fs.readFileSync(f,'utf8'));
}
const company={callme:{c1:'Call Me creator',k1:'Call Me driver'},mingalarpar:{m1:'Ming creator',d1:'Ming driver'}};
async function transfer(id,origin,destination,terms,creator,driver){
 const t=terms;
 const base={creator:{id:creator,phone:'09'+creator,name:creator,role:t.kind==='ADMIN'?'Admin':'Driver'},driver:{id:driver,phone:'09'+driver,name:driver},
  order_data:{_commission:{v:1,...t,originDisplay:'App-O'+id.slice(-3)},_acceptIntent:'i'},expires_at:new Date(Date.now()+60000)};
 await pools[origin].query(`INSERT INTO federation_transfer(id,local_role,origin,destination,local_order_id,remote_order_id,state,creator,driver,order_data,expires_at)
  VALUES($1,'origin',$2,$3,$4,$5,'completed',$6,$7,$8,$9)`,[id,origin,destination,'o'+id,'x'+id,base.creator,base.driver,{...base.order_data,_completion:{cost:9000,receipt:{visibleOrderId:'App-D'+id.slice(-3)}}},base.expires_at]);
 await pools[destination].query(`INSERT INTO federation_transfer(id,local_role,origin,destination,local_order_id,remote_order_id,state,creator,driver,order_data,expires_at)
  VALUES($1,'destination',$2,$3,$4,$5,'completed',$6,$7,$8,$9)`,[id,origin,destination,'x'+id,'o'+id,base.creator,base.driver,base.order_data,base.expires_at]);
 await pools[destination].query(`INSERT INTO app."RideOrder" VALUES($1,$2,$2)`,['x'+id,'App-D'+id.slice(-3)]);
 return {
  dest:()=>tx(pools[destination],async ctx=>completedDestination(ctx,emFor(ctx.client),(await ctx.client.query('SELECT * FROM federation_transfer WHERE id=$1',[id])).rows[0])),
  origin:()=>tx(pools[origin],async ctx=>completedOrigin(ctx,emFor(ctx.client),(await ctx.client.query('SELECT * FROM federation_transfer WHERE id=$1',[id])).rows[0],origin))};
}
const bal=(t,id,attr='balance')=>one(t,`SELECT "${attr}"::int v FROM app."UserAccount" WHERE "$id"=$1`,[id]).then(r=>r.v);

await setup('callme');await setup('mingalarpar');
for(const t of Object.keys(company))for(const id of Object.keys(company[t]))await pools[t].query(`INSERT INTO app."UserAccount" VALUES($1,$1,50000,0)`,[id]);
const A={callme:{userId:'ca',name:'CM Admin',role:'Admin'},mingalarpar:{userId:'ma',name:'MP Admin',role:'Admin'}};
const SA={callme:{userId:'cs',name:'CM Super',role:'SuperAdmin'},mingalarpar:{userId:'ms',name:'MP Super',role:'SuperAdmin'}};
const MON={userId:'mon',role:'Monitor'};

// 1. Commission booked once on each side; wallets as inside one company.
const t1=await transfer('t001','callme','mingalarpar',{kind:'DRIVER',amountKs:1000,fareKs:500,creatorCreditKs:1000},'c1','d1');
const t2=await transfer('t002','callme','mingalarpar',{kind:'ADMIN',amountKs:2000,fareKs:2000,creatorCreditKs:0},'c1','d1');
const t3=await transfer('t003','mingalarpar','callme',{kind:'DRIVER',amountKs:2000,fareKs:2000,creatorCreditKs:2000},'m1','k1');
for(const t of [t1,t2,t3]){await t.dest();await t.dest();await t.origin();await t.origin();}
assert.equal(await bal('mingalarpar','d1'),47000,'Ming driver pays 1000+2000 once');
assert.equal(await bal('callme','c1','cashWallet'),1000,'Call Me creator Cash Wallet +1000 once');
assert.equal(await bal('callme','c1'),50000,'staff order: no wallet credit');
assert.equal(await bal('callme','k1'),48000,'Call Me driver pays 2000');
assert.equal(await bal('mingalarpar','m1'),52000,'Ming creator Balance +2000');
assert.equal((await one('callme','SELECT count(*)::int n FROM transfer_commission')).n,3);
assert.equal((await one('mingalarpar','SELECT count(*)::int n FROM transfer_commission')).n,3);
assert.equal((await one('mingalarpar',"SELECT count(*)::int n FROM app.\"WalletHistory\" WHERE \"userId\"='d1'")).n,2);

// 2. Lists and roles
const list=await call('callme','TRANSFER_COMMISSION_LIST',SA.callme,{kind:'ADMIN'});
assert.equal(list.items.length,1);assert.equal(list.items[0].direction,'RECEIVE');assert.equal(list.summary.receiveOpen,2000);
const dl=await call('mingalarpar','TRANSFER_COMMISSION_LIST',A.mingalarpar,{kind:'DRIVER',month:new Date().toISOString().slice(0,7)});
assert.deepEqual([dl.summary.receiveTotal,dl.summary.payTotal],[2000,1000]);
await code(call('callme','TRANSFER_COMMISSION_LIST',MON,{kind:'ADMIN'}),'TRANSFER_RECORDS_DENIED');
const pv=await call('callme','TRANSFER_SETTLEMENT_PREVIEW',A.callme);
assert.deepEqual([pv.callmeOwes,pv.mingalarparOwes,pv.netPayer,pv.netAmount],[2000,3000,'mingalarpar',1000]);

// 3. Settlement: originals + net, SuperAdmin view only, creator side first, peer approves.
await code(call('mingalarpar','TRANSFER_SETTLEMENT_CREATE',SA.mingalarpar,{operationKey:'k1'}),'TRANSFER_SETTLEMENT_ADMIN_ONLY');
const created=await call('mingalarpar','TRANSFER_SETTLEMENT_CREATE',A.mingalarpar,{operationKey:'k1',note:'KPay 123'});
const sid=created.settlement.settlementId;
assert.equal((await call('mingalarpar','TRANSFER_SETTLEMENT_CREATE',A.mingalarpar,{operationKey:'k1'})).duplicate,true);
await code(call('mingalarpar','TRANSFER_SETTLEMENT_CREATE',A.mingalarpar,{operationKey:'k2'}),'TRANSFER_SETTLEMENT_PENDING');
assert.equal(await one('callme','SELECT id FROM transfer_settlement'),undefined,'not delivered yet');
await pumpAll();
const cmDetail=await call('callme','TRANSFER_SETTLEMENT_DETAIL',SA.callme,{settlementId:sid});
assert.deepEqual([cmDetail.settlement.callmeOwes,cmDetail.settlement.mingalarparOwes,cmDetail.settlement.netAmount,cmDetail.items.length,cmDetail.canApprove],[2000,3000,1000,3,false]);
assert.equal((await call('callme','TRANSFER_SETTLEMENT_DETAIL',A.callme,{settlementId:sid})).canApprove,true);
await code(call('mingalarpar','TRANSFER_SETTLEMENT_APPROVE',{...A.mingalarpar,userId:'ma2'},{settlementId:sid}),'TRANSFER_SETTLEMENT_WAITING_PEER');
await code(call('mingalarpar','TRANSFER_SETTLEMENT_REJECT',A.mingalarpar,{settlementId:sid}),'TRANSFER_SETTLEMENT_REJECT_PEER_ONLY');
await code(call('callme','TRANSFER_SETTLEMENT_APPROVE',SA.callme,{settlementId:sid}),'TRANSFER_SETTLEMENT_ADMIN_ONLY');
assert.equal((await call('callme','TRANSFER_SETTLEMENT_APPROVE',A.callme,{settlementId:sid})).settlement.status,'completed');
await pumpAll();
for(const t of ['callme','mingalarpar']){
 const s=await one(t,'SELECT * FROM transfer_settlement WHERE id=$1',[sid]);
 assert.equal(s.status,'completed',t);assert.equal(s.approvals.length,2);
 assert.equal((await one(t,'SELECT count(*)::int n FROM transfer_commission WHERE settlement_id=$1',[sid])).n,3);
 assert.equal((await call(t,'TRANSFER_COMMISSION_LIST',A[t],{kind:'DRIVER'})).items.every(i=>i.settled),true);
}
assert.equal((await call('callme','TRANSFER_SETTLEMENT_PREVIEW',A.callme)).itemCount,0);

// 4. Out of sync: the other side has not booked it yet -> refused, records released, nothing lost.
const t4=await transfer('t004','callme','mingalarpar',{kind:'DRIVER',amountKs:1500,fareKs:1000,creatorCreditKs:1500},'c1','d1');
await t4.dest();
const r4=await call('mingalarpar','TRANSFER_SETTLEMENT_CREATE',A.mingalarpar,{operationKey:'k4'});
await pumpAll();
assert.equal((await one('mingalarpar','SELECT status FROM transfer_settlement WHERE id=$1',[r4.settlement.settlementId])).status,'rejected');
assert.equal((await one('mingalarpar',"SELECT settlement_id FROM transfer_commission WHERE transfer_id='t004'")).settlement_id,null);
await t4.origin();

// 5. Peer down: request waits in the outbox and is delivered later; then the other side rejects.
peerDown=true;
const r5=await call('callme','TRANSFER_SETTLEMENT_CREATE',A.callme,{operationKey:'k5'});
await pumpAll();
assert.equal((await call('callme','TRANSFER_SETTLEMENT_LIST',A.callme)).settlements[0].syncing,true);
peerDown=false;await pools.callme.query('UPDATE transfer_settlement_outbox SET run_at=now()');await pumpAll();
const id5=r5.settlement.settlementId;
await call('mingalarpar','TRANSFER_SETTLEMENT_REJECT',A.mingalarpar,{settlementId:id5,reason:'amount check'});
await pumpAll();
for(const t of ['callme','mingalarpar']){
 assert.equal((await one(t,'SELECT status FROM transfer_settlement WHERE id=$1',[id5])).status,'rejected',t);
 assert.equal((await one(t,"SELECT settlement_id FROM transfer_commission WHERE transfer_id='t004'")).settlement_id,null,t);
}
assert.equal((await call('callme','TRANSFER_SETTLEMENT_LIST',A.callme)).settlements.length,2); // refused proposal never stored there
assert.equal((await call('mingalarpar','TRANSFER_SETTLEMENT_LIST',SA.mingalarpar)).settlements.length,3);
assert.equal((await call('mingalarpar','TRANSFER_SETTLEMENT_LIST',SA.mingalarpar)).settlements.find(s=>s.settlementId===r4.settlement.settlementId).rejection.reason,'TRANSFER_SETTLEMENT_OUT_OF_SYNC');
console.log('transfer commission DB check: ALL PASSED');
await pools.callme.end();await pools.mingalarpar.end();
