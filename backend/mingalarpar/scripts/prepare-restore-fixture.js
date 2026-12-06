// Recreate the synthetic media fixture in the backup volume, never real media.
import fs from 'node:fs/promises';
import crypto from 'node:crypto';
const url=new URL(process.env.DATABASE_URL);url.pathname='/mingalarpar_test';process.env.DATABASE_URL=url.toString();
const {pool}=await import('../src/db.js');
const bytes=Buffer.from([255,216,255,217]);
const sha=crypto.createHash('sha256').update(bytes).digest('hex');
const rows=(await pool.query('SELECT bucket,id,sha256 FROM app._files WHERE deleted_at IS NULL')).rows;
for(const row of rows){
  if(row.bucket!=='pickup_media_bucket'||row.id!=='private-file'||row.sha256!==sha)throw new Error('Unexpected restore fixture; refusing to overwrite any media');
  await fs.mkdir('/data/storage/pickup_media_bucket',{recursive:true});
  const file='/data/storage/pickup_media_bucket/private-file';
  try{await fs.writeFile(file,bytes,{flag:'wx'});}catch(e){if(e.code!=='EEXIST')throw e;}
  if(crypto.createHash('sha256').update(await fs.readFile(file)).digest('hex')!==sha)throw new Error('Existing media is not this fixture');
}
await pool.end();console.log('Synthetic restore media fixture verified.');
