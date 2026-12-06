// stdin is protected Appwrite configuration only, never user/wallet/order data.
import {pool} from '../src/db.js';
import {initFunctions,runNative} from '../src/compat/functions.js';
const allowed=['AppSettings','DispatchRuntimeConfig','AppUpdateSettings'];
let input='';for await(const chunk of process.stdin){input+=chunk;if(input.length>1048576)throw new Error('Configuration input too large');}
const config=JSON.parse(input);
if(Object.keys(config).some(c=>!allowed.includes(c)))throw new Error('Unexpected configuration collection');
await initFunctions();
await runNative(async({em,client})=>{
  if((await client.query('SELECT count(*)::int n FROM app."UserAccount"')).rows[0].n)throw new Error('Refuse config bootstrap after account import');
  for(const collection of allowed)for(const document of config[collection]||[]) {
    if((await client.query(`SELECT 1 FROM app."${collection}" WHERE "$id"=$1`,[document.$id])).rowCount)throw new Error('Configuration exists; never overwrite it implicitly');
    const data=Object.fromEntries(Object.entries(document).filter(([k])=>!k.startsWith('$')));
    await em.create(collection,document.$id,data);
  }
});
console.log('Mingalarpar configuration seeded atomically; no accounts/orders/wallets imported.');
const realtime=await import('../src/public/realtime.js');
await realtime.publishWrites([]);await realtime.stopRealtime();
await pool.end();
