// Unit test (no database): an unknown phone at login answers like a wrong passcode
// (401 AUTH_FAILED after an Argon2 verify), so login cannot enumerate registered phones.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { verifyAgainstDummy, hashProof, verifyProof } from '../src/credentials.js';
import { buildLegacyExports } from '../scripts/legacy-exports.js';

test('verifyAgainstDummy always fails and costs about one Argon2 verify', async () => {
  const stored = await hashProof('real-proof');
  await verifyAgainstDummy('warm-up');
  let t = process.hrtime.bigint();
  assert.equal(await verifyAgainstDummy('anything'), false);
  const dummyMs = Number(process.hrtime.bigint() - t) / 1e6;
  t = process.hrtime.bigint();
  assert.equal(await verifyProof(stored, 'wrong'), false);
  const realMs = Number(process.hrtime.bigint() - t) / 1e6;
  assert.ok(dummyMs > realMs / 4, `dummy ${dummyMs}ms vs real ${realMs}ms`);
  assert.equal(await verifyAgainstDummy(undefined), false);
});

test('business-ops login maps "no account" to AUTH_FAILED and keeps real duplicates as 409', () => {
  buildLegacyExports();
  const src = fs.readFileSync(new URL('../legacy/business-ops/main.exports.js', import.meta.url), 'utf8');
  const start = src.indexOf('async function canonicalAuthAccount(api, phone, passcodeProof) {');
  assert.ok(start >= 0, 'patched canonicalAuthAccount missing');
  const body = src.slice(start, src.indexOf('\n}', start));
  assert.match(body, /__docs\.length === 0\) \{\n\s+await __verifyAgainstDummy\(passcodeProof\);\n\s+throw new ClientError\("Login proof is invalid", 401, "AUTH_FAILED"\)/);
  assert.match(body, /"IDENTITY_AMBIGUOUS"/);
  assert.match(src, /const account = await canonicalAuthAccount\(api, phone, passcodeProof\);/);
});
