import readline from 'node:readline';
const database=process.argv[2];
if(!/^mingalarpar(?:_test)?$/.test(database||''))throw new Error('Unsupported backup database');
const url=new URL(process.env.DATABASE_URL);url.pathname='/'+database;process.env.DATABASE_URL=url.toString();
const {pool}=await import('../src/db.js');
const client=await pool.connect();
try{
  await client.query('BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY');
  const snapshot=(await client.query('SELECT pg_export_snapshot() id')).rows[0].id;
  process.stdout.write(snapshot+'\n');
  const rl=readline.createInterface({input:process.stdin});
  await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('Snapshot holder timed out')),120000);rl.once('line',()=>{clearTimeout(timer);resolve();});rl.once('close',()=>{clearTimeout(timer);resolve();});});
  rl.close();
}finally{await client.query('ROLLBACK');client.release();await pool.end();}
