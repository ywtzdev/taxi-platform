// MINGALARPAR_UNACCEPTED_APP_AUTOFROZEN_3M_V1 scheduler
import { deadlineMs, eligibility, customerGlobalDeadlineMs } from "./expiry.mjs";
import { scheduleWorker } from "./runtime-v2.mjs";
function doc(req){ if(req?.bodyJson && typeof req.bodyJson==="object")return req.bodyJson; try{return JSON.parse(req?.bodyText||req?.body||"{}");}catch{return {};} }
function minuteFloorIso(ms){const d=new Date(ms);d.setUTCSeconds(0,0);return d.toISOString();}
export function shouldScheduleFromEvent(headers={}) {
  const e=String(headers?.["x-appwrite-event"]??headers?.["X-Appwrite-Event"]??"").trim().toLowerCase();
  return !e || e.endsWith(".create");
}
export default async ({req,res,log,error})=>{
  const o=doc(req); if(o.healthCheck)return res.json({ok:true,service:"mingalarpar-expiry-scheduler-v2",policy:"UNACCEPTED_APP_180000"});
  if(!shouldScheduleFromEvent(req?.headers||{}))return res.json({ok:true,skipped:"UPDATE_EVENT_WATCHDOG_OWNS_RECOVERY"});
  const id=String(o.$id||o.id||"").trim(); if(!id)return res.json({ok:true,skipped:"NO_ORDER_ID"});
  let customerGlobalScheduled=false;
  const staffDeadline=customerGlobalDeadlineMs(o);
  if(Number.isFinite(staffDeadline)){
    try{await scheduleWorker(req,id,undefined,"CUSTOMER_GLOBAL_RELEASE");customerGlobalScheduled=true;}
    catch(e){error?.(`CUSTOMER_GLOBAL_SCHEDULE_ERROR ${e?.message||e}`);return res.json({ok:false,error:"CUSTOMER_GLOBAL_SCHEDULE_FAILED"},500);}
  }
  const dl=deadlineMs(o); if(!Number.isFinite(dl))return res.json({ok:true,skipped:"BAD_DEADLINE"});
  // Evaluate at its own deadline: this checks state/manual/accepted/cutover/kill-switch
  // without rejecting a fresh order merely because it is younger than three minutes now.
  const gate=eligibility(o,dl); if(!gate.eligible)return res.json({ok:true,skipped:gate.reason});
  try{
    const now=Date.now(); const remaining=dl-now;
    if(remaining<=65000){
      await scheduleWorker(req,id,undefined);
      log?.(`AUTO_FROZEN_3M_SCHEDULE_IMMEDIATE order=${id} remainingMs=${Math.max(0,remaining)}`);
      return res.json({ok:true,scheduled:true,customerGlobalScheduled,immediate:true,remainingMs:Math.max(0,remaining)});
    }
    const at=minuteFloorIso(dl);
    await scheduleWorker(req,id,at); log?.(`AUTO_FROZEN_3M_SCHEDULE order=${id} at=${at}`); return res.json({ok:true,scheduled:true,customerGlobalScheduled,scheduledAt:at});
  }catch(e){error?.(`AUTO_FROZEN_3M_SCHEDULER_ERROR ${e?.message||e}`);return res.json({ok:false,error:"SCHEDULE_FAILED"},500);}
};
