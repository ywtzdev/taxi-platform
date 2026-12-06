import {deadlineFor,eligible,expireOrder,scheduleOrder} from './expiry.mjs';
const ID=/^[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}$/;
const completeStates=new Set(['FROZEN','ORDER_MISSING','NOT_ELIGIBLE','CLAIM_EXISTS','BEFORE_CUTOVER']);
/** Bounded catch-up over current records. Never trusts event/listing timestamps. */
export async function recoverOrders(repo,{
  clock=Date.now,monotonic=()=>performance.now(),notBeforeMs,
  pageSize=100,maxPages=20,maxRunMs=20000,lookaheadMs=60000
}={}){
  if(!Number.isSafeInteger(notBeforeMs)||notBeforeMs<=0)throw Error('INVALID_CUTOVER');
  if(!Number.isInteger(pageSize)||pageSize<1||pageSize>100||
      !Number.isInteger(maxPages)||maxPages<1||maxPages>100||
      !Number.isInteger(maxRunMs)||maxRunMs<1||maxRunMs>20000||
      !Number.isInteger(lookaheadMs)||lookaheadMs<0||lookaheadMs>60000)throw Error('INVALID_LIMIT');
  const started=monotonic(),counts={};let after=null,pages=0,observed=0,failures=0;
  const count=status=>{counts[status]=(counts[status]||0)+1;};
  const finish=(status,reason)=>({status,...(reason?{reason}:{}),pages,observed,counts,financialWrites:0});
  const timedOut=()=>!Number.isFinite(monotonic())||monotonic()-started>=maxRunMs;
  for(;pages<maxPages;){
    if(timedOut())return finish('SWEEP_PARTIAL','TIME_BUDGET');
    let rows;
    try{rows=await repo.listCandidates({after,limit:pageSize,notBeforeMs});}
    catch{return finish('SWEEP_PARTIAL','QUERY_UNAVAILABLE');}
    if(!Array.isArray(rows)||rows.length>pageSize)return finish('SWEEP_PARTIAL','INVALID_PAGE');
    let cursor=after;
    for(const row of rows){
      if(!row||typeof row.$id!=='string'||!ID.test(row.$id)||(cursor!==null&&row.$id<=cursor))
        return finish('SWEEP_PARTIAL','INVALID_PAGE');
      cursor=row.$id;
    }
    pages++;
    for(const row of rows){
      if(timedOut())return finish('SWEEP_PARTIAL','TIME_BUDGET');
      observed++;
      try{
        const current=await repo.readOrder(row.$id);
        if(!current){count('ORDER_MISSING');continue;}
        if(current.$id!==row.$id)throw Error('ORDER_ID_MISMATCH');
        if(!eligible(current)){count('NOT_ELIGIBLE');continue;}
        const deadline=deadlineFor(current),now=clock();
        if(!Number.isSafeInteger(now)||now<=0)throw Error('INVALID_CLOCK');
        if(Date.parse(current.$createdAt)<notBeforeMs){count('BEFORE_CUTOVER');continue;}
        if(deadline>now+lookaheadMs){count('NOT_DUE');continue;}
        if(deadline>now){
          const result=await scheduleOrder(repo,row.$id,clock,{notBeforeMs});
          count(result.status);
          if(!completeStates.has(result.status)&&result.status!=='SCHEDULED')failures++;
        }else{
          const result=await expireOrder(repo,row.$id,clock,{notBeforeMs});
          count(result.status);
          if(!completeStates.has(result.status)&&result.status!=='NOT_DUE')failures++;
        }
      }catch{count('UNAVAILABLE');failures++;}
    }
    if(rows.length<pageSize)return finish(failures?'SWEEP_PARTIAL':'SWEEP_COMPLETE',failures?'ITEMS_PENDING':undefined);
    after=cursor;
  }
  return finish('SWEEP_PARTIAL','PAGE_LIMIT');
}
