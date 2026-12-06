// Run after an approved data import and before cutover. Never prints credentials.
import {pool} from '../src/db.js';
import {hashProof} from '../src/credentials.js';
import {importedProof} from '../src/imported-proof.js';
if(!/^mingalarpar_(?:test|staging_import(?:_[a-z0-9]+)?)$/.test(new URL(process.env.DATABASE_URL).pathname.slice(1)))
  throw new Error('Credential migration is restricted to staging/test databases');
for(const c of ['UserAccount','RegistrationRequest']) {
  let changed=0;
  for(const row of (await pool.query(`SELECT "$id",passcode FROM app."${c}" WHERE passcode IS NOT NULL AND passcode NOT LIKE '$argon2id$%'`)).rows) {
    const hash=await hashProof(importedProof(row.passcode));
    changed+=(await pool.query(`UPDATE app."${c}" SET passcode=$3 WHERE "$id"=$1 AND passcode=$2`,[row.$id,row.passcode,hash])).rowCount;
  }
  console.log(`${c}: ${changed} credential proofs hardened`);
}
await pool.end();
