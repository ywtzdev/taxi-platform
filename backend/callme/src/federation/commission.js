// TRANSFER_COMMISSION_V1 — commission on transferred orders and the two-sided settlement.
//
// Same rule as an order inside one company: the driver who accepts pays the commission from
// Balance and collects it back from the passenger (it is part of the fare).
//   Driver order  : origin creator's preset Driver Commission. The creator is credited at once
//                   (Call Me -> Cash Wallet, Mingalarpar -> Balance) by the origin company.
//   Staff order   : origin's Admin Commission. Not credited to any wallet; kept as a record.
// The accepting company deducts it and owes it to the origin company (transfer_commission, both sides).
// Settlement: one Admin request nets both directions; originals and the net are both kept.
// Creator side approves first (the request itself), then the other side approves or rejects.
// SuperAdmin can view only.
import crypto from 'node:crypto';
import {fail,uuid} from './engine.js';

const RULES={callme:{presets:[500,1000,1500],creditAttribute:'cashWallet'},
 mingalarpar:{presets:[1000,2000],creditAttribute:'balance'}};
const COMPANIES=['callme','mingalarpar'];
const MAX_KS=10_000_000,MAX_ITEMS=5000;
export const approvalsPerSide=()=>Math.max(1,Math.min(10,Number(process.env.TRANSFER_SETTLEMENT_APPROVALS_PER_SIDE)||1));
const clean=v=>String(v||'').toLowerCase().replace(/[ _-]/g,'');
const label=t=>t==='callme'?'Call Me':'Mingalarpar';
const ks=v=>{const n=Number(v);return Number.isSafeInteger(n)&&n>=0&&n<=MAX_KS?n:0;};
const text=(v,max=120)=>String(v??'').trim().slice(0,max);

/** Terms fixed by the origin company when the order is transferred (travel inside the offer). */
export function commissionTerms(tenant,order,creator){
 const r=RULES[tenant];if(!r)throw Error('Unknown company');
 const originDisplay=text(order.orderDisplayIdV2||order.visibleOrderId,40);
 const staffCreator=['admin','monitor','superadmin'].includes(clean(creator?.role));
 const isAdmin=typeof order.isAdminOrder==='boolean'?order.isAdminOrder:staffCreator;
 if(isAdmin){const a=ks(order.adminOrderCommission);return {v:1,kind:'ADMIN',amountKs:a,fareKs:a,creatorCreditKs:0,originDisplay};}
 const fee=ks(order.serviceFee),custom=ks(order.customServiceFee);
 // A custom commission is collected outside the wallets inside one company too: fare only.
 if(custom>0)return {v:1,kind:'CUSTOM',amountKs:0,fareKs:custom,creatorCreditKs:0,originDisplay};
 // Transferred orders pass the full Driver Commission into fareKs (1000->1000, 1500->1500)
 // so the accepting driver collects the exact amount deducted from their wallet.
 return {v:1,kind:'DRIVER',amountKs:fee,fareKs:fee,creatorCreditKs:r.presets.includes(fee)?fee:0,originDisplay};
}
/** Validated terms or null (old transfers carry none and keep the old behaviour). */
export function termsOf(row){
 const t=row?.order_data?._commission;
 if(!t||typeof t!=='object'||t.v!==1||!['ADMIN','DRIVER','CUSTOM'].includes(t.kind))return null;
 const amountKs=ks(t.amountKs),fareKs=ks(t.fareKs),creatorCreditKs=ks(t.creatorCreditKs);
 if(creatorCreditKs>amountKs||(t.kind==='CUSTOM'&&amountKs>0))return null;
 return {kind:t.kind,amountKs,fareKs,creatorCreditKs:t.kind==='DRIVER'?creatorCreditKs:0,originDisplay:text(t.originDisplay,40)};
}
export const fareKsOf=row=>termsOf(row)?.fareKs||0;

async function insertLedger(client,row,t,destinationDisplay){
 const r=await client.query(`INSERT INTO transfer_commission(transfer_id,kind,payer,payee,amount_ks,creator_credit_ks,origin_display,destination_display,creator,driver)
  VALUES($1,$2,$3,$4,$5,$6,$7,$8,$9,$10) ON CONFLICT(transfer_id) DO NOTHING RETURNING transfer_id`,
  [row.id,t.kind,row.destination,row.origin,t.amountKs,t.creatorCreditKs,t.originDisplay,text(destinationDisplay,40),row.creator,row.driver||null]);
 return r.rowCount===1;
}
async function accountOf(client,userId){
 const r=await client.query('SELECT "$id" FROM app."UserAccount" WHERE "userId"=$1 LIMIT 2',[String(userId||'')]);
 return r.rowCount===1?r.rows[0].$id:null;
}

