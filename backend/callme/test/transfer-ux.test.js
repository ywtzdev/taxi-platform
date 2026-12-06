import test from 'node:test';import assert from 'node:assert/strict';
import {nextRideStage} from '../src/federation/stage.js';
import {Federation} from '../src/federation/engine.js';
import {trackingTarget,coordinateFromLink,createTrackingRoutes,selfHostedTrackingBody,decorateSelfHostedTracking} from '../src/geo/tracking.js';
const order=()=>({$id:'qa',status:'accepted',creatorId:'c1',createdBy:'09901',dropoffMapLink:'https://maps.google.com/?q=16.81,96.16'});
const result=()=>({orderId:'qa',rideStage:'approaching',pickup:{lat:16.8,lng:96.15},driver:{lat:16.79,lng:96.14},driverLocationState:'fresh'});
test('stage metadata advances monotonically without changing assignment rules',()=>{
 assert.equal(nextRideStage('','arrived','accepted'),'arrived');assert.equal(nextRideStage('arrived','','in_progress'),'started');
 assert.equal(nextRideStage('departed','arrived','in_progress'),'departed');assert.throws(()=>nextRideStage('','fabricated','accepted'));
});
test('same-state arrival/departure is durable and duplicate stage updates do not enqueue again',async()=>{
 const engine=new Federation({tenant:'mingalarpar',peer:'callme'}),messages=[];
 let row={id:'fed',local_role:'destination',origin:'callme',destination:'mingalarpar',local_order_id:'qa',remote_order_id:'origin',state:'accepted',version:1,target_sequence:0,order_data:{_acceptIntent:'intent'},driver:{id:'d1'},creator:{id:'c1'},expires_at:new Date(Date.now()+60000)};
 engine.change=async(_ctx,r,status,patch)=>row={...r,state:status,...patch,version:r.version+1};engine.enqueue=async(_ctx,_row,kind,data)=>messages.push({kind,data});
 await engine.progress({},row,'accepted',{rideStage:'arrived'});assert.equal(row.state,'accepted');assert.equal(row.order_data._rideStage,'arrived');
 await engine.progress({},row,'in_progress',{rideStage:'started'});await engine.progress({},row,'',{rideStage:'departed'});
 const n=messages.length;await engine.progress({},row,'in_progress',{rideStage:'arrived'});assert.equal(messages.length,n);assert.equal(row.order_data._rideStage,'departed');
 await engine.progress({},row,'completed',{cost:12000,receipt:{cost:12000}});assert.equal(row.order_data._completion.cost,12000);assert.equal(messages.at(-1).data.details.rideStage,'departed');
});
test('origin validates progress intent/sequence and projects stage in its snapshot',async()=>{
 const engine=new Federation({tenant:'callme',peer:'mingalarpar'});let row={id:'fed',local_role:'origin',state:'accepted',version:1,target_sequence:0,order_data:{_acceptIntent:'intent'},creator:{id:'c1'},driver:{id:'d1'},expires_at:new Date(Date.now()+60000)};
 engine.row=async()=>row;engine.change=async(_ctx,r,status,patch)=>row={...r,state:status,...patch,version:r.version+1};engine.enqueue=async()=>{};
 const data={transferId:'fed',intentId:'intent',status:'accepted',targetSequence:1,details:{rideStage:'arrived'}};
 await engine.apply({},'progress',data);assert.equal(engine.snapshot(row).rideStage,'arrived');const version=row.version;
 await engine.apply({},'progress',data);assert.equal(row.version,version);
 await assert.rejects(()=>engine.apply({},'progress',{...data,intentId:'wrong',targetSequence:2}),e=>e.publicCode==='TRANSFER_PROGRESS_DENIED');
});
test('tracking switches to destination on START before the distance threshold and closes terminal rides',()=>{
 assert.equal(trackingTarget(order(),result()).target,'pickup');assert.equal(trackingTarget({...order(),status:'in_progress'},result()).target,'destination');
 assert.equal(trackingTarget({...order(),status:'completed'},result()),null);assert.equal(trackingTarget({...order(),status:'in_progress',dropoffMapLink:''},result()),null);
 assert.deepEqual(coordinateFromLink('https://maps.google.com/?q=16.81%2C96.16'),{lat:16.81,lng:96.16});assert.equal(coordinateFromLink('https://maps.google.com/?q=100,200'),null);
});
test('self-hosted-only routing never calls a hosted fallback when disabled or GPS is stale',async()=>{
 let calls=0;const fetchRoad=async()=>{calls++;throw Error('Must not call')};
 const disabled=createTrackingRoutes({enabled:()=>false,fetchRoad});assert.equal((await disabled.route({actor:{userId:'c1'},order:order(),result:result()})).reason,'SELF_HOSTED_ONLY');
 const enabled=createTrackingRoutes({enabled:()=>true,tenant:()=> 'callme',fetchRoad});await enabled.route({actor:{userId:'c1'},order:order(),result:{...result(),driverLocationState:'stale'}});assert.equal(calls,0);
});
test('route cache coalesces concurrent polls, separates target/owner, and refreshes after movement',async()=>{
 let calls=0;const fetchRoad=async()=>{calls++;await new Promise(r=>setTimeout(r,5));return {available:true,provider:'self-hosted-ors',encodedPolyline:'fixture'}};
 const routes=createTrackingRoutes({enabled:()=>true,tenant:()=> 'callme',fetchRoad});const input={actor:{userId:'c1'},order:order(),result:result()};
 await Promise.all([routes.route(input),routes.route(input)]);await routes.route(input);assert.equal(calls,1);
 await routes.route({...input,order:{...order(),status:'in_progress'}});assert.equal(calls,2);
 await routes.route({...input,actor:{userId:'c2'}});assert.equal(calls,3);
 await routes.route({...input,result:{...result(),driver:{lat:16.795,lng:96.14}}});assert.equal(calls,4);
});
test('unexpected provider data cannot be advertised as a self-hosted road route',async()=>{
 const routes=createTrackingRoutes({enabled:()=>true,tenant:()=> 'callme',fetchRoad:async()=>({available:true,provider:'hosted-google'})});
 assert.equal((await routes.route({actor:{userId:'c1'},order:order(),result:result()})).available,false);
});
test('tracking decorator denies foreign ownership and respects no-route polls',async()=>{
 const body={action:'CUSTOMER_DRIVER_TRACKING',orderId:'qa',routeProvider:'self-hosted-only',includeRoute:false},id='callmetaxi-v39-business-ops-v1';
 assert.equal(selfHostedTrackingBody(id,body),true);assert.equal(selfHostedTrackingBody('other',body),false);
 const legacy=()=>({actorFromSession:async()=>({userId:'foreign',phone:'09999'})});const runNative=fn=>fn({api:{get:async()=>order()}});
 const response={status:200,body:{ok:true,result:{...result(),route:{available:true,provider:'old'}}}};
 await decorateSelfHostedTracking(id,body,response,{legacy,runNative});assert.equal(response.body.result.route,null);assert.equal(response.body.result.routeTarget,'');
});

