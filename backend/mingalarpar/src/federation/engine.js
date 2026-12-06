import {nextRideStage,rideStageOf} from './stage.js';
// Origin-authoritative handoff. Network failure never reopens an order or guesses
// an accept outcome. Native acceptance + durable confirmation share one local TX.
import crypto from 'node:crypto';
export const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
export const canonical=value=>JSON.stringify(sort(value));
function sort(value){return Array.isArray(value)?value.map(sort):value&&typeof value==='object'?Object.fromEntries(Object.keys(value).sort().map(k=>[k,sort(value[k])])):value;}
export const hash=value=>crypto.createHash('sha256').update(canonical(value)).digest('hex');
export const uuid=()=>crypto.randomUUID();
export const terminal=state=>['completed','cancelled','expired'].includes(state);
const staff=a=>['admin','monitor','superadmin'].includes(String(a?.role||'').toLowerCase().replace(/[ _-]/g,''));
const identity=a=>({id:String(a.userId||''),phone:String(a.phone||''),name:String(a.name||a.userId||''),role:String(a.role||'')});
const required=(value,name,max=128)=>{if(typeof value!=='string'||!value.trim()||value.length>max)fail(400,'TRANSFER_INVALID',name+' is required');return value.trim();};

export class Federation {
 constructor({tenant,peer,pool,transaction,adapter,send,now=()=>Date.now()}){
  if(!['callme','mingalarpar'].includes(tenant)||!['callme','mingalarpar'].includes(peer)||tenant===peer)throw new Error('Invalid federation peers');
  Object.assign(this,{tenant,peer,pool,transaction,adapter,send,now});
 }
 async row(ctx,id,lock=true){const r=await ctx.client.query('SELECT * FROM federation_transfer WHERE id=$1'+(lock?' FOR UPDATE':''),[id]);if(!r.rowCount)fail(404,'TRANSFER_NOT_FOUND','Transfer not found');return r.rows[0];}
 async byOrder(orderId){return (await this.pool.query('SELECT * FROM federation_transfer WHERE local_order_id=$1',[orderId])).rows[0]||null;}
 authorized(actor,row,{manage=false}={}){
  if(!actor?.userId)fail(401,'SESSION_INVALID','Please sign in again');
  if(row.local_role==='origin'&&row.creator.id===actor.userId)return true;
  if(!manage&&row.local_role==='destination'&&row.driver?.id===actor.userId)return true;
  if(staff(actor))return true;
  fail(403,'TRANSFER_ACCESS_DENIED','This account cannot access this transfer');
 }
 view(row){return {transferId:row.id,orderId:row.local_order_id,remoteOrderId:row.remote_order_id,
  origin:row.origin,destination:row.destination,localRole:row.local_role,status:row.state,version:Number(row.version),
  creator:row.creator,driver:row.state==='accepting'?null:row.driver,completedFare:row.order_data._completion?.cost??null,rideStage:rideStageOf(row),
  expiresAt:new Date(row.expires_at).getTime()};}
 snapshot(row){return {...this.view(row),intentId:row.order_data._acceptIntent||'',targetSequence:Number(row.target_sequence)};}
 async enqueue(ctx,row,kind,data){await ctx.client.query('INSERT INTO federation_outbox(id,transfer_id,kind,data) VALUES($1,$2,$3,$4)',[uuid(),row.id,kind,data]);}
 async project(ctx,row){await this.adapter.project(ctx,row);}
 async change(ctx,row,state,patch={}){
  const driver=Object.hasOwn(patch,'driver')?patch.driver:row.driver,orderData=patch.order_data??row.order_data;
  const r=(await ctx.client.query(`UPDATE federation_transfer SET state=$2,driver=$3,order_data=$4,version=version+1,
   target_sequence=$5,updated_at=now() WHERE id=$1 RETURNING *`,[row.id,state,driver,orderData,patch.target_sequence??row.target_sequence])).rows[0];
  await this.project(ctx,r);return r;
 }
 async start(actor,body){
  const orderId=required(body.orderId,'orderId'),op=required(body.operationKey,'operationKey',256);
  return this.transaction(async ctx=>{
   // Serialize against native local accept/cancel before changing public status.
   await ctx.client.query('SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[orderId]);
   const prior=(await ctx.client.query('SELECT * FROM federation_operation WHERE actor_id=$1 AND operation_key=$2',[actor.$id||actor.userId,op])).rows[0];
   if(prior){if(prior.order_id!==orderId)fail(409,'OPERATION_CONFLICT','Operation belongs to another order');return this.view(await this.row(ctx,prior.transfer_id));}
   const order=await this.adapter.order(ctx,orderId);
   // MINGALARPAR_TRANSFER_APP_ONLY_V1: Customer-portal orders (CS-xxx display ids) are never
   // transferable. Only driver-created App-Mxxx / App-Dxxx orders may move across companies.
   if(order.customerPortalOrder===true)fail(409,'TRANSFER_CUSTOMER_ORDER','Only App-Mxxx / App-Dxxx orders can be transferred; Customer (CS-xxx) orders cannot');
   if(!(staff(actor)||order.creatorId===actor.userId||order.createdBy===actor.phone))fail(403,'TRANSFER_ACCESS_DENIED','Only the creator or Staff can transfer this order');
   if(order.isManualTrip||order.isScheduled||order.acceptedBy||order.acceptedById||!['pending','frozen'].includes(String(order.status).toLowerCase()))fail(409,'TRANSFER_ORDER_STATE','Only an unaccepted, unscheduled App order can be transferred');
   if(String(order.paymentMethod||'CASH').toUpperCase()!=='CASH')fail(409,'TRANSFER_PAYMENT_UNSUPPORTED','Cross-company wallet settlement is not configured; only cash orders can be transferred');
   if((await ctx.client.query('SELECT 1 FROM federation_transfer WHERE local_order_id=$1',[orderId])).rowCount)fail(409,'TRANSFER_ALREADY_EXISTS','This order already has a transfer; transfer loops are not allowed');
   const id=uuid(),remote='x'+id.replaceAll('-',''),creator=await this.adapter.creator(ctx,order,actor);
   const safe=await this.adapter.exportOrder(ctx,order,creator,body),expires=new Date(this.now()+180000);
   let row=(await ctx.client.query(`INSERT INTO federation_transfer(id,local_role,origin,destination,local_order_id,remote_order_id,state,creator,order_data,expires_at)
    VALUES($1,'origin',$2,$3,$4,$5,'transferring',$6,$7,$8) RETURNING *`,[id,this.tenant,this.peer,orderId,remote,creator,safe,expires])).rows[0];
   await ctx.client.query('INSERT INTO federation_operation VALUES($1,$2,$3,$4)',[actor.$id||actor.userId,op,orderId,id]);
   await this.project(ctx,row);
   await this.enqueue(ctx,row,'offer',{...this.snapshot(row),sourceOrderId:orderId,targetOrderId:remote,order:safe});
   return this.view(row);
  });
 }
 async cancel(actor,orderId){return this.transaction(async ctx=>{
  const found=await this.byOrder(orderId);if(!found)fail(404,'TRANSFER_NOT_FOUND','Transfer not found');
  let row=await this.row(ctx,found.id);this.authorized(actor,row,{manage:true});
  if(row.state==='cancelled')return this.view(row);
  const stage=rideStageOf(row);
  if(row.state==='in_progress'||['arrived','driver_arrived','started','departed','driving','in_progress'].includes(stage))
   fail(409,'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED','ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။');
  if(row.state==='accepted')fail(409,'STAFF_CANCEL_FINANCE_REQUIRED','Choose Driver compensation, commission deduction, or No Fee before cancelling this accepted Order');
  if(row.local_role!=='origin')fail(409,'TRANSFER_ORIGIN_ONLY','Cancel an unaccepted transfer from its original app');
  if(!['transferring','pending'].includes(row.state))fail(409,'TRANSFER_ACCEPT_IN_PROGRESS','A driver is accepting or has accepted this order; cancellation was not applied');
  row=await this.change(ctx,row,'cancelled');await this.enqueue(ctx,row,'snapshot',this.snapshot(row));return this.view(row);
 });}
 async receive(sender,message){
  if(sender!==this.peer||message.recipient!==this.tenant||message.sender!==sender)fail(403,'TRANSFER_PEER_DENIED','Wrong federation peer');
  required(message.id,'messageId');const fingerprint=hash({kind:message.kind,data:message.data});
  return this.transaction(async ctx=>{
   await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['fed-inbox:'+sender+':'+message.id]);
   const prior=(await ctx.client.query('SELECT * FROM federation_inbox WHERE sender=$1 AND id=$2',[sender,message.id])).rows[0];
   if(prior){if(prior.body_hash!==fingerprint)fail(409,'TRANSFER_MESSAGE_CONFLICT','Message ID has a different payload');return prior.result;}
   const result=await this.apply(ctx,message.kind,message.data);
   await ctx.client.query('INSERT INTO federation_inbox(sender,id,body_hash,result) VALUES($1,$2,$3,$4)',[sender,message.id,fingerprint,result]);
   return result;
  });
 }
 async apply(ctx,kind,data){
  if(kind==='offer'){
   if(data.origin!==this.peer||data.destination!==this.tenant)fail(403,'TRANSFER_PEER_DENIED','Offer has invalid companies');
   if(!/^x[a-f0-9]{32}$/.test(data.targetOrderId)||data.targetOrderId!=='x'+required(data.transferId,'transferId').replaceAll('-',''))fail(400,'TRANSFER_INVALID','Invalid target order identity');
   const existing=(await ctx.client.query('SELECT * FROM federation_transfer WHERE id=$1 FOR UPDATE',[data.transferId])).rows[0];
   if(existing)return this.snapshot(existing);
   const expires=new Date(data.expiresAt);if(!Number.isFinite(expires.getTime())||expires.getTime()>this.now()+240000)fail(400,'TRANSFER_INVALID','Invalid transfer expiry');
   const state=expires.getTime()<=this.now()?'expired':'pending';
   const row=(await ctx.client.query(`INSERT INTO federation_transfer(id,local_role,origin,destination,local_order_id,remote_order_id,state,creator,order_data,expires_at,peer_version)
    VALUES($1,'destination',$2,$3,$4,$5,$6,$7,$8,$9,$10) RETURNING *`,[data.transferId,this.peer,this.tenant,data.targetOrderId,data.sourceOrderId,state,data.creator,data.order,expires,data.version])).rows[0];
   await this.adapter.arrive(ctx,row);await this.project(ctx,row);return this.snapshot(row);
  }
  let row=await this.row(ctx,required(data.transferId,'transferId'));
  if(kind==='claim'){
   if(row.local_role!=='origin')fail(403,'TRANSFER_ORIGIN_ONLY','Wrong transfer authority');
   if(row.state==='accepting'&&row.order_data._acceptIntent===data.intentId)return this.snapshot(row);
   if(!['pending','transferring'].includes(row.state)||new Date(row.expires_at).getTime()<=this.now())fail(409,'TRANSFER_UNAVAILABLE','The origin order is cancelled, expired, or already claimed');
   if(!data.driver?.id||!data.intentId)fail(400,'TRANSFER_INVALID','Missing driver claim');
   row=await this.change(ctx,row,'accepting',{driver:data.driver,order_data:{...row.order_data,_acceptIntent:data.intentId}});
   return this.snapshot(row);
  }
  if(kind==='decision'){
   if(row.local_role!=='origin')fail(403,'TRANSFER_ORIGIN_ONLY','Wrong transfer authority');
   if(row.order_data._acceptIntent!==data.intentId){
    if(!data.committed)return this.snapshot(row); // no reservation, or another driver's reservation: never alter it
    fail(409,'TRANSFER_INTENT_MISMATCH','Wrong acceptance intent');
   }
   if(data.committed){
    if(row.state==='accepting'&&!data.awaitingReveal)row=await this.change(ctx,row,'accepted');
   }else if(row.state==='accepting'){
    // Only the destination's durable ABORT decision can release a reservation.
    row=await this.change(ctx,row,new Date(row.expires_at).getTime()<=this.now()?'expired':'pending',{driver:null,order_data:{...row.order_data,_acceptIntent:''}});
   }
   await this.enqueue(ctx,row,'snapshot',this.snapshot(row));return this.snapshot(row);
  }
  if(kind==='progress'){
   if(row.local_role!=='origin'||!['accepted','in_progress','completed','cancelled'].includes(data.status)||row.order_data._acceptIntent!==data.intentId)fail(409,'TRANSFER_PROGRESS_DENIED','Invalid trip progress');
   if(Number(data.targetSequence)<=Number(row.target_sequence))return this.snapshot(row);
   if(terminal(row.state))return this.snapshot(row);
   if(!['accepting','accepted','in_progress'].includes(row.state))fail(409,'TRANSFER_PROGRESS_DENIED','Transfer has no accepted driver');
   if(row.state==='in_progress'&&data.status==='accepted')return this.snapshot(row);
   const patch={target_sequence:Number(data.targetSequence),order_data:{...row.order_data,_rideStage:nextRideStage(row.order_data._rideStage||'',data.details?.rideStage||'',data.status)}};
   if(data.status==='completed'){
    const cost=Number(data.details?.cost);
    if(!Number.isSafeInteger(cost)||cost<0||cost>2000000000)fail(400,'TRANSFER_INVALID','Invalid completed fare projection');
    const receipt=data.details?.receipt;
    if(receipt&&(typeof receipt!=='object'||Array.isArray(receipt)||receipt.cost!==cost||JSON.stringify(receipt).length>600000))fail(400,'TRANSFER_INVALID','Invalid completed receipt projection');
    patch.order_data={...patch.order_data,_completion:{cost,...(receipt?{receipt}:{})}};
   }
   row=await this.change(ctx,row,data.status,patch);
   if(data.status==='completed'&&this.adapter?.completedOrigin)await this.adapter.completedOrigin(ctx,row);
   await this.enqueue(ctx,row,'snapshot',this.snapshot(row));return this.snapshot(row);
  }
  if(kind==='snapshot'){
   if(row.local_role!=='destination')fail(403,'TRANSFER_PEER_DENIED','Only the origin can project source status');
   if(Number(data.version)<=Number(row.peer_version))return this.snapshot(row);
   if(!['pending','accepting','accepted','in_progress','completed','cancelled','expired'].includes(data.status))fail(400,'TRANSFER_INVALID','Invalid source status');
   // Never undo a locally committed acceptance on a delayed pre-accept snapshot.
   if(['accepted','in_progress','completed'].includes(row.state)&&['pending','accepting','expired','cancelled'].includes(data.status))return this.snapshot(row);
   if(terminal(row.state)||(row.state==='in_progress'&&data.status==='accepted'))return this.snapshot(row);
   row=(await ctx.client.query('UPDATE federation_transfer SET peer_version=$2,state=$3,order_data=$4,updated_at=now() WHERE id=$1 RETURNING *',[row.id,data.version,data.status,{...row.order_data,_rideStage:nextRideStage(row.order_data._rideStage||'',data.rideStage||'',data.status)}])).rows[0];
   await this.project(ctx,row);return this.snapshot(row);
  }
  if(kind==='cancel_settled'){
   if(row.local_role!=='origin'||row.order_data._acceptIntent!==data.intentId)fail(409,'TRANSFER_PROGRESS_DENIED','Invalid cancellation settlement');
   if(row.state==='completed'||row.state==='expired')return this.snapshot(row);
   if(this.adapter?.cancelledOrigin)row=await this.adapter.cancelledOrigin(ctx,row,data.cancelFinance||{});
   else if(row.state!=='cancelled')row=await this.change(ctx,row,'cancelled',{target_sequence:Math.max(Number(row.target_sequence),Number(data.targetSequence)||0),order_data:{...row.order_data,_cancelFinance:data.cancelFinance||{}}});
   return this.snapshot(row);
  }
  if(kind==='chat')return this.adapter.receiveChat(ctx,row,data);
  fail(400,'TRANSFER_UNKNOWN_MESSAGE','Unknown federation message');
 }
 async accept(actor,body,invoke){
  const orderId=required(body.orderId,'orderId'),found=await this.byOrder(orderId);if(!found||found.local_role!=='destination')return null;
  if(['accepting','accepted','in_progress','completed'].includes(found.state)&&found.driver?.id===actor.userId)return {orderId,status:found.state==='accepting'?'claimed':found.state,duplicate:true};
  // Bind the client operation to this order, but use a NEW durable intent after
  // a failed attempt. Reusing an aborted claim's cached RPC response is unsafe;
  // reusing a client operation after an audio/GPS lock is a legitimate retry.
  const op=required(body.operationKey||'accept:'+found.id+':'+actor.userId,'operationKey',256);
  await this.transaction(async ctx=>{
   await ctx.client.query('INSERT INTO federation_operation(actor_id,operation_key,order_id,transfer_id) VALUES($1,$2,$3,$4) ON CONFLICT DO NOTHING',
    [actor.$id||actor.userId,op,orderId,found.id]);
   const binding=(await ctx.client.query('SELECT * FROM federation_operation WHERE actor_id=$1 AND operation_key=$2',[actor.$id||actor.userId,op])).rows[0];
   if(binding.order_id!==orderId||binding.transfer_id!==found.id)fail(409,'OPERATION_CONFLICT','Acceptance operation belongs to another order');
  });
  const intentId=crypto.randomBytes(16).toString('hex');
  await this.pool.query(`INSERT INTO federation_accept_intent(id,transfer_id,driver_id,request_hash,state)
   VALUES($1,$2,$3,$4,'pending') ON CONFLICT(id) DO NOTHING`,[intentId,found.id,actor.userId,hash({orderId,driver:actor.userId})]);
  try{
   return await this.transaction(async ctx=>{
    const intent=(await ctx.client.query('SELECT * FROM federation_accept_intent WHERE id=$1 FOR UPDATE',[intentId])).rows[0];
    let row=await this.row(ctx,found.id);
    if(['accepting','accepted','in_progress','completed'].includes(row.state)&&row.driver?.id===actor.userId)
     return {orderId,status:row.state==='accepting'?'claimed':row.state,duplicate:true};
    if(intent.state==='committed')return {orderId,status:'accepted',duplicate:true};
    if(intent.state==='aborted')fail(409,'TRANSFER_ACCEPT_ABORTED','This claim was safely aborted. Refresh this order.');
    if(!['pending','accepting'].includes(row.state)||new Date(row.expires_at).getTime()<=this.now())fail(409,'TRANSFER_UNAVAILABLE','Transfer is no longer available');
    // Native handler still decides vehicle/GPS/offer/wallet eligibility and the
    // local single winner. Its writes are not committed before origin approval.
    ctx.federationAccept=intentId;
    const response=await invoke(ctx);
    if(response.status>=400||response.body?.ok!==true)fail(response.status||409,response.body?.code||'ACCEPT_FAILED',response.body?.message||'Order acceptance failed');
    const driver={...identity(actor),carNo:String(response.body.result?.carNo||''),name:String(response.body.result?.acceptedByName||actor.name||actor.userId)};
    await this.send({id:'claim-'+intentId,kind:'claim',data:{transferId:row.id,intentId,driver}});
    const awaitingReveal=String(response.body.result?.status||'').toLowerCase()==='claimed';
    row=await this.change(ctx,row,awaitingReveal?'accepting':'accepted',{driver,order_data:{...row.order_data,_acceptIntent:intentId}});
    await ctx.client.query("UPDATE federation_accept_intent SET state='committed',updated_at=now() WHERE id=$1",[intentId]);
    await this.enqueue(ctx,row,'decision',{transferId:row.id,intentId,committed:true,awaitingReveal});
    if(this.adapter.afterAccept)await this.adapter.afterAccept(ctx,row);
    return response.body.result;
   });
  }catch(error){
   // Native TX has ended. Resolve durable intent under its lock, so an active
   // retry cannot be mistaken for an abort. Even ambiguous RPC timeouts are safe.
   await this.transaction(async ctx=>{
    const intent=(await ctx.client.query('SELECT * FROM federation_accept_intent WHERE id=$1 FOR UPDATE',[intentId])).rows[0];
    if(intent.state!=='pending')return;
    await ctx.client.query("UPDATE federation_accept_intent SET state='aborted',updated_at=now() WHERE id=$1",[intentId]);
    const row=await this.row(ctx,found.id);
    await this.enqueue(ctx,row,'decision',{transferId:row.id,intentId,committed:false});
   });
   throw error;
  }
 }
 async progress(ctx,row,status,details={cost:0}){
  status=status||row.state;
  if(row.local_role!=='destination'||!row.driver||!['accepted','in_progress','completed','cancelled'].includes(status))return;
  if(terminal(row.state)){if(status===row.state)return;fail(409,'TRANSFER_TERMINAL','Transfer is already terminal');}
  const stage=nextRideStage(row.order_data._rideStage||'',details.rideStage||'',status);
  if(status===row.state&&stage===(row.order_data._rideStage||''))return;
  const patch={target_sequence:Number(row.target_sequence)+1,order_data:{...row.order_data,_rideStage:stage}};
  if(status==='completed')patch.order_data={...patch.order_data,_completion:{cost:Number(details.cost)||0,...(details.receipt?{receipt:details.receipt}:{})}};
  row=await this.change(ctx,row,status,patch);
  if(status==='completed'&&this.adapter?.completedDestination)await this.adapter.completedDestination(ctx,row);
  await this.enqueue(ctx,row,'progress',{transferId:row.id,intentId:row.order_data._acceptIntent,status,targetSequence:Number(row.target_sequence),details:{cost:Number(details.cost)||0,rideStage:stage,...(details.receipt?{receipt:details.receipt}:{})}});
 }
 async pump(){
  const item=(await this.pool.query(`UPDATE federation_outbox SET lease_until=now()+interval '30 seconds' WHERE sequence=(
   SELECT o.sequence FROM federation_outbox o WHERE o.delivered_at IS NULL AND o.run_at<=now()
   AND (o.lease_until IS NULL OR o.lease_until<now()) AND NOT EXISTS(
    SELECT 1 FROM federation_outbox p WHERE p.transfer_id=o.transfer_id AND p.sequence<o.sequence AND p.delivered_at IS NULL)
   ORDER BY o.sequence FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *`)).rows[0];
  if(!item)return false;
  try{
   const reply=await this.send({id:item.id,kind:item.kind,data:item.data});
   await this.transaction(async ctx=>{
    await ctx.client.query('UPDATE federation_outbox SET delivered_at=now(),lease_until=NULL,last_error=NULL WHERE sequence=$1',[item.sequence]);
    if(item.kind==='offer'){
     let row=await this.row(ctx,item.transfer_id);
     if(row.state==='transferring'){row=await this.change(ctx,row,'pending');await this.enqueue(ctx,row,'snapshot',this.snapshot(row));}
    }
   });
  }catch(error){
   // Persist only a public code, never URLs, tokens, chat text or driver details.
   const code=String(error.publicCode||'PEER_UNAVAILABLE').slice(0,80);
   await this.pool.query(`UPDATE federation_outbox SET attempts=attempts+1,lease_until=NULL,last_error=$2,
    run_at=now()+LEAST(30,power(2,LEAST(attempts,5))) * interval '1 second' WHERE sequence=$1`,[item.sequence,code]);
  }
  return true;
 }
 async maintain(){
  await this.transaction(async ctx=>{
   const expired=await ctx.client.query(`SELECT * FROM federation_transfer WHERE local_role='origin' AND state IN ('transferring','pending')
    AND expires_at<=now() ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 30`);
   for(let row of expired.rows){row=await this.change(ctx,row,'expired');await this.enqueue(ctx,row,'snapshot',this.snapshot(row));}
   // A dead process rolls back the native transaction, releasing its intent row
   // lock. Never resolve a still-running attempt; SKIP LOCKED fences that case.
   const stale=await ctx.client.query(`SELECT * FROM federation_accept_intent WHERE state='pending' AND created_at<now()-interval '45 seconds'
    ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 30`);
   for(const intent of stale.rows){
    await ctx.client.query("UPDATE federation_accept_intent SET state='aborted',updated_at=now() WHERE id=$1",[intent.id]);
    const row=await this.row(ctx,intent.transfer_id);await this.enqueue(ctx,row,'decision',{transferId:row.id,intentId:intent.id,committed:false});
   }
   await ctx.client.query('DELETE FROM federation_nonce WHERE expires_at<now()');
  });
 }
}