/** Accepting company, inside the same transaction that completes the order. */
export async function completedDestination(ctx,em,row){
 const t=termsOf(row);if(!t||t.kind==='CUSTOM'||t.amountKs<=0||!row.driver?.id)return;
 const order=await em.get('RideOrder',row.local_order_id).catch(()=>({}));
 const display=text(order.orderDisplayIdV2||order.visibleOrderId,40);
 if(!await insertLedger(ctx.client,row,t,display))return; // replay: already booked
 const account=await accountOf(ctx.client,row.driver.id);
 if(!account)fail(409,'TRANSFER_DRIVER_UNRESOLVED','Accepting driver account was not found');
 await em.increment('UserAccount',account,'balance',-t.amountKs);
 await em.create('WalletHistory','unique()',{userId:String(row.driver.id),amount:-t.amountKs,type:'commission_deduct',
  description:`${t.kind==='ADMIN'?'Admin':'Driver'} Commission ${t.amountKs} Ks for Transferred Order ${display||row.local_order_id.slice(-8)} (${label(row.origin)})`,timestamp:Date.now()});
}
/** Origin company, when the completed progress arrives from the accepting company. */
export async function completedOrigin(ctx,em,row,tenant){
 const t=termsOf(row);if(!t||t.kind==='CUSTOM'||t.amountKs<=0)return;
 const display=text(row.order_data?._completion?.receipt?.visibleOrderId||row.order_data?._completion?.receipt?.orderDisplayIdV2,40);
 if(!await insertLedger(ctx.client,row,t,display))return;
 if(t.kind!=='DRIVER'||t.creatorCreditKs<=0)return;
 const account=await accountOf(ctx.client,row.creator?.id);
 if(!account){console.error('transfer commission: creator account missing, credit kept in record only',row.id);return;}
 await em.increment('UserAccount',account,RULES[tenant].creditAttribute,t.creatorCreditKs);
 await em.create('WalletHistory','unique()',{userId:String(row.creator.id),amount:t.creatorCreditKs,type:'cash_wallet_credit',
  description:`Preset Driver Commission ${t.creatorCreditKs} Ks for creating Order ${t.originDisplay||row.local_order_id.slice(-8)} (transferred to ${label(row.destination)})`,timestamp:Date.now()});
}

/** Record a 2,000 Ks cancellation penalty owed by Origin to Destination (both sides, idempotent). */
export async function recordCancelPenalty(ctx,row,originDisplay,destinationDisplay){
 const r=await ctx.client.query(`INSERT INTO transfer_commission(transfer_id,kind,payer,payee,amount_ks,creator_credit_ks,origin_display,destination_display,creator,driver)
  VALUES($1,'PENALTY',$2,$3,2000,0,$4,$5,$6,$7) ON CONFLICT(transfer_id) DO NOTHING RETURNING transfer_id`,
  [row.id,row.origin,row.destination,text(originDisplay,40),text(destinationDisplay,40),row.creator,row.driver||null]);
 return r.rowCount===1;
}

