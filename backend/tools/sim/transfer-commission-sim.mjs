// End-to-end simulation: Call Me <-> Mingalarpar order transfer with commission + settlement.
// Starts a temporary embedded PostgreSQL and both companies' real backends as child processes
// (tools/sim/sim-side.mjs) connected by the real signed federation HTTP link on 127.0.0.1.
// Never touches a VPS or a company database; everything is stopped and deleted at the end.
//   EMBEDDED_PG_DIR=<dir with node_modules/embedded-postgres> node tools/sim/transfer-commission-sim.mjs
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {createRequire} from 'node:module';
import {fileURLToPath,pathToFileURL} from 'node:url';

const HERE=path.dirname(fileURLToPath(import.meta.url));
const req=createRequire(path.join(process.env.EMBEDDED_PG_DIR,'package.json'));
const EmbeddedPostgres=(await import(pathToFileURL(req.resolve('embedded-postgres')).href)).default;
const sha=s=>crypto.createHash('sha256').update(s).digest('hex');
const step=m=>console.log('✓',m);
const CTL={callme:18091,mingalarpar:18092};
const dataDir=fs.mkdtempSync(path.join(os.tmpdir(),'taxi-sim-pg-'));
const pg=new EmbeddedPostgres({databaseDir:dataDir,user:'sim',password:'sim',port:55432,persistent:false,onLog:()=>{},onError:()=>{}});
const kids=[];
await pg.initialise();await pg.start();
try{
 for(const t of ['callme','mingalarpar'])await pg.createDatabase(t+'_sim_test');
 const secret=crypto.randomBytes(32).toString('hex');
 await Promise.all(['callme','mingalarpar'].map(t=>new Promise((resolve,reject)=>{
  const k=spawn(process.execPath,[path.join(HERE,'sim-side.mjs'),t],{env:{...process.env,FEDERATION_HMAC_SECRET:secret},stdio:['ignore','pipe','pipe']});
  kids.push(k);let out='';
  k.stdout.on('data',d=>{out+=d;if(out.includes('READY '+t))resolve();});
  k.stderr.on('data',d=>{const s=String(d);if(!/idle connection lost/.test(s))process.stderr.write(`[${t}] ${s}`);});
  k.on('exit',c=>reject(Error(`${t} exited ${c}: ${out.slice(-800)}`)));
 })));
 const rpc=async(t,op,args={})=>{const r=await fetch(`http://127.0.0.1:${CTL[t]}`,{method:'POST',body:JSON.stringify({op,...args})});const j=await r.json();if(!j.ok)throw Error(`${t}.${op}: ${j.error}`);return j.out;};
 const C='callme',M='mingalarpar';
 const drain=async()=>{for(let i=0;i<50;i++){const a=await rpc(C,'drain'),b=await rpc(M,'drain');if(!a.worked&&!b.worked)return;}};
 const act=(t,token,action,data={})=>rpc(t,'act',{token,action,data});
 const ok=async(t,token,action,data={})=>{const r=await act(t,token,action,{operationKey:action+':'+crypto.randomUUID(),...data});assert.equal(r.status,200,`${t} ${action}: ${JSON.stringify(r.body)}`);return r.body.result;};
 const acct=(t,id)=>rpc(t,'get',{c:'UserAccount',id});
 // ---------- seed ----------
 const settings={appCommission:300,adminOrderFee:500,orderIdV2Enabled:true,financeV2Enabled:true,cashWithdrawalEnabled:true,adminCommissionEnabled:false,
  perKmRate:1000,waitingRatePerMin:150,extraChargeStart:7000,customExtraCharges:'[]',customHoursPricing:'[]'};
 const people={callme:[['ca-cre','09222001','Driver','2001'],['ca-drv','09222002','Driver','2002'],['ca-adm','09222003','Admin','2003'],['ca-sup','09222004','SuperAdmin','2004']],
  mingalarpar:[['mp-cre','09333001','Driver','1001'],['mp-drv','09333002','Driver','1002'],['mp-adm','09333003','Admin','1003'],['mp-sup','09333004','SuperAdmin','1004']]};
 const S={};
 for(const t of [C,M]){
  await rpc(t,'create',{c:'AppSettings',id:'settings',data:settings});
  await rpc(t,'create',{c:'AdminCommissionAccountV2',id:'global',data:{balance:0,lifetimeEarned:0,lifetimeCleared:0,updatedAt:0,lastLedgerAt:0}}).catch(()=>{});
  await rpc(t,'create',{c:'DispatchRuntimeConfig',id:'dispatch',data:{distanceWaveSeconds:15,globalStaffSeconds:30}}).catch(()=>{});
  for(const [id,phone,role,userId] of people[t]){
   await rpc(t,'create',{c:'UserAccount',id,data:{phone,role,userId,name:id,passcode:sha('fixture'),balance:50000,cashWallet:0,coinBalance:0,vehicleClass:'FIELDER',bannedUntil:0,firstLogin:false}});
   await rpc(t,'create',{c:'DriverProfile',id:'p-'+id,data:{phone,name:id,carNo:'SIM-'+userId,vehicleClass:'FIELDER'}});
   const r=await act(t,'','ISSUE_SESSION',{phone,passcodeProof:sha('fixture'),deviceId:'sim-device'});
   assert.equal(r.status,200,t+' login '+JSON.stringify(r.body));S[id]=r.body.result.sessionToken;
  }
 }
 step('both companies running (real code, separate processes), 8 accounts logged in');
 const order=(t,id,creator,phone,extra)=>rpc(t,'create',{c:'RideOrder',id,data:{status:'pending',isManualTrip:false,isScheduled:false,iceOrder:false,creatorId:creator,createdBy:phone,creatorName:creator,
  requestedVehicleClass:'FIELDER',dispatchType:'GLOBAL',dispatchWave:'GLOBAL_READY',dispatchRevision:1,dispatchStartedAt:Date.now(),paymentMethod:'CASH',pickupAddress:'Sim Pickup',dropoffAddress:'Sim Drop',
  appCommission:300,orderDisplayIdV2:'App-S'+id.slice(-3),visibleOrderId:'App-S'+id.slice(-3),timestamp:Date.now(),alertExpiresAt:Date.now()+120000,...extra}});

 async function transferRide({origin,dest,orderId,creatorKey,driverKey,driverUser,driverPhone,extra,expect}){
  await order(origin,orderId,expect.creatorUser,expect.creatorPhone,extra);
  const tr=await ok(origin,S[creatorKey],'TRANSFER_ORDER',{orderId});
  await drain();
  const [row]=await rpc(dest,'sql',{q:'SELECT * FROM federation_transfer WHERE id=$1',params:[tr.transferId]});
  assert.ok(row,'offer arrived at '+dest);assert.equal(row.state,'pending');
  const remote=await rpc(dest,'get',{c:'RideOrder',id:row.local_order_id});
  assert.equal(Number(remote.customServiceFee),expect.fare,'fare part on destination order');
  assert.equal(remote.transferCommissionKind,expect.kind,'popup kind');assert.equal(Number(remote.transferCommissionKs),expect.amount,'popup amount');
  await rpc(dest,'create',{c:'ActiveDriverLocation',id:'loc-'+driverUser,data:{phone:driverPhone,lat:16.8,lng:96.1,lastUpdated:Date.now()}}).catch(()=>{});
  await rpc(dest,'create',{c:'DispatchOffer',id:`sdo_${sha(`${row.local_order_id}:${driverUser}`).slice(0,30)}`,data:{orderId:row.local_order_id,userId:driverUser,phone:driverPhone,wave:'GLOBAL',status:'OFFERED',offeredAt:Date.now(),acceptNotBefore:0,revealNotBefore:0}}).catch(()=>{}); // dispatch may have offered already
  const before=await acct(dest,driverKey);
  for(let i=0;;i++){ // real dispatch keeps non-VIP accept locked for a few seconds
   const r=await act(dest,S[driverKey],'ACCEPT_ORDER',{orderId:row.local_order_id,driverName:driverKey,carNo:'SIM-'+driverUser,operationKey:'acc:'+crypto.randomUUID()});
   if(r.status===200)break;
   assert.ok(r.body.code==='ACCEPT_LOCKED'&&i<40,dest+' ACCEPT_ORDER: '+JSON.stringify(r.body));await new Promise(r=>setTimeout(r,300));
  }
  let accepted;
  for(let i=0;i<30;i++){await drain();accepted=await rpc(dest,'get',{c:'RideOrder',id:row.local_order_id});if(accepted.status==='accepted')break;await new Promise(r=>setTimeout(r,300));}
  assert.equal(accepted.status,'accepted','destination order accepted');
  assert.equal((await rpc(origin,'sql',{q:'SELECT state FROM federation_transfer WHERE id=$1',params:[tr.transferId]}))[0].state,'accepted','origin sees accepted');
  const now=Date.now();
  const trip={id:row.local_order_id,rideOrderId:row.local_order_id,driverId:driverUser,driverPhone,driverName:driverKey,carNo:'SIM-'+driverUser,
   startPoint:'Sim Pickup',endPoint:'Sim Drop',startLat:16.8,startLng:96.1,endLat:16.81,endLng:96.11,distance:1.2,distanceSteps100m:12,ratePerKm:1000,distanceFare:1200,startFare:7000,
   waitingSeconds:0,waitingRatePerMinute:150,waitingFare:0,extraLines:[],totalExtraChargesFare:0,extraChargesMap:{},extraChargesRemovedMap:{},demandFare:0,minusDemandFare:0,minusStops:0,locations:2,
   timestamp:now,startTime:now-600000,endTime:now,date:new Date().toISOString().slice(0,10),routePath:[],isManualTrip:false,isAdminOrder:false,isDongOrder:false,dongPrice:0,
   adminOrderCommission:0,appCommission:Number(accepted.appCommission),serviceFee:0,customServiceFee:Number(accepted.customServiceFee),domeFee:0,
   visibleOrderId:accepted.visibleOrderId,orderDisplayIdV2:accepted.orderDisplayIdV2,cost:8200+expect.fare};
  const s=await rpc(dest,'settle',{token:S[driverKey],payload:{action:'SETTLE_TRIP',deviceId:'sim-device',trip}});
  assert.equal(s.status,200,'settlement on '+dest+': '+JSON.stringify(s.body).slice(0,500));
  await drain();
  const after=await acct(dest,driverKey);
  assert.equal(Number(before.balance)-Number(after.balance),300+expect.amount,`${dest} accepting driver pays App 300 + ${expect.amount}`);
  assert.equal((await rpc(origin,'sql',{q:'SELECT state FROM federation_transfer WHERE id=$1',params:[tr.transferId]}))[0].state,'completed','origin sees completed');
  for(const t of [origin,dest]){const [l]=await rpc(t,'sql',{q:'SELECT * FROM transfer_commission WHERE transfer_id=$1',params:[tr.transferId]});
   assert.ok(l,'ledger row on '+t);assert.equal(Number(l.amount_ks),expect.amount);assert.equal(l.kind,expect.kind);assert.equal(l.payer,dest);}
  const hist=(await rpc(dest,'sql',{q:`SELECT description FROM app."WalletHistory" WHERE "userId"=$1`,params:[driverUser]})).map(x=>x.description);
  assert.ok(hist.some(h=>h.includes('Transferred Order')),'wallet history line for the transfer commission: '+JSON.stringify(hist));
  step(`${origin} → ${dest} ${expect.kind}: fare part ${expect.fare} Ks, accepting driver paid 300 + ${expect.amount}, ledgers on both sides, history line`);
  return {transferId:tr.transferId,cost:s.body};
 }
 const cre0=await acct(C,'ca-cre');
 await transferRide({origin:C,dest:M,orderId:'sim-a01',creatorKey:'ca-cre',driverKey:'mp-drv',driverUser:'1002',driverPhone:'09333002',
  extra:{serviceFee:1000,customServiceFee:0,isAdminOrder:false},expect:{creatorUser:'2001',creatorPhone:'09222001',kind:'DRIVER',amount:1000,fare:500}});
 const cre1=await acct(C,'ca-cre');
 assert.equal(Number(cre1.cashWallet||0)-Number(cre0.cashWallet||0),1000,'Call Me creator Cash Wallet +1000');assert.equal(Number(cre1.balance),Number(cre0.balance));
 step('Call Me driver creator: Cash Wallet +1000 (Balance unchanged)');
 const adm0=await acct(C,'ca-adm');
 await transferRide({origin:C,dest:M,orderId:'sim-a02',creatorKey:'ca-adm',driverKey:'mp-drv',driverUser:'1002',driverPhone:'09333002',
  extra:{serviceFee:0,isAdminOrder:true,adminOrderCommission:2000},expect:{creatorUser:'2003',creatorPhone:'09222003',kind:'ADMIN',amount:2000,fare:2000}});
 const adm1=await acct(C,'ca-adm');assert.equal(Number(adm1.balance),Number(adm0.balance));assert.equal(Number(adm1.cashWallet||0),Number(adm0.cashWallet||0));
 step('Call Me staff order: Admin Commission is a record only, no wallet credit');
 const mc0=await acct(M,'mp-cre');
 await transferRide({origin:M,dest:C,orderId:'sim-m01',creatorKey:'mp-cre',driverKey:'ca-drv',driverUser:'2002',driverPhone:'09222002',
  extra:{serviceFee:2000,customServiceFee:0,isAdminOrder:false},expect:{creatorUser:'1001',creatorPhone:'09333001',kind:'DRIVER',amount:2000,fare:2000}});
 assert.equal(Number((await acct(M,'mp-cre')).balance)-Number(mc0.balance),2000,'Mingalarpar creator Balance +2000');
 step('Mingalarpar driver creator: Balance +2000');

 // ---------- records + settlement through the real actions ----------
 const ml=await ok(M,S['mp-sup'],'TRANSFER_COMMISSION_LIST',{kind:'DRIVER',month:new Date().toISOString().slice(0,7)});
 assert.deepEqual([ml.summary.receiveOpen,ml.summary.payOpen],[2000,1000]);
 assert.equal((await ok(C,S['ca-adm'],'TRANSFER_COMMISSION_LIST',{kind:'ADMIN'})).summary.receiveOpen,2000);
 assert.equal((await act(C,S['ca-cre'],'TRANSFER_COMMISSION_LIST',{kind:'ADMIN'})).body.code,'TRANSFER_RECORDS_DENIED');
 const pv=await ok(C,S['ca-adm'],'TRANSFER_SETTLEMENT_PREVIEW');
 assert.deepEqual([pv.callmeOwes,pv.mingalarparOwes,pv.netPayer,pv.netAmount],[2000,3000,'mingalarpar',1000]);
 step('records: originals Call Me owes 2,000 / Mingalarpar owes 3,000 → net Mingalarpar pays 1,000; drivers cannot open records');
 assert.equal((await act(M,S['mp-sup'],'TRANSFER_SETTLEMENT_CREATE',{operationKey:'sup-try'})).body.code,'TRANSFER_SETTLEMENT_ADMIN_ONLY');
 const sid=(await ok(M,S['mp-adm'],'TRANSFER_SETTLEMENT_CREATE',{note:'KPay sim'})).settlement.settlementId;
 await drain();
 const det=await ok(C,S['ca-sup'],'TRANSFER_SETTLEMENT_DETAIL',{settlementId:sid});
 assert.equal(det.canApprove,false);assert.equal(det.items.length,3);assert.equal(det.settlement.netAmount,1000);
 assert.equal((await act(M,S['mp-adm'],'TRANSFER_SETTLEMENT_REJECT',{settlementId:sid,operationKey:'own'})).body.code,'TRANSFER_SETTLEMENT_REJECT_PEER_ONLY');
 assert.equal((await act(C,S['ca-sup'],'TRANSFER_SETTLEMENT_APPROVE',{settlementId:sid,operationKey:'sup'})).body.code,'TRANSFER_SETTLEMENT_ADMIN_ONLY');
 assert.equal((await ok(C,S['ca-adm'],'TRANSFER_SETTLEMENT_APPROVE',{settlementId:sid})).settlement.status,'completed');
 await drain();
 for(const t of [C,M]){const [s]=await rpc(t,'sql',{q:'SELECT status,callme_owes,mingalarpar_owes,net_amount FROM transfer_settlement WHERE id=$1',params:[sid]});
  assert.deepEqual([s.status,Number(s.callme_owes),Number(s.mingalarpar_owes),Number(s.net_amount)],['completed',2000,3000,1000],t);}
 assert.equal((await ok(M,S['mp-adm'],'TRANSFER_SETTLEMENT_PREVIEW')).itemCount,0);
 step('settlement: Mingalarpar Admin requested; SuperAdmin view-only; own side cannot reject; Call Me Admin approved → completed on both');

 // ---------- replay: completion messages delivered again → no double money ----------
 const cw=Number((await acct(C,'ca-cre')).cashWallet),mb=Number((await acct(M,'mp-drv')).balance);
 for(const t of [C,M])await rpc(t,'sql',{q:'DELETE FROM federation_inbox'});
 await rpc(M,'sql',{q:"UPDATE federation_outbox SET delivered_at=NULL,run_at=now() WHERE kind='progress'"});
 await drain();
 assert.equal(Number((await acct(C,'ca-cre')).cashWallet),cw,'re-delivered completion credits once');assert.equal(Number((await acct(M,'mp-drv')).balance),mb);
 step('re-delivered completion messages: no double credit or debit');
 for(const t of [C,M]){const j=await rpc(t,'sql',{q:"SELECT payload->>'fn' fn,payload->>'event' ev,attempts,left(last_error,160) err,dead_at IS NOT NULL dead FROM jobs WHERE last_error IS NOT NULL OR dead_at IS NOT NULL"});console.log(`jobs with errors on ${t}:`,JSON.stringify(j));}
 console.log('\nSIMULATION PASSED');
}finally{
 for(const k of kids)k.kill('SIGTERM');
 await new Promise(r=>setTimeout(r,500));
 await pg.stop().catch(()=>{});fs.rmSync(dataDir,{recursive:true,force:true});
}
process.exit(0);
