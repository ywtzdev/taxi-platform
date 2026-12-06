// Print aggregate verification metadata, never individual customer records.
import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
const arg=name=>{const i=process.argv.indexOf(name);return i<0?null:process.argv[i+1];};
const database=arg('--database')||'mingalarpar';
if(!/^mingalarpar(?:_test|_load_test|_staging_import(?:_[a-z0-9]+)?|_restore_test_[0-9]+)?$/.test(database))throw new Error('Unsupported verification database');
const url=new URL(process.env.DATABASE_URL);url.pathname='/'+database;process.env.DATABASE_URL=url.toString();
const snapshot=arg('--snapshot');if(snapshot && !/^[A-Fa-f0-9-]+$/.test(snapshot))throw new Error('Invalid snapshot ID');
const {pool}=await import('../src/db.js');
const client=await pool.connect();
const report={database,collections:{},money:{},files:{}};
const qi=s=>'"'+String(s).replaceAll('"','""')+'"';
try{
  await client.query('BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY');
  if(snapshot)await client.query(`SET TRANSACTION SNAPSHOT '${snapshot}'`);
  const cols=(await client.query('SELECT collection,schema FROM app._schema ORDER BY collection')).rows;
  const sums={UserAccount:['balance','customerTripBalance','coinBalance'],AdminCommissionAccountV2:['balance','lifetimeEarned','lifetimeCleared'],
    WalletHistory:['amount'],CustomerWalletLedger:['amount'],CoinLedger:['amount'],TripRecord:['cost'],TopUpRecord:['amount']};
  for(const {collection:c,schema}of cols){
    report.collections[c]=Number((await client.query(`SELECT count(*) n FROM app.${qi(c)}`)).rows[0].n);
    for(const f of sums[c]||[])if(schema.attributes.some(a=>a.key===f))report.money[`${c}.${f}`]=(await client.query(`SELECT coalesce(sum(${qi(f)}),0)::text n FROM app.${qi(c)}`)).rows[0].n;
  }
  for(const f of (await client.query('SELECT bucket,id,sha256 FROM app._files WHERE deleted_at IS NULL ORDER BY bucket,id')).rows){
    report.files[`${f.bucket}/${f.id}`]=f.sha256;
    if(process.argv.includes('--check-files')){
      if(!/^[A-Za-z0-9._-]+$/.test(f.bucket)||!/^[A-Za-z0-9._-]+$/.test(f.id)||[f.bucket,f.id].includes('..'))throw new Error('Unsafe media metadata');
      const bytes=await fs.readFile(path.join(arg('--media-root')||'/data/storage',f.bucket,f.id));
      if(crypto.createHash('sha256').update(bytes).digest('hex')!==f.sha256)throw new Error('Media checksum mismatch');
    }
  }
  await client.query('COMMIT');process.stdout.write(JSON.stringify(report)+'\n');
}finally{client.release();await pool.end();}
