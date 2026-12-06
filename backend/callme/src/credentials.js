import {hash,verify,Algorithm} from '@node-rs/argon2';
import crypto from 'node:crypto';
const safeHash=/^\$argon2id\$v=19\$m=19456,t=2,p=1\$/;
export async function hashProof(proof) {
  if(typeof proof!=='string'||!proof.length||proof.length>256)throw new Error('Invalid credential proof');
  if(safeHash.test(proof))return proof;
  return hash(proof,{algorithm:Algorithm.Argon2id,memoryCost:19456,timeCost:2,parallelism:1});
}
export async function verifyProof(stored,proof) {
  if(typeof stored!=='string'||typeof proof!=='string'||proof.length>256)return false;
  if(stored.startsWith('$argon2'))return safeHash.test(stored) && verify(stored,proof).catch(()=>false);
  // Imported legacy proofs are accepted only for migration; convert them before
  // cutover with scripts/hash-imported-credentials.js.
  const a=Buffer.from(stored),b=Buffer.from(proof);
  return a.length===b.length && crypto.timingSafeEqual(a,b);
}
// Equalises login timing for phone numbers that have no account: verify the proof
// against a throw-away Argon2id hash so "unknown phone" costs the same as "wrong passcode".
let dummyHash;
export async function verifyAgainstDummy(proof) {
  // A failed hash is not cached (next login retries it) and never turns "unknown phone" into a 500.
  dummyHash ??= hash(crypto.randomBytes(24).toString('hex'),{algorithm:Algorithm.Argon2id,memoryCost:19456,timeCost:2,parallelism:1})
    .catch(()=>{dummyHash=undefined;return null;});
  const stored=await dummyHash;
  if(stored)await verifyProof(stored, typeof proof==='string'?proof.slice(0,256):'').catch(()=>false);
  return false;
}