// ---------- settlement ----------
const isAdmin=a=>clean(a?.role)==='admin';
const canView=a=>['admin','superadmin'].includes(clean(a?.role));
const requireView=a=>{if(!canView(a))fail(403,'TRANSFER_RECORDS_DENIED','Admin or SuperAdmin only');};
const requireAdmin=a=>{if(!isAdmin(a))fail(403,'TRANSFER_SETTLEMENT_ADMIN_ONLY','Only Admin can request or approve; SuperAdmin can view only');};
const person=(tenant,a)=>({tenant,userId:text(a.userId,64),name:text(a.name||a.userId,80),at:Date.now()});
export function totals(items){
 let callmeOwes=0,mingalarparOwes=0;
 for(const i of items){const a=Number(i.amount_ks??i.amountKs);if(i.payer==='callme')callmeOwes+=a;else mingalarparOwes+=a;}
 const net=callmeOwes-mingalarparOwes;
 return {callmeOwes,mingalarparOwes,netPayer:net>0?'callme':net<0?'mingalarpar':'',netAmount:Math.abs(net)};
}
const sideDone=(approvals,tenant)=>approvals.filter(a=>a.tenant===tenant).length>=approvalsPerSide();
const other=t=>t==='callme'?'mingalarpar':'callme';
function settlementView(s,pendingDelivery=0){
 return {settlementId:s.id,status:s.status,createdBy:s.created_by,createdCompany:s.created_tenant,
  callmeOwes:Number(s.callme_owes),mingalarparOwes:Number(s.mingalarpar_owes),netPayer:s.net_payer,netAmount:Number(s.net_amount),
  itemCount:s.item_count,note:s.note,approvals:s.approvals,rejection:s.rejection,approvalsPerSide:approvalsPerSide(),
  waitingFor:s.status!=='pending'?'':!sideDone(s.approvals,s.created_tenant)?s.created_tenant:other(s.created_tenant),
  syncing:pendingDelivery>0,createdAt:new Date(s.created_at).getTime(),completedAt:s.completed_at?new Date(s.completed_at).getTime():0};
}
const itemView=(r,tenant)=>({transferId:r.transfer_id,kind:r.kind,direction:r.payee===tenant?'RECEIVE':'PAY',payer:r.payer,payee:r.payee,
 amountKs:Number(r.amount_ks),creatorCreditKs:Number(r.creator_credit_ks),originOrder:r.origin_display,destinationOrder:r.destination_display,
 creatorName:r.creator?.name||'',creatorPhone:r.creator?.phone||'',driverName:r.driver?.name||'',driverPhone:r.driver?.phone||'',
 completedAt:new Date(r.completed_at).getTime(),settlementId:r.settlement_id||'',
 settled:false});
async function enqueue(client,settlementId,kind,data){
 await client.query('INSERT INTO transfer_settlement_outbox(id,settlement_id,kind,data) VALUES($1,$2,$3,$4)',[uuid(),settlementId,kind,data]);
}
async function lock(client){await client.query("SELECT pg_advisory_xact_lock(hashtextextended('transfer-settlement',0))");}
async function release(client,id){await client.query('UPDATE transfer_commission SET settlement_id=NULL WHERE settlement_id=$1',[id]);}
async function pendingDeliveries(client,ids){
 if(!ids.length)return new Map();
 const r=await client.query('SELECT settlement_id,count(*)::int n FROM transfer_settlement_outbox WHERE delivered_at IS NULL AND settlement_id=ANY($1) GROUP BY 1',[ids]);
 return new Map(r.rows.map(x=>[x.settlement_id,x.n]));
}
function monthRange(month){
 const m=/^(\d{4})-(\d{2})$/.exec(String(month||''));if(!m)return null;
 const y=Number(m[1]),mo=Number(m[2]);if(mo<1||mo>12)return null;
 // Myanmar time (UTC+06:30)
 const from=Date.UTC(y,mo-1,1)-390*60000,to=Date.UTC(mo===12?y+1:y,mo===12?0:mo,1)-390*60000;
 return [new Date(from),new Date(to)];
}

