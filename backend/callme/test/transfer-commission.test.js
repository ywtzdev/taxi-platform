import test from 'node:test';import assert from 'node:assert/strict';
import {commissionTerms,termsOf,fareKsOf,totals} from '../src/federation/commission.js';
import {Federation} from '../src/federation/engine.js';
const driver={role:'Driver'},admin={role:'Admin'};
test('Call Me driver presets: accepter pays full preset, transferred fare carries full preset, creator credited the preset',()=>{
 for(const fee of [500,1000,1500]){const t=commissionTerms('callme',{serviceFee:fee,customServiceFee:0,isAdminOrder:false,visibleOrderId:'App-M001'},driver);
  assert.deepEqual(t,{v:1,kind:'DRIVER',amountKs:fee,fareKs:fee,creatorCreditKs:fee,originDisplay:'App-M001'});}
});
test('Mingalarpar driver presets: fare includes the full preset, credit goes to the creator',()=>{
 for(const fee of [1000,2000]){const t=commissionTerms('mingalarpar',{serviceFee:fee,customServiceFee:0},driver);
  assert.equal(t.amountKs,fee);assert.equal(t.fareKs,fee);assert.equal(t.creatorCreditKs,fee);}
 assert.equal(commissionTerms('mingalarpar',{serviceFee:1500},driver).creatorCreditKs,0); // not a preset: company keeps it
});
test('staff orders carry the origin Admin Commission, never a wallet credit',()=>{
 const t=commissionTerms('callme',{isAdminOrder:true,adminOrderCommission:2000,serviceFee:1000},admin);
 assert.deepEqual([t.kind,t.amountKs,t.fareKs,t.creatorCreditKs],['ADMIN',2000,2000,0]);
 assert.equal(commissionTerms('mingalarpar',{adminOrderCommission:1500},admin).kind,'ADMIN'); // role decides when the flag is missing
});
test('custom commission stays fare-only like inside one company',()=>{
 const t=commissionTerms('callme',{serviceFee:1000,customServiceFee:3000},driver);
 assert.deepEqual([t.kind,t.amountKs,t.fareKs],['CUSTOM',0,3000]);
});
test('received terms are validated; old transfers without terms keep fare 0',()=>{
 assert.equal(termsOf({order_data:{}}),null);assert.equal(fareKsOf({order_data:{}}),0);
 assert.equal(termsOf({order_data:{_commission:{v:1,kind:'DRIVER',amountKs:500,fareKs:0,creatorCreditKs:900}}}),null);
 assert.equal(termsOf({order_data:{_commission:{v:1,kind:'HACK',amountKs:5}}}),null);
 assert.equal(fareKsOf({order_data:{_commission:{v:1,kind:'DRIVER',amountKs:1000,fareKs:500,creatorCreditKs:1000}}}),500);
});
test('netting keeps both originals and the net',()=>{
 assert.deepEqual(totals([{payer:'mingalarpar',amount_ks:100000},{payer:'callme',amountKs:30000}]),{callmeOwes:30000,mingalarparOwes:100000,netPayer:'mingalarpar',netAmount:70000});
 assert.deepEqual(totals([{payer:'callme',amountKs:5000},{payer:'mingalarpar',amountKs:5000}]),{callmeOwes:5000,mingalarparOwes:5000,netPayer:'',netAmount:0});
});
test('engine books commission on local completion (destination) and on completed progress (origin)',async()=>{
 const calls=[];
 const adapter={completedDestination:async(_c,r)=>calls.push(['dest',r.state]),completedOrigin:async(_c,r)=>calls.push(['origin',r.state])};
 const dest=new Federation({tenant:'mingalarpar',peer:'callme',adapter});
 let row={id:'fed',local_role:'destination',state:'in_progress',version:1,target_sequence:0,order_data:{_acceptIntent:'i'},driver:{id:'d1'},creator:{id:'c1'}};
 dest.change=async(_c,r,state,patch)=>row={...r,state,...patch};dest.enqueue=async()=>{};
 await dest.progress({},row,'completed',{cost:9000});assert.deepEqual(calls.at(-1),['dest','completed']);
 const origin=new Federation({tenant:'callme',peer:'mingalarpar',adapter});
 let o={id:'fed',local_role:'origin',state:'in_progress',version:1,target_sequence:0,order_data:{_acceptIntent:'i'},driver:{id:'d1'},creator:{id:'c1'}};
 origin.row=async()=>o;origin.change=async(_c,r,state,patch)=>o={...r,state,...patch};origin.enqueue=async()=>{};
 await origin.apply({},'progress',{transferId:'fed',intentId:'i',status:'completed',targetSequence:1,details:{cost:9000}});
 assert.deepEqual(calls.at(-1),['origin','completed']);
 await origin.apply({},'progress',{transferId:'fed',intentId:'i',status:'completed',targetSequence:2,details:{cost:9000}}); // terminal replay
 assert.equal(calls.length,2);
});
