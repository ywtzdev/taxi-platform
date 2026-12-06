// One company for transfer-commission-sim.mjs (child process). Loads the real backend against its
// throwaway *_sim_test database, listens on 127.0.0.1, and exposes a local control port for the
// parent (create/get docs, business actions, settlement, drain jobs + federation outboxes, SQL reads).
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';

const t=process.argv[2],ROOT=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../..'),base=path.join(ROOT,t);
const PORT={callme:18081,mingalarpar:18082},CTL={callme:18091,mingalarpar:18092};
const db=t+'_sim_test';
Object.assign(process.env,{NODE_ENV:'test',DATABASE_URL:`postgres://sim:sim@127.0.0.1:55432/${db}`,PUBLIC_API_URL:`http://${t}-sim.internal`,
 PUBLIC_API_ENABLED:'true',PUSH_DELIVERY_ENABLED:'false',STORAGE_DIR:fs.mkdtempSync(path.join(os.tmpdir(),t+'-sim-storage-')),
 FEDERATION_ENABLED:'true',FEDERATION_TENANT:t,FEDERATION_LOCAL_TEST:'true',
 FEDERATION_PEER_URL:`http://127.0.0.1:${PORT[t==='callme'?'mingalarpar':'callme']}/v1/federation/peer`});
const imp=p=>import(pathToFileURL(path.join(base,p)).href);
const {pool}=await imp('src/db.js');
// PostGIS is not in the embedded server; the legacy geography columns/index are unused by this code path.
await pool.query('CREATE TABLE IF NOT EXISTS schema_migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())');
await pool.query(fs.readFileSync(path.join(base,'migrations/001_init.sql'),'utf8').replace(/CREATE EXTENSION IF NOT EXISTS postgis;/,'')
 .replaceAll('geography(Point,4326)','text').replace(/USING gist/gi,'USING btree'));
await pool.query("INSERT INTO schema_migrations VALUES('001_init.sql'),('002_stats.sql') ON CONFLICT DO NOTHING");
const {migrate}=await imp('scripts/migrate.js');
const quiet=async fn=>{const l=console.log;console.log=()=>{};try{return await fn();}finally{console.log=l;}};
if(t==='mingalarpar'){const {bootstrap}=await imp('scripts/bootstrap.js');await quiet(bootstrap);await quiet(migrate);}
else{
 await quiet(migrate);const {importExport}=await imp('scripts/import-appwrite.js');
 const exp=fs.mkdtempSync(path.join(os.tmpdir(),'cm-sim-exp-'));
 fs.cpSync(path.join(base,'test/fixtures/appwrite-schema'),path.join(exp,'schema'),{recursive:true});fs.mkdirSync(path.join(exp,'data'));
 await importExport(exp,{log:()=>{}});
 // Fixtures create RideOrder after the migrations ran: apply its column migrations again (idempotent DO blocks).
 for(const f of ['015_federation.sql','017_transfer_ride_stage.sql','021_transfer_commission_display.sql'])
  await pool.query(fs.readFileSync(path.join(base,'migrations',f),'utf8').replace(/CREATE TABLE (?!IF)/g,'CREATE TABLE IF NOT EXISTS ').replace(/CREATE INDEX (?!IF)/g,'CREATE INDEX IF NOT EXISTS '));
}
const app=await (await imp('src/app.js')).buildApp({logger:false});
const em=(await imp('src/compat/registry.js')).getEmulator();
const {federation}=await imp('src/federation/runtime.js');
const {runOneJob}=await imp('src/jobs.js');
const {pumpSettlement}=await imp('src/federation/commission.js');
const rt=federation();if(!rt)throw Error('federation not started');
await app.listen({port:PORT[t],host:'127.0.0.1'});
const required=(c,data)=>Object.assign(Object.fromEntries([...em.col(c).attrs].filter(([,a])=>a.required).map(([k,a])=>[k,a.array?[]:a.type==='boolean'?false:
 ['integer','bigint','double','float'].includes(a.type)?Math.max(0,a.min||0):''])),Object.fromEntries(Object.entries(data).filter(([k])=>em.col(c).attrs.has(k))));
const ops={
 create:({c,id,data})=>em.create(c,id,required(c,data)),
 get:({c,id})=>em.get(c,id),
 async act({token,action,data}){const r=await app.inject({method:'POST',url:'/v1/fn/callmetaxi-v39-business-ops-v1',payload:{action,...data,...(token?{sessionToken:token}:{})}});return {status:r.statusCode,body:r.json()};},
 async settle({token,payload}){const r=await app.inject({method:'POST',url:'/v1/functions/callmetaxi-trip-settlement-v1/executions',
  headers:{'x-mingalar-transport':'explicit','x-callme-session':token},payload:{body:JSON.stringify(payload),async:false}});
  const j=r.json();return {status:j.responseStatusCode,body:JSON.parse(j.responseBody||'{}')};},
 async drain(){let n=0;for(let i=0;i<100;i++){let w=await rt.engine.pump();w=(await runOneJob().catch(e=>{console.error(t,'job:',e.message);return false;}))||w;w=(await pumpSettlement(rt))||w;if(!w)break;n++;}return {worked:n};},
 sql:async({q,params})=>(await pool.query(q,params||[])).rows,
 stop:async()=>{setTimeout(async()=>{await app.close().catch(()=>{});await pool.end().catch(()=>{});process.exit(0);},50);return {};}
};
http.createServer((req,res)=>{let b='';req.on('data',d=>b+=d).on('end',async()=>{
 try{const {op,...a}=JSON.parse(b);const out=await ops[op](a);res.end(JSON.stringify({ok:true,out}));}
 catch(e){res.end(JSON.stringify({ok:false,error:e.publicCode||e.message,status:e.status}));}
});}).listen(CTL[t],'127.0.0.1',()=>console.log(`READY ${t}`));
