// MINGALARPAR_UNACCEPTED_APP_AUTOFROZEN_3M_V1 watchdog
import { AUTO_FREEZE_MS, customerGlobalDeadlineMs, eligibility, policyEnabled, policyNotBeforeMs } from "./expiry.mjs";
import { freezeAtomic, listExpiredCandidates, listCustomerGlobalCandidates, releaseCustomerGlobalAtomic } from "./runtime-v2.mjs";
function body(req){ try{const parsed=req?.bodyJson; if(parsed && typeof parsed==="object")return parsed;}catch{} try{return JSON.parse(req?.bodyText||req?.body||"{}");}catch{return {};} }
export default async ({req,res,log,error})=>{
  const b=body(req); if(b.healthCheck)return res.json({ok:true,service:"mingalarpar-expiry-watchdog-v2",policy:"UNACCEPTED_APP_180000",mutations:0});
  let customerGlobalScanned=0,customerGlobalReleased=0,customerGlobalConflicts=0,customerGlobalRecoveryError="";
  // Reuse the deployed bounded watchdog to catch missed create deliveries or
  // failed worker executions. Current state and claims are checked atomically.
  try{
    let cursor="";
    for(let pageNo=0;pageNo<5;pageNo++){
      const page=await listCustomerGlobalCandidates(req,cursor);
      const rows=Array.isArray(page.documents)?page.documents:[];
      for(const row of rows){
        customerGlobalScanned++;
        const deadline=customerGlobalDeadlineMs(row);
        if(!Number.isFinite(deadline)||Date.now()<deadline)continue;
        const out=await releaseCustomerGlobalAtomic(req,String(row.$id),Date.now());
        if(out.released)customerGlobalReleased++;
        if(out.reason==="race_conflict")customerGlobalConflicts++;
      }
      if(rows.length<100)break;
      cursor=String(rows[rows.length-1].$id||"");if(!cursor)break;
    }
  }catch(e){customerGlobalRecoveryError="RECOVERY_UNAVAILABLE";error?.(`CUSTOMER_GLOBAL_WATCHDOG_ERROR ${e?.message||e}`);}
  const customerRecovery={customerGlobalScanned,customerGlobalReleased,customerGlobalConflicts,...(customerGlobalRecoveryError?{customerGlobalRecoveryError}:{})};
  if(!policyEnabled())return res.json({ok:true,skipped:"POLICY_DISABLED",mutations:0,...customerRecovery});
  try{
    const now=Date.now();const floor=policyNotBeforeMs();const cutoffMs=now-AUTO_FREEZE_MS;
    if(cutoffMs<floor)return res.json({ok:true,policy:"UNACCEPTED_APP_180000",scanned:0,eligible:0,frozen:0,conflicts:0,...customerRecovery});
    const cutoff=new Date(cutoffMs).toISOString();const notBefore=new Date(floor).toISOString();let cursor="";let scanned=0,eligible=0,frozen=0,conflicts=0;
    for(let pageNo=0;pageNo<5;pageNo++){
      const page=await listExpiredCandidates(req,cutoff,notBefore,cursor);const docs=Array.isArray(page.documents)?page.documents:[];if(!docs.length)break;
      for(const o of docs){
        scanned++;const first=eligibility(o,now);if(!first.eligible)continue;eligible++;
        const out=await freezeAtomic(req,String(o.$id),Date.now());if(out.frozen)frozen++;if(out.reason==="race_conflict")conflicts++;
      }
      if(docs.length<100)break;cursor=String(docs[docs.length-1].$id||"");if(!cursor)break;
    }
    log?.(`AUTO_FROZEN_3M_WATCHDOG scanned=${scanned} eligible=${eligible} frozen=${frozen} conflicts=${conflicts}`);return res.json({ok:true,policy:"UNACCEPTED_APP_180000",scanned,eligible,frozen,conflicts,...customerRecovery});
  }catch(e){error?.(`AUTO_FROZEN_3M_WATCHDOG_ERROR ${e?.message||e}`);return res.json({ok:false,error:"WATCHDOG_FAILED"},500);}
};
