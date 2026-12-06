import {pool} from '../src/db.js';
const timer=setTimeout(()=>{console.error('Database health check timed out');process.exit(1);},10000);
try {
  const heartbeat=(await pool.query('SELECT extract(epoch from now()-max(updated_at))::int age FROM worker_heartbeat')).rows[0].age;
  const jobs=(await pool.query(`SELECT count(*) FILTER(WHERE dead_at IS NOT NULL)::int dead,
    coalesce(max(extract(epoch FROM now()-run_at)) FILTER(WHERE dead_at IS NULL AND run_at<now() AND locked_at IS NULL),0)::int lag FROM jobs`)).rows[0];
  const settings=(await pool.query('SELECT count(*)::int n FROM app."AppSettings"')).rows[0].n;
  const privilege=(await pool.query('SELECT rolsuper,rolcreatedb,rolcreaterole FROM pg_roles WHERE rolname=current_user')).rows[0];
  const checks={workerFresh:heartbeat!==null&&heartbeat<60,noDeadJobs:jobs.dead===0,queueTimely:jobs.lag<180,
    restrictedRuntime:!privilege.rolsuper&&!privilege.rolcreatedb&&!privilege.rolcreaterole};
  const ready={settingsSeeded:settings>0,quoteSigningConfigured:/^[a-f0-9]{64}$/i.test(process.env.CALLMETAXI_CUSTOMER_QUOTE_SECRET||''),
    roadRoutingConfigured:!!process.env.CALLMETAXI_ORS_API_KEY,firebaseMounted:!!process.env.FIREBASE_SERVICE_ACCOUNT_FILE};
  console.log(JSON.stringify({ok:Object.values(checks).every(Boolean),checks,workerAgeSeconds:heartbeat,deadJobs:jobs.dead,oldestDueJobSeconds:jobs.lag,
    deployment:process.env.PUBLIC_API_ENABLED==='true'?'open':'gated-staging',pushDelivery:process.env.PUSH_DELIVERY_ENABLED==='true',readiness:ready}));
}finally{clearTimeout(timer);await pool.end();}
