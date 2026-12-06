// Synthetic load only. Never targets the primary DB, public domain or real users.
import fs from 'node:fs';
import crypto from 'node:crypto';
import {pool} from '../src/db.js';
import {hashProof} from '../src/credentials.js';
const database=new URL(process.env.DATABASE_URL).pathname.slice(1);
if(database!=='mingalarpar_load_test'||process.env.PUSH_DELIVERY_ENABLED!=='false')throw new Error('Load-test isolation guard failed');
const mode=process.argv[2];
const required=(c,data)=>{
  const s=JSON.parse(fs.readFileSync(new URL(`../schema/${c}.json`,import.meta.url)));
  return {...Object.fromEntries(s.attributes.filter(a=>a.required).map(a=>[a.key,a.array?[]:a.type==='boolean'?false:['integer','bigint','double','float'].includes(a.type)?Math.max(0,a.min||0):''])),...data};
};
const proof=crypto.createHash('sha256').update('isolated-mingalar-load-fixture').digest('hex');
const phone=i=>'09988'+String(i).padStart(5,'0');
const uid=i=>'L'+String(i).padStart(5,'0');
if(mode==='seed') {
  const {bootstrap}=await import('./bootstrap.js');const {migrate}=await import('./migrate.js');
  await bootstrap();await migrate();
  if((await pool.query('SELECT count(*)::int n FROM app."UserAccount"')).rows[0].n)throw new Error('Load DB must be empty');
  const hash=await hashProof(proof);
  const insert=async(c,rows)=>pool.query(`INSERT INTO app."${c}" SELECT * FROM jsonb_populate_recordset(NULL::app."${c}",$1::jsonb)`,[JSON.stringify(rows)]);
  const stamp=new Date().toISOString();
  const row=(c,id,d)=>required(c,{$id:id,$createdAt:stamp,$updatedAt:stamp,...d});
  await insert('UserAccount',Array.from({length:1000},(_,i)=>row('UserAccount',`load-u-${i}`,{
    phone:phone(i),userId:uid(i),role:i>=980?'Customer':'Driver',passcode:hash,name:'LOAD FIXTURE',balance:100000,
    coinBalance:0,customerTripBalance:10000,vehicleClass:i%3===0?'EV':'FIELDER',bannedUntil:0,currentDeviceId:''})));
  await insert('DriverProfile',Array.from({length:200},(_,i)=>row('DriverProfile',`load-p-${i}`,{phone:phone(i),name:'LOAD FIXTURE',carNo:'TEST ONLY',vehicleClass:i%3===0?'EV':'FIELDER'})));
  await insert('ActiveDriverLocation',Array.from({length:200},(_,i)=>row('ActiveDriverLocation',`load-gps-${i}`,{
    phone:phone(i),role:'Driver',lat:16.8,lng:96.1,lastUpdated:Date.now(),isTracking:i<70})));
  await insert('RideOrder',Array.from({length:100},(_,i)=>row('RideOrder',`load-order-${i}`,{
    timestamp:Date.now(),status:'accepted',isManualTrip:i>=30&&i<80,customerPortalOrder:i>=80,iceOrder:false,
    creatorId:uid(i>=80?980+i-80:300+i),createdBy:phone(i>=80?980+i-80:300+i),
    acceptedById:uid(i),acceptedBy:phone(i),requestedVehicleClass:'FIELDER',pickupAddress:'SYNTHETIC ONLY',
    dispatchWave:'GLOBAL_READY',paymentMethod:'CASH'})));
  console.log(JSON.stringify({database,registered:1000,onlineFixtures:200,appOrders:30,manualOrders:50,customerOrders:20,realData:false}));
  await pool.end();process.exit(0);
}
if(mode!=='drive')throw new Error('Use seed or drive');
const target=process.env.LOAD_API,rt=process.env.LOAD_RT;
if(target!=='http://mingalarpar-load-api:8080'||rt!=='ws://mingalarpar-load-rt:8081')throw new Error('Refuse non-isolated load target');
const {default:WebSocket}=await import('ws');
const count=200,duration=Math.max(30,Math.min(180,Number(process.env.LOAD_SECONDS||90))),stats={},sockets=[];
let unexpectedCloses=0,frames=0,stopping=false;
const rec=(name,ms,ok)=>{const s=stats[name]??={ms:[],errors:0};s.ms.push(ms);if(!ok)s.errors++;};
const request=async(name,path,body,token,method='POST')=>{
  const start=performance.now();
  try {
    const r=await fetch(target+path,{method,headers:{'content-type':'application/json',...(token?{'x-callme-session':token}:{})},
      ...(body?{body:JSON.stringify(body)}:{}),signal:AbortSignal.timeout(15000)});
    const j=await r.json();rec(name,performance.now()-start,r.ok&&j.ok!==false);return j;
  }catch{rec(name,performance.now()-start,false);return {};}
};
async function bounded(n,fn,parallel=10){let next=0;await Promise.all(Array.from({length:parallel},async()=>{while(next<n){const i=next++;await fn(i);}}));}
const tokens=[];
await bounded(count,async i=>{
  const j=await request('login','/v1/fn/callmetaxi-v39-business-ops-v1',{action:'ISSUE_SESSION',phone:phone(i),passcodeProof:proof,deviceId:`load-device-${i}`});
  if(!j.result?.sessionToken)throw new Error('Synthetic login failed');tokens[i]=j.result.sessionToken;
},8);
await bounded(count,async i=>{
  const channels=['RideOrder','ActiveDriverLocation','ChatMessage'].map(c=>'channels[]='+encodeURIComponent(`databases.mingalarpartaxi.collections.${c}.documents`)).join('&');
  await new Promise((resolve,reject)=>{
    const ws=new WebSocket(rt+'/v1/realtime?'+channels,{headers:{cookie:`callme_session=${tokens[i]}`}});
    const timeout=setTimeout(()=>{ws.terminate();reject(new Error('WS connection timeout'));},15000);
    ws.on('message',()=>frames++);ws.on('error',()=>{});
    ws.once('open',()=>{clearTimeout(timeout);sockets.push(ws);resolve();});
    ws.on('close',()=>{if(!stopping)unexpectedCloses++;});
  });
},10);
const start=Date.now(),end=start+duration*1000;
// All 200 write GPS every 5 s: intentionally stronger than idle-driver cadence.
while(Date.now()<end){
  const cycle=Date.now();
  await bounded(count,async i=>{
    await request('gps',`/v1/databases/mingalarpartaxi/collections/ActiveDriverLocation/documents/load-gps-${i}`,
      {data:{lat:16.8+i/10000,lng:96.1+i/10000,lastUpdated:Date.now(),bearing:i}},tokens[i],'PATCH');
    if(i%5===0)await request('order_board','/v1/databases/mingalarpartaxi/collections/RideOrder/documents?queries[]='+encodeURIComponent(JSON.stringify({method:'limit',values:[100]})),null,tokens[i],'GET');
  },12);
  await new Promise(r=>setTimeout(r,Math.max(0,Math.min(5000-(Date.now()-cycle),end-Date.now()))));
}
stopping=true;for(const ws of sockets)ws.close();
const metrics=await request('metrics','/internal/metrics',null,null,'GET');
const report={kind:'synthetic-isolated-soak',database,registered:1000,onlineSockets:sockets.length,orders:{app:30,manual:50,customer:20},
  durationSeconds:(Date.now()-start)/1000,wsFrames:frames,unexpectedCloses,routes:{},apiProcess:metrics.process,
  limitation:'Internal Docker networking; static order fixtures, not 100 concurrent order-creation/settlement actions or mobile-network/FCM delivery.'};
for(const [name,s]of Object.entries(stats)) {
  s.ms.sort((a,b)=>a-b);const percentile=p=>Math.round(s.ms[Math.min(s.ms.length-1,Math.floor(s.ms.length*p))]||0);
  report.routes[name]={requests:s.ms.length,errors:s.errors,p50Ms:percentile(.5),p95Ms:percentile(.95),p99Ms:percentile(.99)};
}
console.log(JSON.stringify(report,null,2));
await pool.end();if(unexpectedCloses||Object.values(stats).some(s=>s.errors))process.exitCode=1;
