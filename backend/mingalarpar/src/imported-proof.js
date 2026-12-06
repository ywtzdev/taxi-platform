import crypto from 'node:crypto';
// Old clients accepted either SHA-256 text (case-insensitive) or numeric plaintext.
export function importedProof(value) {
  const text=String(value??'').trim();
  if(/^[a-f0-9]{64}$/i.test(text))return text.toLowerCase();
  if(/^\d{6,63}$/.test(text))return crypto.createHash('sha256').update(text).digest('hex');
  if(text.startsWith('$argon2id$'))return text;
  throw new Error('Unknown imported credential format; quarantine and review required');
}
