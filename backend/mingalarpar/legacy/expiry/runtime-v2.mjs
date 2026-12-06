// MINGALARPAR_UNACCEPTED_APP_AUTOFROZEN_3M_V1 runtime
import crypto from "node:crypto";
import { eligibility, customerGlobalDeadlineMs } from "./expiry.mjs";
export const DB = "mingalarpartaxi";
export const ORDERS = "RideOrder";
export const WORKER_ID = "mingalarpar-order-expiry-v2";

function headers(req) {
  const h=req?.headers||{};
  const key=h["x-appwrite-key"]||h["X-Appwrite-Key"]||process.env.APPWRITE_FUNCTION_API_KEY||"";
  const project=process.env.APPWRITE_FUNCTION_PROJECT_ID||"6a7f28e60013d4b0e62d";
  const endpoint=(process.env.APPWRITE_FUNCTION_API_ENDPOINT||"https://sgp.cloud.appwrite.io/v1").replace(/\/$/,"");
  if (!key) throw new Error("FUNCTION_DYNAMIC_KEY_MISSING");
  return {endpoint, base:{"X-Appwrite-Project":project,"X-Appwrite-Key":key,"X-Appwrite-Response-Format":"1.9.5","Accept":"application/json","Content-Type":"application/json"}};
}
async function api(req, method, path, body, expected=[200]) {
  const {endpoint,base}=headers(req);
  const r=await fetch(endpoint+path,{method,headers:base,body:body===undefined?undefined:JSON.stringify(body)});
  const raw=await r.text(); let data={}; try{data=raw?JSON.parse(raw):{};}catch{data={raw};}
  if(!expected.includes(r.status)){const e=new Error(`HTTP_${r.status}:${path}:${raw.slice(0,500)}`);e.status=r.status;throw e;}
  return data;
}
export async function getOrder(req,id,transactionId="") {
  const q=transactionId?`?transactionId=${encodeURIComponent(transactionId)}`:"";
  return api(req,"GET",`/databases/${DB}/collections/${ORDERS}/documents/${encodeURIComponent(id)}${q}`,undefined,[200]);
}
export async function freezeAtomic(req,id,nowMs=Date.now()) {
  const tx=await api(req,"POST","/databases/transactions",{ttl:60},[201]); const tid=String(tx.$id||"");
  if(!tid) throw new Error("TRANSACTION_ID_MISSING");
  let closed=false;
  try {
    const order=await getOrder(req,id,tid);
    const verdict=eligibility(order,nowMs);
    if(!verdict.eligible){
      await api(req,"PATCH",`/databases/transactions/${tid}`,{commit:false,rollback:true},[200]);
      closed=true;
      return {frozen:false,reason:verdict.reason};
    }
    // Stage the update explicitly through Appwrite Transactions API. A concurrent
    // Accept mutates the same RideOrder, so commit fails with 409 instead of overwriting it.
    await api(req,"POST",`/databases/transactions/${tid}/operations`,{operations:[{
      action:"update",databaseId:DB,collectionId:ORDERS,documentId:id,data:{status:"frozen",iceOrder:true}
    }]},[201]);
    try { await api(req,"PATCH",`/databases/transactions/${tid}`,{commit:true,rollback:false},[200]); closed=true; }
    catch(e){ if(e.status===409) return {frozen:false,reason:"race_conflict"}; throw e; }
    return {frozen:true,reason:"expired_unaccepted_app"};
  } finally {
    if(!closed){ try{await api(req,"PATCH",`/databases/transactions/${tid}`,{commit:false,rollback:true},[200]);}catch{} }
  }
}
export async function scheduleWorker(req,orderId,scheduledAt,action="") {
  const payload={body:JSON.stringify({orderId,...(action?{action}:{})}),async:true,path:"/",method:"POST",headers:{}};
  if(scheduledAt)payload.scheduledAt=scheduledAt;
  return api(req,"POST",`/functions/${WORKER_ID}/executions`,payload,[201,202]);
}
export async function listExpiredCandidates(req,cutoffIso,notBeforeIso,cursor="") {
  const queries=[
    {method:"select",values:["$id","$createdAt","status","iceOrder","isManualTrip","isScheduled","scheduledAt","acceptedBy","acceptedById","acceptedByName","dispatchHasClaim"]},
    {method:"equal",attribute:"status",values:["pending","available","active","new"]},
    {method:"greaterThanEqual",attribute:"$createdAt",values:[notBeforeIso]},
    {method:"lessThanEqual",attribute:"$createdAt",values:[cutoffIso]},
    {method:"orderAsc",attribute:"$id",values:[]},{method:"limit",values:[100]}
  ];
  if(cursor)queries.push({method:"cursorAfter",values:[cursor]});
  const qs=queries.map(q=>"queries[]="+encodeURIComponent(JSON.stringify(q))).join("&");
  return api(req,"GET",`/databases/${DB}/collections/${ORDERS}/documents?${qs}`,undefined,[200]);
}

// A scheduled execution survives loss of the Push create execution. Claim and
// order are read in the same transaction used to stage GLOBAL_READY; acceptance
// or cancellation causes a commit conflict rather than reopening dispatch.
export async function releaseCustomerGlobalAtomic(req,id,nowMs=Date.now()){
  const tx=await api(req,"POST","/databases/transactions",{ttl:60},[201]);
  const tid=String(tx.$id||"");if(!tid)throw new Error("TRANSACTION_ID_MISSING");
  let closed=false;
  try{
    const order=await getOrder(req,id,tid),deadline=customerGlobalDeadlineMs(order);
    if(!Number.isFinite(deadline)||nowMs<deadline)return {released:false,reason:Number.isFinite(deadline)?"staff_window_active":"customer_gate_closed"};
    const claimId="sdc_"+crypto.createHash("sha256").update(id).digest("hex").slice(0,30);
    const claim=await api(req,"GET",`/databases/${DB}/collections/DispatchClaim/documents/${claimId}?transactionId=${encodeURIComponent(tid)}`,undefined,[200,404]);
    if(claim.$id)return {released:false,reason:"claim_exists"};
    await api(req,"POST",`/databases/transactions/${tid}/operations`,{operations:[{
      action:"update",databaseId:DB,collectionId:ORDERS,documentId:id,
      data:{dispatchWave:"GLOBAL_READY",dispatchStartedAt:nowMs}
    }]},[201]);
    try{
      await api(req,"PATCH",`/databases/transactions/${tid}`,{commit:true,rollback:false},[200]);closed=true;
    }catch(e){if(e.status===409)return {released:false,reason:"race_conflict"};throw e;}
    return {released:true,reason:"customer_staff_timeout"};
  }finally{if(!closed){try{await api(req,"PATCH",`/databases/transactions/${tid}`,{commit:false,rollback:true},[200]);}catch{}}}
}
export async function listCustomerGlobalCandidates(req,cursor=""){
  const queries=[
    {method:"equal",attribute:"customerPortalOrder",values:[true]},
    {method:"equal",attribute:"dispatchType",values:["GLOBAL"]},
    {method:"equal",attribute:"dispatchWave",values:["STAFF"]},
    {method:"equal",attribute:"status",values:["pending","available","active","new"]},
    {method:"orderAsc",attribute:"$id",values:[]},{method:"limit",values:[100]}
  ];
  if(cursor)queries.push({method:"cursorAfter",values:[cursor]});
  const qs=queries.map(q=>"queries[]="+encodeURIComponent(JSON.stringify(q))).join("&");
  return api(req,"GET",`/databases/${DB}/collections/${ORDERS}/documents?${qs}`,undefined,[200]);
}
