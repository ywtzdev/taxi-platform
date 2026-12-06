// Schema/config-only bootstrap into a NEW isolated database; never a data migration.
import fs from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import os from 'node:os';
import {pool} from '../src/db.js';
import {assertTestingIsolation} from '../src/testing-isolation.js';
import {importExport} from './import-appwrite.js';
import {Emulator} from '../src/compat/emulator.js';

assertTestingIsolation(process.env);
if(process.env.DEPLOYMENT_KIND!=='testing'||process.env.CALLME_TESTING_BOOTSTRAP!=='true')
  throw new Error('Explicit Testing bootstrap authorization is required');
try {
  const identity=await pool.query("SELECT current_database() AS name,to_regnamespace('app') AS app");
  if(identity.rows[0].name!=='callme_testing'||identity.rows[0].app)
    throw new Error('Refuse to bootstrap an existing schema or a different database');
  if(fs.existsSync('/bootstrap/qa-accounts.json'))throw new Error('QA credentials already exist; refuse overwrite');
  const schema=JSON.parse(fs.readFileSync('/bootstrap/schema.json','utf8'));
  const settings=JSON.parse(fs.readFileSync('/bootstrap/app-settings.json','utf8'));
  if(!Array.isArray(schema)||schema.length<30||!Array.isArray(settings)||settings.length!==1)
    throw new Error('Expected live schema metadata and exactly one AppSettings configuration');
  const dir=fs.mkdtempSync(path.join(os.tmpdir(),'callme-testing-schema-'));
  fs.mkdirSync(path.join(dir,'schema'));fs.mkdirSync(path.join(dir,'data'));
  for(const item of schema){
    if(!/^[A-Za-z0-9_]+$/.test(item.id))throw new Error('Invalid schema collection ID');
    fs.writeFileSync(path.join(dir,'schema',item.id+'.json'),JSON.stringify(item));
  }
  const imported=await importExport(dir,{log:()=>{}});
  if(!imported.ok)throw new Error('Schema reconciliation failed');
  const em=await new Emulator({pool,databaseId:'callmetaxi',storageDir:'/data/storage',buckets:['pickup_media_bucket'],onWrite:()=>{}}).load();
  const row=settings[0],allowed=em.col('AppSettings').attrs;
  const data=Object.fromEntries(Object.entries(row).filter(([key])=>allowed.has(key)&&!/(?:secret|password|api.?key|token)/i.test(key)));
  await em.create('AppSettings',row.$id||'settings',data);
  await em.create('AdminCommissionAccountV2','global',{balance:0,lifetimeEarned:0,lifetimeCleared:0,updatedAt:0,lastLedgerAt:0});
  const accounts=[];
  for(const [id,role,phone,userId,balance] of [
    ['qa-superadmin','SuperAdmin','09990000001','9901',0],
    ['qa-driver','Driver','09990000002','9902',50000]]){
    const pin=String(crypto.randomInt(1000,10000));
    await em.create('UserAccount',id,{phone,userId,role,name:'TEST ONLY '+role,
      passcode:crypto.createHash('sha256').update(pin).digest('hex'),balance,cashWallet:0,bannedUntil:0,fcmToken:'',currentDeviceId:''});
    accounts.push({role,phone,userId,pin});
  }
  await em.create('DriverProfile','qa-driver-profile',{phone:'09990000002',name:'TEST ONLY Driver',carNo:'QA-0001',carType:'Probox',hasCng:false});
  fs.writeFileSync('/bootstrap/qa-accounts.json',JSON.stringify({testingOnly:true,publiclyExposed:false,
    endpoint:'https://callme.kaitykoko.net/v1',accounts},null,2)+'\n',{mode:0o600,flag:'wx'});
  console.log(JSON.stringify({ok:true,database:'callme_testing',schemaCollections:schema.length,
    copiedProductionAccounts:0,copiedOrders:0,pushDelivery:false,syntheticAccounts:accounts.length}));
} finally {await pool.end();}
