import test from 'node:test';import assert from 'node:assert/strict';
import {chooseCandidate,vehicleEligible,openCustomer,validateCustomerCommand,offerWindow} from '../src/customer/dispatch.js';
const now=1700000000000,order={customerPortalOrder:true,dispatchRevision:1,status:'pending',requestedVehicleClass:'EV_FIELDER',dispatchCenterLat:16.8,dispatchCenterLng:96.15,creatorId:'customer',createdBy:'09900'};
const users=[{userId:'far',phone:'09901',role:'Driver',vehicleClass:'EV'},{userId:'near',phone:'09902',role:'Driver',vehicleClass:'FIELDER'},{userId:'other',phone:'09903',role:'Driver',vehicleClass:'OTHERS'}];
const gps=users.map((u,i)=>({phone:u.phone,role:'Driver',lat:16.8,lng:96.15+[0.02,0.001,0.0001][i],lastUpdated:now}));
test('Customer receives nearest eligible driver, then next unoffered driver',()=>{
 assert.equal(chooseCandidate(order,users,gps,[],[],now).userId,'near');
 assert.equal(chooseCandidate(order,users,gps,[{userId:'near',wave:'D1S',status:'EXPIRED'}],[],now).userId,'far');
 assert.equal(chooseCandidate({...order,requestedVehicleClass:'OTHERS'},users,gps,[],[],now).userId,'other');
});
test('Mingalarpar existing EV/Fielder and Others groups are preserved',()=>{
 for(const req of ['EV','FIELDER','EV_FIELDER']){assert.ok(vehicleEligible(req,'EV'));assert.ok(vehicleEligible(req,'FIELDER'));assert.equal(vehicleEligible(req,'OTHERS'),false);}
 for(const cls of ['EV','FIELDER','OTHERS'])assert.ok(vehicleEligible('OTHERS',cls));assert.equal(vehicleEligible('UNKNOWN','EV'),false);
});
test('ban/offline/stale GPS/busy/excluded/creator filters prevent ghost offers',()=>{
 assert.equal(chooseCandidate(order,users.map(u=>({...u,bannedUntil:now+1})),gps,[],[],now),null);
 assert.equal(chooseCandidate(order,users,gps.map(p=>({...p,role:'Offline'})),[],[],now),null);
 assert.equal(chooseCandidate(order,users,gps.map(p=>({...p,lastUpdated:now-120001})),[],[],now),null);
 assert.equal(chooseCandidate(order,users,gps,[],users.map(u=>({acceptedById:u.userId})),now),null);
 assert.equal(chooseCandidate({...order,excludedDriverIds:['near','far','other']},users,gps,[],[],now),null);
 assert.equal(openCustomer({...order,status:'accepted'}),false);assert.equal(openCustomer({...order,dispatchHasClaim:true}),false);
});
test('start-only Customer bookings require real text or voice and explicit vehicle choice',async()=>{
 const actor={role:'Customer'},base={action:'CREATE_ORDER',orderData:{requestedVehicleClass:'EV_FIELDER'}};
 await assert.rejects(()=>validateCustomerCommand({},actor,base),e=>e.publicCode==='CUSTOMER_BOOKING_DETAILS_REQUIRED');
 await validateCustomerCommand({},actor,{...base,orderData:{...base.orderData,customerNote:'Gate 2'}});
 await validateCustomerCommand({},actor,{...base,orderData:{...base.orderData,audioBase64:'owned-media'}});
 await validateCustomerCommand({},actor,{...base,orderData:{...base.orderData,dropoffLat:16.81,dropoffLng:96.16}});
 await assert.rejects(()=>validateCustomerCommand({},actor,{...base,orderData:{customerNote:'Gate 2'}}),e=>e.publicCode==='VEHICLE_CLASS_REQUIRED');
});

test('ten-second acceptance window follows the full voice-plus-three-second gate',()=>{
 assert.deepEqual(offerWindow({},10,1000),{acceptNotBefore:4000,expiresAt:14000,audioDurationMs:0});
 const voice=offerWindow({audioBase64:'owned-audio',audioDurationMs:5000},10,1000);assert.equal(voice.acceptNotBefore,9000);assert.equal(voice.expiresAt-voice.acceptNotBefore,10000);
 const legacy=offerWindow({audioBase64:'legacy-audio',audioDurationMs:0},10,1000);assert.equal(legacy.audioDurationMs,15000);assert.ok(legacy.expiresAt>legacy.acceptNotBefore);
});

import {CUSTOMER_DEMAND_HANDLERS} from '../src/native/customer-demand.js';
test('Demand authorization requires both the assigned driver ID and phone to match',async()=>{
 const ctx={client:{query:async()=>({rows:[{customerPortalOrder:true,isDongOrder:true,status:'in_progress',acceptedById:'d1',acceptedBy:'09901'}]})},em:{update:async()=>{throw Error('Must not mutate')}}};
 for(const actor of [{userId:'d1',phone:'other'},{userId:'other',phone:'09901'}])await assert.rejects(()=>CUSTOMER_DEMAND_HANDLERS.CUSTOMER_DEMAND_UPDATE(ctx,actor,{orderId:'order',demandFare:1000}),e=>e.publicCode==='NOT_ORDER_DRIVER');
});
