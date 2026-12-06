// Test-fixture cleanup only. Never accepts an arbitrary account or production DB.
import fs from 'node:fs';
import {pool} from '../src/db.js';
import {verifyProof} from '../src/credentials.js';
if(new URL(process.env.DATABASE_URL).pathname!=='/mingalarpar_staging_import_android')throw new Error('Isolated staging required');
const input=JSON.parse(fs.readFileSync(0,'utf8'));
if(input.phone!=='09999900002')throw new Error('Only the synthetic Android driver is in scope');
const rows=await pool.query('SELECT "$id",name,passcode FROM app."UserAccount" WHERE phone=$1',[input.phone]);
if(rows.rowCount!==1||!String(rows.rows[0].name).startsWith('STAGING ONLY ')||!await verifyProof(rows.rows[0].passcode,input.proof))
  throw new Error('Synthetic fixture identity/proof mismatch');
const client=await pool.connect();
try {
  await client.query('BEGIN');
  for(const table of ['LegacySessionV2','CustomerSession'])await client.query(`UPDATE app."${table}" SET revoked=true WHERE "accountDocumentId"=$1 AND revoked IS DISTINCT FROM true`,[rows.rows[0].$id]);
  await client.query('COMMIT');
} catch(error) { await client.query('ROLLBACK');throw error; }
finally { client.release();await pool.end(); }
console.log('Synthetic driver test sessions revoked; no imported accounts changed');
