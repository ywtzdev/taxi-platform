// Aggregate-only verification after migration; no copied account is logged or modified.
import fs from 'node:fs';
import zlib from 'node:zlib';
import crypto from 'node:crypto';
import {pool} from '../src/db.js';
import {verifyProof} from '../src/credentials.js';
import {importedProof} from '../src/imported-proof.js';
if(new URL(process.env.DATABASE_URL).pathname!=='/mingalarpar_staging_import_android')throw new Error('Staging database required');
const root=process.argv[2]||'/export';
const rows=c=>zlib.gunzipSync(fs.readFileSync(root+'/data/'+c+'.jsonl.gz')).toString().split('\n').filter(Boolean).map(s=>JSON.parse(s));
let credentialsVerified=0;
for(const collection of ['UserAccount','RegistrationRequest']){
  const source=rows(collection),step=Math.max(1,Math.floor(source.length/12));
  for(let i=0;i<source.length;i+=step){
    const stored=(await pool.query(`SELECT passcode FROM app."${collection}" WHERE "$id"=$1`,[source[i].$id])).rows[0];
    if(!stored||!await verifyProof(stored.passcode,importedProof(source[i].passcode)))throw new Error('Imported credential mismatch');
    credentialsVerified++;
  }
}
const locks=rows('VehicleClassLockV1');
const stored=new Map((await pool.query('SELECT * FROM app."VehicleClassLockV1" WHERE "$id"=ANY($1)',[locks.map(r=>r.$id)])).rows.map(r=>[r.$id,r]));
for(const original of locks)for(const key of ['userAccountId','userId','phone','vehicleClass','lockedAt','source']){
  if((stored.get(original.$id)?.[key]??null)!==(original[key]??null))throw new Error('Vehicle lock value changed during type correction');
}
const fields=[['UserAccount','balance'],['UserAccount','customerTripBalance'],['UserAccount','coinBalance'],
  ['AdminCommissionAccountV2','balance'],['AdminCommissionLedgerV2','amount'],['WalletHistory','amount'],['TripRecord','cost'],
  ['TopUpRecord','amount'],['DirectTransferV2','amount'],['CashWithdrawalV2','amount'],['RideOrder','cost']];
for(const [collection,field]of fields){
  const source=rows(collection),expected=source.reduce((s,r)=>s+BigInt(Math.trunc(Number(r[field]||0))),0n);
  const actual=(await pool.query(`SELECT coalesce(sum("${field}"),0)::text n FROM app."${collection}" WHERE "$id"=ANY($1)`,[source.map(r=>r.$id)])).rows[0].n;
  if(BigInt(actual)!==expected)throw new Error('Original imported money totals changed');
}
const manifest=fs.readFileSync(root+'/files/manifest.jsonl','utf8').split('\n').filter(Boolean).map(s=>JSON.parse(s));
for(const file of manifest){
  const data=fs.readFileSync(process.env.STORAGE_DIR+'/'+file.bucket+'/'+file.id);
  if(crypto.createHash('sha256').update(data).digest('hex')!==file.sha256)throw new Error('Imported media checksum mismatch');
}
await pool.end();console.log(JSON.stringify({originalCredentialSamplesVerified:credentialsVerified,vehicleLocksPreserved:locks.length,
  originalMoneyTotalsUnchanged:fields.length,mediaChecksumsVerified:manifest.length}));
