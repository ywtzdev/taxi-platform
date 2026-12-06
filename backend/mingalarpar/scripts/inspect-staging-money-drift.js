// SELECT-only provenance check after the user starts testing copied accounts.
// Never repair a balance or silently weaken the immutable-import verifier.
import fs from 'node:fs';
import zlib from 'node:zlib';
import {pool} from '../src/db.js';
if(new URL(process.env.DATABASE_URL).pathname!=='/mingalarpar_staging_import_android')throw new Error('Staging only');
const root=process.argv[2]||'/export';
const rows=c=>zlib.gunzipSync(fs.readFileSync(`${root}/data/${c}.jsonl.gz`)).toString().split('\n').filter(Boolean).map(JSON.parse);
const n=v=>BigInt(Math.trunc(Number(v||0)));
const fields=[['UserAccount','balance'],['UserAccount','customerTripBalance'],['UserAccount','coinBalance'],
  ['AdminCommissionAccountV2','balance'],['AdminCommissionLedgerV2','amount'],['WalletHistory','amount'],['TripRecord','cost'],
  ['TopUpRecord','amount'],['DirectTransferV2','amount'],['CashWithdrawalV2','amount'],['RideOrder','cost']];
const drift=[];
for(const [c,field]of fields) {
  const originals=rows(c),old=new Map(originals.map(r=>[r.$id,r]));
  const current=(await pool.query(`SELECT "$id","${field}" FROM app."${c}" WHERE "$id"=ANY($1)`,[originals.map(r=>r.$id)])).rows;
  if(current.length!==old.size)throw new Error('Original row missing; investigate separately');
  drift.push({collection:c,field,changedRows:current.filter(r=>n(r[field])!==n(old.get(r.$id)[field])).length,
    delta:current.reduce((s,r)=>s+n(r[field])-n(old.get(r.$id)[field]),0n).toString()});
}
const originals=rows('UserAccount'),current=(await pool.query('SELECT "$id","userId",balance,"coinBalance","customerTripBalance" FROM app."UserAccount" WHERE "$id"=ANY($1)',[originals.map(r=>r.$id)])).rows;
const oldAccounts=new Map(originals.map(r=>[r.$id,r]));
const provenance={};
for(const [field,ledger]of [['balance','WalletHistory'],['coinBalance','CoinLedger'],['customerTripBalance','CustomerWalletLedger']]) {
  const newRows=(await pool.query(`SELECT "userId",coalesce(sum(amount),0)::text amount FROM app."${ledger}"
    WHERE NOT("$id"=ANY($1)) AND "userId"=ANY($2) GROUP BY "userId"`,[rows(ledger).map(r=>r.$id),originals.map(r=>r.userId)])).rows;
  const totals=new Map(newRows.map(r=>[r.userId,BigInt(r.amount)]));
  provenance[field]={allOriginalAccountDeltasMatchNewLedger:current.every(r=>n(r[field])-n(oldAccounts.get(r.$id)[field])===(totals.get(r.userId)||0n)),
    ledgerDelta:newRows.reduce((s,r)=>s+BigInt(r.amount),0n).toString()};
}
await pool.end();
console.log(JSON.stringify({readOnly:true,originalRowDrift:drift,newLedgerProvenance:provenance},null,2));
