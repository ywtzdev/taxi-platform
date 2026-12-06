// Local operator tool. The service private key is never copied into Android.
import fs from 'node:fs';
import {GoogleAuth} from 'google-auth-library';
const credential='/home/christz/Documents/Codex/2026-11-08/hatch-pet-home-christz-codex-skills-2/work/mingalar-backend/.private/firebase.json';
const project='mingalarpartaxi-8cfb9',pkg='com.chris.mingalarpar.vpstest';
const mode=process.argv[2]||'--inspect';
if(!['--inspect','--create-testing'].includes(mode))throw Error('Invalid operation');
const key=JSON.parse(fs.readFileSync(credential,'utf8'));
if(key.project_id!==project||key.type!=='service_account')throw Error('Wrong Firebase project');
const auth=new GoogleAuth({credentials:key,scopes:['https://www.googleapis.com/auth/cloud-platform']});
const client=await auth.getClient();
async function request(path,options={}){
 try{return (await client.request({url:'https://firebase.googleapis.com/v1beta1/'+path,...options})).data;}
 catch(error){console.log(JSON.stringify({ok:false,status:error.response?.status||0,reason:error.response?.data?.error?.status||'MANAGEMENT_API_UNAVAILABLE',
  operation:'Firebase Testing Android client setup',privateKeyLogged:false}));process.exit(2);}
}
let apps=(await request('projects/'+project+'/androidApps')).apps||[];
let app=apps.find(a=>a.packageName===pkg);
if(mode==='--inspect'){console.log(JSON.stringify({ok:true,project,testingAppExists:!!app,packages:apps.map(a=>a.packageName)}));process.exit(0);}
if(!app){
 const operation=await request('projects/'+project+'/androidApps',{method:'POST',data:{packageName:pkg,displayName:'Mingalarpar VPS Testing'}});
 let result=operation;
 for(let i=0;!result.done&&i<30;i++){
  await new Promise(resolve=>setTimeout(resolve,1000));result=await request(operation.name);
 }
 if(!result.done||result.error)throw Error('Firebase app creation did not complete');
 apps=(await request('projects/'+project+'/androidApps')).apps||[];app=apps.find(a=>a.packageName===pkg);
}
if(!app)throw Error('Testing Firebase Android client was not found');
const config=await request(app.name+'/config');
const bytes=Buffer.from(config.configFileContents,'base64'),value=JSON.parse(bytes);
if(value.project_info?.project_id!==project||!value.client?.some(c=>c.client_info?.android_client_info?.package_name===pkg))throw Error('Downloaded Firebase configuration identity mismatch');
const path='/home/christz/Documents/Codex/2026-11-08/hatch-pet-home-christz-codex-skills-2/work/mingalar-backend/.private/mingalar-vpstest-google-services.json';
fs.writeFileSync(path,bytes,{mode:0o600});
console.log(JSON.stringify({ok:true,project,packageName:pkg,configFile:path,legitimateFirebaseApp:true,privateKeyCopied:false}));
