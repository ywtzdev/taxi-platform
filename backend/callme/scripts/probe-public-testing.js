import fs from 'node:fs';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import WebSocket from 'ws';
import {pool} from '../src/db.js';
import {bucketKey} from '../src/public/auth-gate.js';
assert.equal(process.env.DEPLOYMENT_KIND,'testing');
assert.equal(new URL(process.env.DATABASE_URL).pathname,'/callme_testing');
assert.equal(process.env.PUBLIC_AUTH_GATE_ENABLED,'true');
assert.equal(process.env.PUSH_DELIVERY_ENABLED,'false');
const base='https://callme.kaitykoko.net';
const BO='/v1/fn/callmetaxi-v39-business-ops-v1',SDK='/v1/functions/callmetaxi-v39-business-ops-v1/executions';
const docs='/v1/databases/callmetaxi/collections';
const qa=JSON.parse(fs.readFileSync('/bootstrap/qa-accounts.json','utf8'));assert.equal(qa.testingOnly,true);
async function request(url,body,token,extraHeaders={}){
  const response=await fetch(base+url,{method:body?'POST':'GET',redirect:'error',signal:AbortSignal.timeout(8000),
    headers:{...(body?{'Content-Type':'application/json'}:{}),...(token?{'x-callme-session':token}:{}),...extraHeaders},
    body:body?JSON.stringify(body):undefined});
  const text=await response.text();let result;try{result=JSON.parse(text);}catch{result=null;}
  assert.equal(response.headers.get('x-callme-instance'),'callme-testing','Request did not reach the isolated Testing gateway');
  return {status:response.status,body:result,cookie:response.headers.get('set-cookie')||'',retry:response.headers.get('retry-after')};
}
async function action(action,token,body={}){return request(BO,{action,...body,...(token?{sessionToken:token}:{})});}
async function login(role){
  const account=qa.accounts.find(a=>a.role===role);assert.ok(account);
  const r=await request(SDK,{body:JSON.stringify({action:'ISSUE_SESSION',phone:account.phone,
    passcodeProof:crypto.createHash('sha256').update(account.pin).digest('hex'),deviceId:'private-testing-smoke-'+role}),async:false});
  assert.equal(r.status,201);assert.equal(r.body.responseStatusCode,200,'Synthetic login failed; credentials not logged');
  assert.ok(/^callme_testing_session=/.test(r.cookie),'Testing cookie name is not isolated');
  assert.ok(/Path=\/testing\//.test(r.cookie),'Testing cookie path is not isolated');
  assert.ok(/HttpOnly; Secure;/.test(r.cookie),'Testing cookie security flags are missing');
  const token=JSON.parse(r.body.responseBody).result?.sessionToken;assert.ok(token);return token;
}
let socket=null,root=null,banned=false;
try{
  const health=await request('/healthz');assert.equal(health.status,200);assert.equal(health.body.ok,true);
  assert.equal(health.body.notifications.deliveryEnabled,false);assert.equal(health.body.notifications.shadowMode,true);
  for(const url of ['/internal/metrics','/internal/profile','/console','/console/api/overview'])assert.equal((await request(url)).status,404);
  assert.equal((await request(docs+'/UserAccount/documents')).status,401);
  root=await login('SuperAdmin');const driver=await login('Driver');
  assert.equal((await request(docs+'/UserAccount/documents',undefined,undefined,{Cookie:'callme_session='+driver})).status,401,
    'Production cookie name must not authenticate Testing');
  const before=await request(docs+'/UserAccount/documents/qa-driver',undefined,root);assert.equal(before.status,200);
  assert.ok(before.body.name==='TEST ONLY Driver','Synthetic driver identity fence failed');
  assert.equal((await action('SAVED_LOCATION_LIST',root)).status,200);
  // Missing/invalid PIN attempts use no real account. Both envelopes and casing
  // must consume the same phone budget. User-supplied forwarding headers cannot
  // choose the server's IP bucket.
  const phone='0999'+String(crypto.randomInt(1000000,9999999));
  const spoofed=['203.0.113.51','203.0.113.52','203.0.113.53'];
  for(let i=0;i<6;i++){
    const body={action:i%2?' issue_session ':'ISSUE_SESSION',phone,passcodeProof:'0'.repeat(64),deviceId:'qa-public-invalid-login'};
    const sdk=i%2===1;
    const r=await request(sdk?SDK:BO,sdk?{body:JSON.stringify(body),async:false}:body,undefined,
      {'X-Forwarded-For':spoofed[i%3],'X-Real-IP':spoofed[i%3],Forwarded:'for='+spoofed[i%3]});
    const status=sdk?r.body.responseStatusCode:r.status;
    if(i<5)assert.notEqual(status,429);else{assert.equal(status,429);assert.ok(Number(r.retry)>0);}
  }
  const spoofKeys=spoofed.map(ip=>bucketKey('public-ip',ip,process.env.AUTH_RATE_HMAC_SECRET));
  assert.equal((await pool.query('SELECT count(*)::int n FROM backend_public_gate WHERE bucket=ANY($1)',[spoofKeys])).rows[0].n,0,
    'An untrusted forwarding header influenced the rate-limit IP');
  const registrationId='qa-public-status';
  const existing=await request(docs+'/RegistrationRequest/documents/'+registrationId,undefined,root);
  if(existing.status===404){
    const r=await request(docs+'/RegistrationRequest/documents',{documentId:registrationId,data:{
      phone:'09990000880',passcode:'0'.repeat(64),name:'TEST ONLY Private Registration',licenseNo:'QA_PRIVATE_LICENSE',
      carType:'Probox',carNo:'QA-REG',township:'TEST ONLY',status:'pending',requestedAt:Date.now()}},root);
    assert.equal(r.status,201);
  }
  const query=encodeURIComponent(JSON.stringify({method:'equal',attribute:'phone',values:['09990000880']}));
  const status=await request(docs+'/RegistrationRequest/documents?queries[]='+query);
  assert.equal(status.status,200);assert.equal(status.body.documents.length,1);
  for(const key of ['licenseNo','name','passcode','fcmToken','carNo'])assert.ok(!Object.hasOwn(status.body.documents[0],key));
  socket=new WebSocket(base.replace('https:','wss:')+'/v1/realtime?project=callme-testing&channels[]=databases.callmetaxi.collections.UserAccount.documents',
    {headers:{Cookie:'callme_testing_session='+encodeURIComponent(driver)}});
  await new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(new Error('Public realtime handshake timed out')),6000);
    socket.once('error',error=>{clearTimeout(timer);reject(error);});
    socket.once('message',data=>{clearTimeout(timer);assert.equal(JSON.parse(String(data)).type,'connected');resolve();});
  });
  let closeCode=null,closedAt=0;socket.once('close',code=>{closeCode=code;closedAt=performance.now();});
  const started=performance.now();
  const ban=await action('ACCOUNT_ADMIN_PERMANENT_BAN',root,{accountId:'qa-driver',reason:'QA public HTTPS transport verification',operationKey:crypto.randomUUID()});
  assert.equal(ban.status,200);banned=true;
  assert.equal((await request(docs+'/UserAccount/documents',undefined,driver)).status,401);
  for(let i=0;i<80&&closeCode===null;i++)await new Promise(resolve=>setTimeout(resolve,50));
  assert.equal(closeCode,1008,'Public realtime did not revoke the banned synthetic session');
  const lift=await action('ACCOUNT_ADMIN_LIFT_PERMANENT_BAN',root,{accountId:'qa-driver',reason:'QA public verification complete; restore synthetic account',operationKey:crypto.randomUUID()});
  assert.equal(lift.status,200);banned=false;
  assert.equal((await request(docs+'/UserAccount/documents',undefined,driver)).status,401);
  const after=await request(docs+'/UserAccount/documents/qa-driver',undefined,root);
  assert.equal(after.body.balance,before.body.balance);assert.equal(after.body.cashWallet,before.body.cashWallet);
  await login('Driver');
  const report={ok:true,testingOnly:true,endpoint:base+'/v1',runtime:process.version,https:true,sdkEnvelope:true,
    internalAndConsoleBlocked:true,cookieIsolation:true,pinGateSharedAcrossEnvelopes:true,forwardedIpSpoofingRejected:true,
    privateRegistrationFieldsHidden:true,savedLocationApi:true,banHttpRevocation:true,realtimeBanCloseCode:closeCode,
    realtimeBanCloseMs:Math.round(closedAt-started),liftDoesNotReviveSessions:true,balancesUnchanged:true,pushDelivery:false};
  fs.writeFileSync('/bootstrap/public-smoke-report.json',JSON.stringify(report,null,2)+'\n',{mode:0o600});
  console.log(JSON.stringify(report));
}finally{
  socket?.terminate();
  if(banned&&root)await action('ACCOUNT_ADMIN_LIFT_PERMANENT_BAN',root,{accountId:'qa-driver',reason:'QA cleanup after interrupted public verification',operationKey:crypto.randomUUID()}).catch(()=>{});
  await pool.end();
}