import {orderSystemEvent} from '../src/native/order-events.js';
test('transferred lifecycle notices validate assigned driver/state, use canonical text and deduplicate',async()=>{
 const actor={userId:'d1',phone:'09901'};let row={status:'accepted',acceptedById:'d1',acceptedBy:'09901',transferId:'fed',transferDirection:'in',visibleOrderId:'App-M001'},writes=[],exists=false;
 const ctx={client:{query:async(sql)=>{
  if(sql.includes('FROM app."RideOrder"'))return {rowCount:1,rows:[{$id:'qa'}]};
  if(sql.includes('FROM app."ActiveDriverLocation"'))return {rowCount:0,rows:[]};
  if(sql.includes('FROM app."ChatMessage"'))return {rowCount:exists?1:0,rows:[]};
  return {rowCount:0,rows:[]};
 }},em:{get:async()=>row,create:async(_c,_id,data)=>{writes.push(data);exists=true;}}};
 await assert.rejects(()=>orderSystemEvent(ctx,{...actor,userId:'foreign'},{orderId:'qa',event:'arrived'}),e=>e.publicCode==='ORDER_EVENT_ACTOR_DENIED');
 await assert.rejects(()=>orderSystemEvent(ctx,actor,{orderId:'qa',event:'departed_50m'}),e=>e.publicCode==='ORDER_EVENT_STATE_INVALID');
 await orderSystemEvent(ctx,actor,{orderId:'qa',event:'arrived',text:'forged',senderId:'foreign'});assert.equal(writes.length,1);assert.equal(writes[0].senderId,'system');assert.equal(writes[0].type,'driver_arrived');assert.ok(!writes[0].text.includes('forged'));
 assert.equal((await orderSystemEvent(ctx,actor,{orderId:'qa',event:'arrived'})).duplicate,true);assert.equal(writes.length,1);
 row={...row,transferId:''};await assert.rejects(()=>orderSystemEvent(ctx,actor,{orderId:'qa',event:'arrived'}),e=>e.publicCode==='TRANSFER_EVENT_ONLY');
});
