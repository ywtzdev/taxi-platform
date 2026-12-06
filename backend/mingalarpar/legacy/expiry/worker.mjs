// MINGALARPAR_UNACCEPTED_APP_AUTOFROZEN_3M_V1 worker
import { deadlineMs, customerGlobalDeadlineMs } from "./expiry.mjs";
import { freezeAtomic, getOrder, releaseCustomerGlobalAtomic } from "./runtime-v2.mjs";
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
function body(req){ if(req?.bodyJson && typeof req.bodyJson==="object")return req.bodyJson; try{return JSON.parse(req?.bodyText||req?.body||"{}");}catch{return {};} }
export default async ({req,res,log,error})=>{
  const b=body(req); if(b.healthCheck)return res.json({ok:true,service:"mingalarpar-order-expiry-v2",policy:"UNACCEPTED_APP_180000"});
  const id=String(b.orderId||"").trim(); if(!id)return res.json({ok:true,skipped:"NO_ORDER_ID"});
  try{
    if(b.action==="CUSTOMER_GLOBAL_RELEASE"){
      const order=await getOrder(req,id),deadline=customerGlobalDeadlineMs(order);
      if(!Number.isFinite(deadline))return res.json({ok:true,orderId:id,released:false,reason:"customer_gate_closed"});
      const remaining=deadline-Date.now();
      if(remaining>0 && remaining<=65000)await sleep(remaining);
      const out=await releaseCustomerGlobalAtomic(req,id,Date.now());
      log?.(`CUSTOMER_GLOBAL_RECOVERY order=${id} released=${out.released} reason=${out.reason}`);
      return res.json({ok:true,orderId:id,...out});
    }
    const o=await getOrder(req,id); const dl=deadlineMs(o); if(Number.isFinite(dl)){const rem=dl-Date.now(); if(rem>0 && rem<=65000)await sleep(rem);}
    const out=await freezeAtomic(req,id,Date.now()); log?.(`AUTO_FROZEN_3M order=${id} frozen=${out.frozen} reason=${out.reason}`); return res.json({ok:true,orderId:id,...out});
  }catch(e){error?.(`AUTO_FROZEN_3M_WORKER_ERROR ${e?.message||e}`);return res.json({ok:false,error:"WORKER_FAILED"},500);}
};