export function settlementHandlers(rt){
 const need=()=>{const r=rt();if(!r)fail(503,'TRANSFER_NOT_CONFIGURED','Transfer is not configured');return r;};
 return {
  // Admin Commission / Driver Commission / Penalty sub-lists: {kind:'ADMIN'|'DRIVER'|'PENALTY', month:'YYYY-MM' (optional)}
  async TRANSFER_COMMISSION_LIST({client},actor,body){
   requireView(actor);const {tenant}=need();
   const kind=String(body.kind||'').toUpperCase();if(!['ADMIN','DRIVER','PENALTY'].includes(kind))fail(400,'TRANSFER_RECORDS_INVALID','kind must be ADMIN, DRIVER, or PENALTY');
   const range=body.month?monthRange(body.month):null;if(body.month&&!range)fail(400,'TRANSFER_RECORDS_INVALID','month must be YYYY-MM');
   const r=await client.query(`SELECT c.*,s.status settlement_status FROM transfer_commission c LEFT JOIN transfer_settlement s ON s.id=c.settlement_id
    WHERE c.kind=$1 AND ($2::timestamptz IS NULL OR (c.completed_at>=$2 AND c.completed_at<$3)) ORDER BY c.completed_at DESC LIMIT 2000`,[kind,range?.[0]||null,range?.[1]||null]);
   const items=r.rows.map(x=>({...itemView(x,tenant),settled:x.settlement_status==='completed',inSettlement:x.settlement_status==='pending'}));
   const sum=f=>items.filter(f).reduce((a,i)=>a+i.amountKs,0);
   return {company:tenant,kind,month:body.month||'',items,summary:{
    receiveTotal:sum(i=>i.direction==='RECEIVE'),payTotal:sum(i=>i.direction==='PAY'),
    receiveOpen:sum(i=>i.direction==='RECEIVE'&&!i.settled),payOpen:sum(i=>i.direction==='PAY'&&!i.settled)}};
  },
  // What a new settlement would contain now (originals + net), and the pending one if any.
  async TRANSFER_SETTLEMENT_PREVIEW({client},actor){
   requireView(actor);const {tenant}=need();
   const open=(await client.query('SELECT payer,amount_ks,kind FROM transfer_commission WHERE settlement_id IS NULL')).rows;
   const pending=(await client.query("SELECT * FROM transfer_settlement WHERE status='pending' LIMIT 1")).rows[0];
   const t=totals(open);
   const byKind=k=>totals(open.filter(i=>i.kind===k));
   return {company:tenant,canRequest:isAdmin(actor)&&!pending&&open.length>0,canApprove:isAdmin(actor),itemCount:open.length,...t,
    admin:byKind('ADMIN'),driver:byKind('DRIVER'),penalty:byKind('PENALTY'),pending:pending?settlementView(pending,(await pendingDeliveries(client,[pending.id])).get(pending.id)||0):null};
  },
  async TRANSFER_SETTLEMENT_LIST({client},actor){
   requireView(actor);const {tenant}=need();
   const rows=(await client.query('SELECT * FROM transfer_settlement ORDER BY created_at DESC LIMIT 200')).rows;
   const d=await pendingDeliveries(client,rows.map(r=>r.id));
   return {company:tenant,canApprove:isAdmin(actor),settlements:rows.map(s=>settlementView(s,d.get(s.id)||0))};
  },
  async TRANSFER_SETTLEMENT_DETAIL({client},actor,body){
   requireView(actor);const {tenant}=need();
   const s=(await client.query('SELECT * FROM transfer_settlement WHERE id=$1',[text(body.settlementId,64)])).rows[0];
   if(!s)fail(404,'TRANSFER_SETTLEMENT_NOT_FOUND','Settlement not found');
   const items=(await client.query('SELECT * FROM transfer_commission WHERE transfer_id=ANY($1) ORDER BY completed_at',[s.transfer_ids])).rows
    .map(x=>({...itemView(x,tenant),settled:s.status==='completed'}));
   const d=await pendingDeliveries(client,[s.id]);
   return {company:tenant,settlement:settlementView(s,d.get(s.id)||0),items,
    canApprove:isAdmin(actor)&&s.status==='pending'&&!s.approvals.some(a=>a.tenant===tenant&&a.userId===actor.userId)&&
     (tenant===s.created_tenant?!sideDone(s.approvals,tenant):sideDone(s.approvals,s.created_tenant)),
    canReject:isAdmin(actor)&&s.status==='pending'&&tenant!==s.created_tenant&&sideDone(s.approvals,s.created_tenant)};
  },
  // {operationKey, note}
  async TRANSFER_SETTLEMENT_CREATE({client},actor,body){
   requireAdmin(actor);const {tenant}=need();
   const op=text(body.operationKey,128);if(!op)fail(400,'OPERATION_KEY_REQUIRED','operationKey is required');
   const id='ts_'+crypto.createHash('sha256').update(tenant+'|'+actor.userId+'|'+op).digest('hex').slice(0,24);
   await lock(client);
   const old=(await client.query('SELECT * FROM transfer_settlement WHERE id=$1',[id])).rows[0];
   if(old)return {duplicate:true,settlement:settlementView(old,1)};
   if((await client.query("SELECT 1 FROM transfer_settlement WHERE status='pending'")).rowCount)fail(409,'TRANSFER_SETTLEMENT_PENDING','Another settlement is waiting for approval');
   const items=(await client.query('SELECT * FROM transfer_commission WHERE settlement_id IS NULL ORDER BY completed_at LIMIT $1 FOR UPDATE',[MAX_ITEMS])).rows;
   if(!items.length)fail(409,'TRANSFER_SETTLEMENT_EMPTY','There is nothing to settle');
   const t=totals(items),approvals=[person(tenant,actor)],note=text(body.note,300);
   const s=(await client.query(`INSERT INTO transfer_settlement(id,created_tenant,created_by,status,callme_owes,mingalarpar_owes,net_payer,net_amount,item_count,transfer_ids,note,approvals)
    VALUES($1,$2,$3,'pending',$4,$5,$6,$7,$8,$9,$10,$11) RETURNING *`,[id,tenant,person(tenant,actor),t.callmeOwes,t.mingalarparOwes,t.netPayer,t.netAmount,items.length,items.map(i=>i.transfer_id),note,JSON.stringify(approvals)])).rows[0];
   await client.query('UPDATE transfer_commission SET settlement_id=$1 WHERE transfer_id=ANY($2)',[id,s.transfer_ids]);
   await enqueue(client,id,'settlement_propose',{settlementId:id,createdBy:s.created_by,note,approvals,totals:t,
    items:items.map(i=>({transferId:i.transfer_id,kind:i.kind,payer:i.payer,amountKs:Number(i.amount_ks)}))});
   return {duplicate:false,settlement:settlementView(s,1)};
  },
  async TRANSFER_SETTLEMENT_APPROVE({client},actor,body){
   requireAdmin(actor);const {tenant}=need();
   await lock(client);
   const s=(await client.query('SELECT * FROM transfer_settlement WHERE id=$1 FOR UPDATE',[text(body.settlementId,64)])).rows[0];
   if(!s)fail(404,'TRANSFER_SETTLEMENT_NOT_FOUND','Settlement not found');
   if(s.status!=='pending')fail(409,'TRANSFER_SETTLEMENT_CLOSED','This settlement is already '+s.status);
   if(s.approvals.some(a=>a.tenant===tenant&&a.userId===actor.userId))return {duplicate:true,settlement:settlementView(s)};
   if(tenant===s.created_tenant&&sideDone(s.approvals,tenant))fail(409,'TRANSFER_SETTLEMENT_WAITING_PEER','Waiting for the other company');
   if(tenant!==s.created_tenant&&!sideDone(s.approvals,s.created_tenant))fail(409,'TRANSFER_SETTLEMENT_WAITING_PEER','Waiting for the other company');
   const a=person(tenant,actor),approvals=[...s.approvals,a];
   const done=sideDone(approvals,'callme')&&sideDone(approvals,'mingalarpar');
   const r=(await client.query(`UPDATE transfer_settlement SET approvals=$2,status=$3,completed_at=CASE WHEN $3='completed' THEN now() END,updated_at=now() WHERE id=$1 RETURNING *`,
    [s.id,JSON.stringify(approvals),done?'completed':'pending'])).rows[0];
   await enqueue(client,s.id,'settlement_approve',{settlementId:s.id,approval:a});
   return {duplicate:false,settlement:settlementView(r,1)};
  },
  // Only the company that did not create the request can reject it (no cross-company race).
  async TRANSFER_SETTLEMENT_REJECT({client},actor,body){
   requireAdmin(actor);const {tenant}=need();
   await lock(client);
   const s=(await client.query('SELECT * FROM transfer_settlement WHERE id=$1 FOR UPDATE',[text(body.settlementId,64)])).rows[0];
   if(!s)fail(404,'TRANSFER_SETTLEMENT_NOT_FOUND','Settlement not found');
   if(s.status!=='pending')fail(409,'TRANSFER_SETTLEMENT_CLOSED','This settlement is already '+s.status);
   if(tenant===s.created_tenant)fail(409,'TRANSFER_SETTLEMENT_REJECT_PEER_ONLY','Ask the other company to reject this request');
   const rejection={...person(tenant,actor),reason:text(body.reason,300)};
   const r=(await client.query(`UPDATE transfer_settlement SET status='rejected',rejection=$2,updated_at=now() WHERE id=$1 RETURNING *`,[s.id,rejection])).rows[0];
   await release(client,s.id);
   await enqueue(client,s.id,'settlement_reject',{settlementId:s.id,rejection});
   return {settlement:settlementView(r,1)};
  }
 };
}

