// One-time conversion of stored raw SHA-256 passcode proofs to argon2id(proof). Logins keep working before,
// during and after (verifyProof accepts both). Never prints credentials. Idempotent: hashed rows are skipped.
//   docker compose run --rm --no-deps migrate node scripts/harden-credentials.js
import {pool} from '../src/db.js';
import {hashProof} from '../src/credentials.js';
const client = await pool.connect();
let left = 0;
try {
  for (const c of ['UserAccount', 'Customer', 'RegistrationRequest']) {
    if (!(await client.query(`SELECT to_regclass($1) t`, [`app."${c}"`])).rows[0].t) continue;
    const rows = (await client.query(`SELECT "$id", passcode FROM app."${c}" WHERE coalesce(passcode,'') <> '' AND passcode NOT LIKE '$argon2id$%'`)).rows;
    let changed = 0;
    for (const row of rows) {
      const hashed = await hashProof(row.passcode);
      await client.query('BEGIN');
      // our own connection name: the external-edit realtime trigger stays quiet
      await client.query(`SET LOCAL application_name = 'callme-core-credential-migration'`);
      // compare-and-set: a passcode changed meanwhile is left alone (its own write is already hashed)
      changed += (await client.query(`UPDATE app."${c}" SET passcode=$3 WHERE "$id"=$1 AND passcode=$2`, [row.$id, row.passcode, hashed])).rowCount;
      await client.query('COMMIT');
    }
    const raw = Number((await client.query(`SELECT count(*) FROM app."${c}" WHERE coalesce(passcode,'') <> '' AND passcode NOT LIKE '$argon2id$%'`)).rows[0].count);
    console.log(`${c}: ${changed} hardened, ${raw} still raw`); left += raw;
  }
} finally { client.release(); await pool.end(); }
process.exit(left ? 1 : 0);
