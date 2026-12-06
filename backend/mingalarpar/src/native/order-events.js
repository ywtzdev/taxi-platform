// System messages are server-owned facts, never caller-provided text or identities.
import crypto from 'node:crypto';
import {isVerifiedSettledTrip} from '../settlement-policy.js';
const text=v=>String(v??'').trim();
const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
const eventId=(orderId,event)=>'sys_'+crypto.createHash('sha256').update(`${orderId}|${event}`).digest('hex').slice(0,28);
async function createOnce(ctx,orderId,event,data) {
  const id=eventId(orderId,event);
  await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['system-event:'+id]);
  if((await ctx.client.query('SELECT 1 FROM app."ChatMessage" WHERE "$id"=$1',[id])).rowCount)return {messageId:id,duplicate:true};
  await ctx.em.create('ChatMessage',id,{customId:`system:${event}:${orderId}`,senderId:'system',senderName:'System',senderRole:'System',
    imageBase64:'',audioBase64:'',isRead:false,timestamp:Date.now(),...data});
  return {messageId:id,duplicate:false};
}
// The driver's own acceptance fix (the same pair ACCEPT_ORDER carries) is preferred: the presence row can be
// minutes old when the app was in the background, and then a transferred order's message had no location link.
function fixLocation(fix) {
  const lat=Number(fix?.lat),lng=Number(fix?.lng);
  if(fix?.lat==null||fix?.lng==null||!Number.isFinite(lat)||!Number.isFinite(lng)||Math.abs(lat)>90||Math.abs(lng)>180||(lat===0&&lng===0))return '';
  return `\nhttps://maps.google.com/?q=${lat.toFixed(6)},${lng.toFixed(6)}`;
}
async function presenceLocation(ctx,phone) {
  const rows=await ctx.client.query(`SELECT lat,lng,"lastUpdated" FROM app."ActiveDriverLocation" WHERE phone=$1 ORDER BY "lastUpdated" DESC LIMIT 1`,[phone]);
  const r=rows.rows[0],lat=Number(r?.lat),lng=Number(r?.lng),age=Date.now()-Number(r?.lastUpdated);
  if(!r||!Number.isFinite(lat)||!Number.isFinite(lng)||lat< -90||lat>90||lng< -180||lng>180||age< -1000||age>120000)return '';
  return `\nhttps://maps.google.com/?q=${lat},${lng}`;
}
export async function orderSystemEvent(ctx,actor,body) {
  const orderId=text(body.orderId),event=text(body.event);
  if(!orderId||orderId.length>128||!['accepted','arrived','departed_50m','completed','customer_contacting','contact_required'].includes(event))
    fail(400,'ORDER_EVENT_INVALID','Invalid order event');
  const orderRows=await ctx.client.query('SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE',[orderId]);
  const settledManual=async()=>{
    const rows=await ctx.client.query('SELECT "$id" FROM app."TripRecord" WHERE "customId"=$1 AND "driverId"=$2',[orderId,actor.userId]);
    if(rows.rowCount!==1)return null;
    const trip=await ctx.em.get('TripRecord',rows.rows[0].$id);
    return trip.isManualTrip===true&&text(trip.driverPhone)===text(actor.phone)&&isVerifiedSettledTrip(trip,actor.userId)?trip:null;
  };
  if(!orderRows.rowCount) {
    // Manual cleanup deliberately removes RideOrder after durable settlement.
    // Its already-published completion remains retryable by that proven driver.
    if(event==='completed'&&await settledManual()) {
      const id=eventId(orderId,'completed');
      if((await ctx.client.query('SELECT 1 FROM app."ChatMessage" WHERE "$id"=$1',[id])).rowCount)return {messageId:id,duplicate:true};
    }
    fail(404,'ORDER_NOT_FOUND','Order not found');
  }
  const order=await ctx.em.get('RideOrder',orderId),status=text(order.status).toLowerCase();
  if(text(order.acceptedById)!==text(actor.userId)||text(order.acceptedBy)!==text(actor.phone))
    fail(403,'ORDER_EVENT_ACTOR_DENIED','Only the assigned driver may publish this event');
  const active=['accepted','assigned','in_progress','completed'];
  if(order.iceOrder===true||!active.includes(status))fail(409,'ORDER_EVENT_STATE_INVALID','Order state does not allow this event');
  if(['arrived','customer_contacting','contact_required'].includes(event)&&!['accepted','assigned'].includes(status))
    fail(409,'ORDER_EVENT_STATE_INVALID','This event requires an accepted order');
  if(event==='departed_50m'&&!['in_progress','completed'].includes(status))fail(409,'ORDER_EVENT_STATE_INVALID','Trip has not started');
  let completedFare=Number(order.cost||0);
  if(event==='completed'&&status!=='completed') {
    const trip=order.isManualTrip===true?await settledManual():null;
    if(!trip)fail(409,'ORDER_EVENT_STATE_INVALID','Trip has not completed');
    completedFare=Number(trip.cost);
  }
  let dedup=event;
  if(event==='contact_required') {
    const contacted=await ctx.client.query(`SELECT 1 FROM app."ChatMessage" WHERE "chatCategory"='private_messages' AND "channelId"=$1
      AND type='customer_contacting' LIMIT 1`,[orderId]);
    if(contacted.rowCount)return {suppressed:true,reason:'already_contacting'};
    const accepted=await ctx.client.query('SELECT timestamp FROM app."ChatMessage" WHERE "$id"=$1',[eventId(orderId,'accepted')]);
    if(!accepted.rowCount||Date.now()-Number(accepted.rows[0].timestamp)<15000)return {suppressed:true,reason:'countdown_pending'};
    dedup=`customer_contact_required_warning_v3_${Math.floor(Date.now()/15000)}`;
  }
  const display=text(order.orderDisplayIdV2||order.visibleOrderId||orderId);
  const texts={accepted:`Order ID ${display} ကို user ID ${actor.userId} က လက်ခံလိုက်ပါပြီ`,arrived:'ရောက်ရှိစောင့်ဆိုင်းနေပါသည်။',
    departed_50m:'စတင်ထွက်ခွာပါပြီ။',completed:`ခရီးစဉ်ပြီးဆုံးပါပြီ၊ ကျသင့်ငွေ ${completedFare} Ks။`,
    customer_contacting:'Customer နှင့် ချိတ်ဆက်နေပါသည်။',contact_required:'Warning!!\nCustomer နဲ့ ချိတ်ဆက်ပေးရန်လိုအပ်ပါသည်'};
  const types={accepted:'order_accepted',arrived:'driver_arrived',departed_50m:'trip_departed',completed:'trip_completed',
    customer_contacting:'customer_contacting',contact_required:'customer_contact_required_warning'};
  const content=texts[event]+(['accepted','arrived','completed'].includes(event)
    ?(event==='accepted'&&fixLocation({lat:body.acceptanceLat,lng:body.acceptanceLng}))||await presenceLocation(ctx,actor.phone):'');
  return createOnce(ctx,orderId,dedup,{chatCategory:'private_messages',channelId:orderId,senderPhone:actor.phone,text:content,message:content,type:types[event]});
}
// Invoked inside the SAME transaction as canonical order mutations. A process/app death cannot lose the notice.
export async function orderCommandSideEffects(ctx,actor,body,response,functionId) {
  if(!actor||response.status>=400||response.body?.ok===false)return;
  const action=text(body.action).toUpperCase(),orderId=text(body.orderId||body.trip?.id);
  if(!orderId)return;
  const event=({ACCEPT_ORDER:'accepted',START_ORDER:'departed_50m',COMPLETE_ORDER:'completed'})[action]||
    (functionId==='callmetaxi-trip-settlement-v1'&&action==='SETTLE_TRIP'?'completed':null);
  if(event) {
    const order=await ctx.em.get('RideOrder',orderId);
    // Staff lifecycle overrides still speak as the canonical assigned account, not the operator.
    const rows=await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE "userId"=$1 AND phone=$2',[order.acceptedById,order.acceptedBy]);
    if(rows.rowCount===1)await orderSystemEvent(ctx,await ctx.em.get('UserAccount',rows.rows[0].$id),
      {orderId,event,...(action==='ACCEPT_ORDER'?{acceptanceLat:body.acceptanceLat,acceptanceLng:body.acceptanceLng}:{})});
  }
  if(!['SET_ORDER_FREEZE','CANCEL_ORDER','CUSTOMER_CANCEL_ORDER','CUSTOMER_CANCEL_SEARCH'].includes(action))return;
  const order=await ctx.em.get('RideOrder',orderId),freeze=action==='SET_ORDER_FREEZE';
  if(freeze?(order.status!=='frozen'||order.iceOrder!==true):order.status!=='cancelled')return;
  const display=text(order.orderDisplayIdV2||order.visibleOrderId||orderId),name=text(actor.name||actor.userId);
  const content=freeze?`FREEZE_NOTI|${display}|${order.createdBy}`:`CANCEL_NOTI|${display}|${name}|${order.acceptedBy||''}`;
  await createOnce(ctx,orderId,freeze?'freeze_notice':'cancel_notice',{chatCategory:'system_notifications',channelId:'global',senderPhone:'Admin',
    text:content,type:freeze?'silent':'alert'});
  for(const phone of new Set([order.createdBy,order.acceptedBy].filter(Boolean)))await createOnce(ctx,orderId,`${freeze?'freeze':'cancel'}_support_${phone}`,
    {chatCategory:freeze?'system_notifications':'support_chats',channelId:phone,senderPhone:'Admin',type:freeze?'silent':'text',
      text:freeze?content:`❌ အသိပေးချက်: ${display} ကို ${name} မှ ပယ်ဖျက်လိုက်ပါသည်။`});
}
export const ORDER_EVENT_HANDLERS={ORDER_SYSTEM_EVENT:orderSystemEvent};
