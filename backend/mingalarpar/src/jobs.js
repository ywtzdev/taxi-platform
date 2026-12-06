// At-least-once job execution on Postgres: lease first (FOR UPDATE SKIP LOCKED), acknowledge only after
// success, retry with backoff, dead-letter after maxAttempts. Each attempt holds its own lease token, so a
// slow attempt whose lease expired can never acknowledge or fail a job another loop has taken over.
// The job kinds a company runs are listed in job-handlers.js (company-specific).
import crypto from 'node:crypto';
import {pool} from './db.js';
import {JOB_HANDLERS} from './job-handlers.js';
export const workerId = `${process.pid}-${crypto.randomUUID()}`;
const ORDER_EVENT_KEYS=['smartDispatch','offers','success','failed','stopped','distanceStopped','duplicate','ignored','customerStaffFirst','customerGlobalReleased'];
// Job leases and acknowledgements are ephemeral coordination state (at-least-once leases recover on
// restart and handlers deduplicate); async WAL commit avoids blocking slow-fsync disks while keeping
// all business/financial writes on synchronous_commit=on.
async function asyncCommitQuery(db,sql,params) {
  if(typeof db.connect!=='function')return db.query(sql,params);
  const c=await db.connect();
  try {
    await c.query('BEGIN');
    await c.query('SET LOCAL synchronous_commit = off');
    const r=await c.query(sql,params);
    await c.query('COMMIT');
    return r;
  } catch(e){await c.query('ROLLBACK').catch(()=>{});throw e;}
  finally{c.release();}
}
export function createJobRunner({db=pool,handlers=JOB_HANDLERS,handle=null,log=console,leaseMs=120000,
  renewMs=15000,maxAttempts=10}={}) {
  const table=handle?{...handlers,fn_event:handle}:handlers;
  return async function runOneJob(onClaimed=null) {
    const token=workerId+':'+crypto.randomUUID();
    const job=(await asyncCommitQuery(db,`UPDATE jobs SET locked_at=now(),locked_by=$1,attempts=attempts+1
      WHERE id=(SELECT id FROM jobs WHERE run_at<=now() AND dead_at IS NULL
        AND (locked_at IS NULL OR locked_at<now()-($2::int*interval '1 millisecond'))
        ORDER BY run_at,id FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *`,[token,leaseMs])).rows[0];
    if(!job)return false;
    onClaimed?.();
    let renewing=false,lost=false;
    const timer=setInterval(async()=>{
      if(renewing||lost)return;
      renewing=true;
      try {
        const result=await asyncCommitQuery(db,'UPDATE jobs SET locked_at=now() WHERE id=$1 AND locked_by=$2',[job.id,token]);
        if(!result.rowCount)lost=true;
      } catch {log.error('job lease renewal failed; attempt remains recoverable');}
      finally {renewing=false;}
    },renewMs);
    timer.unref();
    try {
      const handler=table[job.kind];
      if(!handler)throw new Error(`Unknown job kind ${job.kind}`);
      const started=Date.now(),result=await handler(job.payload);
      if(job.kind==='fn_event'&&(!result||!Number.isInteger(result.status)||result.status>=400||result.body?.ok===false))
        throw new Error(`Function failed (${result?.status||500}): ${job.payload.fn||'unknown'}`);
      if(!lost)await asyncCommitQuery(db,'DELETE FROM jobs WHERE id=$1 AND locked_by=$2',[job.id,token]);
      if(job.kind==='fn_event'&&/\.RideOrder\.documents\./.test(job.payload.event||'')&&job.payload.fn==='callmetaxi-push-events-v2'&&!result.body?.ignored) {
        const body=result.body&&typeof result.body==='object'?result.body:{};
        const details=ORDER_EVENT_KEYS.filter(k=>body[k]!==undefined&&body[k]!==false)
          .map(k=>`${k}=${typeof body[k]==='string'?body[k].slice(-40):body[k]}`).join(' ');
        log.log(`order-event ${(job.payload.event||'').split('.').slice(-2).join('.')} status=${job.payload.doc?.status||'-'} wave=${job.payload.doc?.dispatchWave||'-'} queued=${started-new Date(job.run_at).getTime()}ms ran=${Date.now()-started}ms -> ${result.status} ${details}`);
      }
    } catch(error) {
      await db.query(`UPDATE jobs SET locked_at=NULL,locked_by=NULL,last_error=$3,
        run_at=now()+make_interval(secs=>LEAST(300,power(2,LEAST(attempts,8))::int)),
        dead_at=CASE WHEN attempts>=$4 THEN now() ELSE NULL END
        WHERE id=$1 AND locked_by=$2`,[job.id,token,String(error.message||'Event failed').slice(0,200),maxAttempts]);
      log.error(`job ${job.kind} attempt failed; retained for retry/dead-letter review`);
    } finally {clearInterval(timer);}
    return true;
  };
}
export const runOneJob=createJobRunner();
export async function maintenance() {
  // Pending/dead jobs are evidence. Never silently discard them because of age.
  await pool.query("DELETE FROM worker_heartbeat WHERE updated_at<now()-interval '7 days'");
}
