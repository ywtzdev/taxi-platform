// Set the database console password (asked twice, never shown, never stored in plain text).
//   docker exec -it callme-core-api-1 node scripts/console-password.js
// Writes the argon2 hash to CONSOLE_PASSWORD_FILE (default /run/callme/console-password). Takes effect at once.
import fs from 'node:fs';
import readline from 'node:readline';
import { hash } from '@node-rs/argon2';

const file = process.env.CONSOLE_PASSWORD_FILE || '/run/callme/console-password';
const out = process.argv.includes('--print');   // print the hash instead of writing it (when /run/callme is read-only)
function ask(q) {
  return new Promise((resolve) => {
    const rl = readline.createInterface({ input: process.stdin, output: process.stdout, terminal: true });
    rl._writeToOutput = (s) => { if (s.includes(q)) process.stdout.write(s); };
    rl.question(q, (a) => { rl.close(); process.stdout.write('\n'); resolve(a); });
  });
}
const a = await ask('New console password (min 12 characters): ');
if (a.length < 12) { console.error('Too short: use at least 12 characters.'); process.exit(1); }
const b = await ask('Repeat: ');
if (a !== b) { console.error('The two passwords differ.'); process.exit(1); }
const h = await hash(a, { memoryCost: 19456, timeCost: 2, parallelism: 1 });
if (out) { console.log(h); process.exit(0); }
fs.writeFileSync(file, h + '\n', { mode: 0o600 });
console.log('Console password set (' + file + ').');