/** Peer message (already authenticated). Idempotent by message id. */
export async function receiveSettlement(r,message){
 const {tenant,peer}=r;
 if(message.sender!==peer||message.recipient!==tenant)fail(403,'TRANSFER_PEER_DENIED','Wrong federation peer');
 const fingerprint=crypto.createHash('sha256').update(JSON.stringify({kind:message.kind,data:message.data})).digest('hex');
 return r.transaction(async ctx=>{
  const {client}=ctx;
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['fed-inbox:'+peer+':'+message.id]);
  const prior=(await client.query('SELECT * FROM federation_inbox WHERE sender=$1 AND id=$2',[peer,message.id])).rows[0];
  if(prior){if(prior.body_hash!==fingerprint)fail(409,'TRANSFER_MESSAGE_CONFLICT','Message ID has a different payload');return prior.result;}
  await lock(client);
  const result=await applySettlement(client,tenant,peer,message.kind,message.data||{});
  await client.query('INSERT INTO federation_inbox(sender,id,body_hash,result) VALUES($1,$2,$3,$4)',[peer,message.id,fingerprint,result]);
  return result;
 });
}
async function applySettlement(client,tenant,peer,kind,d){
 const id=text(d.settlementId,64);if(!/^ts_[a-f0-9]{24}$/.test(id))fail(400,'TRANSFER_INVALID','Invalid settlement id');
 const s=(await client.query('SELECT * FROM transfer_settlement WHERE id=$1 FOR UPDATE',[id])).rows[0];
 if(kind==='settlement_propose'){
  if(s)return {accepted:true};
  if((await client.query("SELECT 1 FROM transfer_settlement WHERE status='pending'")).rowCount)return {rejected:true,code:'TRANSFER_SETTLEMENT_PENDING'};
  const items=Array.isArray(d.items)?d.items:[];
  if(!items.length||items.length>MAX_ITEMS)fail(400,'TRANSFER_INVALID','Invalid settlement items');
  const approvals=Array.isArray(d.approvals)?d.approvals:[];
  if(approvals.some(a=>a?.tenant!==peer))fail(403,'TRANSFER_PEER_DENIED','Approvals must come from the requesting company');
  const ids=items.map(i=>String(i.transferId));
  const local=(await client.query('SELECT * FROM transfer_commission WHERE transfer_id=ANY($1) FOR UPDATE',[ids])).rows;
  const byId=new Map(local.map(x=>[x.transfer_id,x]));
  const ok=new Set(ids).size===ids.length&&items.every(i=>{const x=byId.get(String(i.transferId));
   return x&&!x.settlement_id&&x.kind===i.kind&&x.payer===i.payer&&Number(x.amount_ks)===Number(i.amountKs);});
  if(!ok)return {rejected:true,code:'TRANSFER_SETTLEMENT_OUT_OF_SYNC'};
  const t=totals(local);
  if(JSON.stringify(t)!==JSON.stringify(totals(items.map(i=>({payer:i.payer,amountKs:i.amountKs})))))return {rejected:true,code:'TRANSFER_SETTLEMENT_OUT_OF_SYNC'};
  const createdBy={tenant:peer,userId:text(d.createdBy?.userId,64),name:text(d.createdBy?.name,80),at:Number(d.createdBy?.at)||Date.now()};
  await client.query(`INSERT INTO transfer_settlement(id,created_tenant,created_by,status,callme_owes,mingalarpar_owes,net_payer,net_amount,item_count,transfer_ids,note,approvals)
   VALUES($1,$2,$3,'pending',$4,$5,$6,$7,$8,$9,$10,$11)`,[id,peer,createdBy,t.callmeOwes,t.mingalarparOwes,t.netPayer,t.netAmount,ids.length,ids,text(d.note,300),
   JSON.stringify(approvals.map(a=>({tenant:peer,userId:text(a.userId,64),name:text(a.name,80),at:Number(a.at)||Date.now()})))]);
  await client.query('UPDATE transfer_commission SET settlement_id=$1 WHERE transfer_id=ANY($2)',[id,ids]);
  return {accepted:true};
 }
 if(!s)fail(409,'TRANSFER_SETTLEMENT_NOT_FOUND','Settlement is not known yet');
 if(kind==='settlement_approve'){
  const a=d.approval;if(!a||a.tenant!==peer||!a.userId)fail(403,'TRANSFER_PEER_DENIED','Invalid approval');
  if(s.status==='completed'||s.approvals.some(x=>x.tenant===peer&&x.userId===a.userId))return {status:s.status};
  if(s.status==='rejected')return {status:'rejected',conflict:true};
  const approvals=[...s.approvals,{tenant:peer,userId:text(a.userId,64),name:text(a.name,80),at:Number(a.at)||Date.now()}];
  const done=sideDone(approvals,'callme')&&sideDone(approvals,'mingalarpar');
  await client.query(`UPDATE transfer_settlement SET approvals=$2,status=$3,completed_at=CASE WHEN $3='completed' THEN now() END,updated_at=now() WHERE id=$1`,
   [id,JSON.stringify(approvals),done?'completed':'pending']);
  return {status:done?'completed':'pending'};
 }
 if(kind==='settlement_reject'){
  if(s.status==='rejected')return {status:'rejected'};
  if(s.status==='completed')return {status:'completed',conflict:true};
  if(s.created_tenant!==tenant)fail(403,'TRANSFER_PEER_DENIED','Only the receiving company can reject');
  const rj=d.rejection||{};
  await client.query(`UPDATE transfer_settlement SET status='rejected',rejection=$2,updated_at=now() WHERE id=$1`,
   [id,{tenant:peer,userId:text(rj.userId,64),name:text(rj.name,80),at:Number(rj.at)||Date.now(),reason:text(rj.reason,300)}]);
  await release(client,id);
  return {status:'rejected'};
 }
 fail(400,'TRANSFER_UNKNOWN_MESSAGE','Unknown settlement message');
}

