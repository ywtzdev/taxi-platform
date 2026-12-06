// Controlled synthetic fixture only; no copied account is changed.
import {pool} from '../src/db.js';
import {initFunctions,runNative} from '../src/compat/functions.js';
import {verifyProof} from '../src/credentials.js';
if(new URL(process.env.DATABASE_URL).pathname!=='/mingalarpar_staging_import_android' || process.env.PUSH_DELIVERY_ENABLED!=='false')
  throw new Error('Synthetic fixture requires isolated staging with real pushes OFF');
let input='';for await(const chunk of process.stdin){input+=chunk;if(input.length>4096)throw new Error('Fixture input too large');}
const fixture=JSON.parse(input);
if(!/^099999\d{5}$/.test(fixture.phone)||!/^[a-f0-9]{64}$/.test(fixture.proof))throw new Error('Invalid synthetic fixture');
await initFunctions();
const result=await runNative(async({client,em})=>{
  await client.query("SELECT pg_advisory_xact_lock(hashtext('android-staging-synthetic-admin'))");
  const existing=await client.query('SELECT "$id" FROM app."UserAccount" WHERE phone=$1 OR "$id"=$2',[fixture.phone,'stg_android_admin']);
  if(existing.rowCount){
    if(existing.rowCount!==1||existing.rows[0].$id!=='stg_android_admin')throw new Error('Synthetic fixture conflicts with copied data');
    const old=await em.get('UserAccount','stg_android_admin');
    if(old.name!=='STAGING ONLY ADMIN'||!await verifyProof(old.passcode,fixture.proof))throw new Error('Synthetic fixture identity changed');
    return {created:false};
  }
  const used=new Set((await client.query('SELECT "userId" FROM app."UserAccount"')).rows.map(r=>r.userId));
  const id=Array.from({length:999},(_,i)=>String(9000+i)).find(x=>!used.has(x));
  if(!id)throw new Error('No unused synthetic numeric ID available');
  await em.create('UserAccount','stg_android_admin',{phone:fixture.phone,passcode:fixture.proof,role:'SuperAdmin',
    userId:id,name:'STAGING ONLY ADMIN',firstLogin:false,balance:0,coinBalance:0,customerTripBalance:0,
    vehicleClass:'FIELDER',bannedUntil:0,fcmToken:''});
  return {created:true};
});
await pool.end();console.log(JSON.stringify({syntheticAdmin:true,...result}));
// The realtime publisher owns a separate pg connection; this short-lived fixture
// command has already committed and must not wait on a background hint connection.
process.exit(0);