/** Worker: deliver settlement messages in order. A peer refusal of a proposal closes it locally. */
export async function pumpSettlement(r){
 const item=(await r.pool.query(`UPDATE transfer_settlement_outbox SET lease_until=now()+interval '30 seconds' WHERE sequence=(
  SELECT sequence FROM transfer_settlement_outbox WHERE delivered_at IS NULL AND run_at<=now() AND (lease_until IS NULL OR lease_until<now())
  ORDER BY sequence FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *`)).rows[0];
 if(!item)return false;
 // Strict order: never pass an earlier undelivered message.
 const earlier=(await r.pool.query('SELECT 1 FROM transfer_settlement_outbox WHERE delivered_at IS NULL AND sequence<$1 LIMIT 1',[item.sequence])).rowCount;
 if(earlier){await r.pool.query('UPDATE transfer_settlement_outbox SET lease_until=NULL WHERE sequence=$1',[item.sequence]);return false;}
 try{
  const reply=await r.network.send({id:item.id,kind:item.kind,data:item.data});
  await r.transaction(async ctx=>{
   await ctx.client.query('UPDATE transfer_settlement_outbox SET delivered_at=now(),lease_until=NULL,last_error=NULL WHERE sequence=$1',[item.sequence]);
   if(item.kind==='settlement_propose'&&reply?.rejected){
    await lock(ctx.client);
    const u=await ctx.client.query(`UPDATE transfer_settlement SET status='rejected',rejection=$2,updated_at=now() WHERE id=$1 AND status='pending' RETURNING id`,
     [item.settlement_id,{tenant:r.peer,userId:'system',name:'System',at:Date.now(),reason:String(reply.code||'REFUSED').slice(0,80)}]);
    if(u.rowCount){await release(ctx.client,item.settlement_id);
     await ctx.client.query('UPDATE transfer_settlement_outbox SET delivered_at=now(),last_error=$2 WHERE settlement_id=$1 AND delivered_at IS NULL',[item.settlement_id,'PROPOSAL_REFUSED']);}
   }
  });
 }catch(error){
  const code=String(error.publicCode||'PEER_UNAVAILABLE').slice(0,80);
  await r.pool.query(`UPDATE transfer_settlement_outbox SET attempts=attempts+1,lease_until=NULL,last_error=$2,
   run_at=now()+LEAST(30,power(2,LEAST(attempts,5)))*interval '1 second' WHERE sequence=$1`,[item.sequence,code]);
  return false;
 }
 return true;
}
