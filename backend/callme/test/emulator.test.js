// Appwrite semantics the original code relies on, checked directly against the emulator.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { pool } from '../src/db.js';
import { Emulator, als } from '../src/compat/emulator.js';

let em;
const q = (method, attribute, values) => JSON.stringify({ method, ...(attribute !== undefined ? { attribute } : {}), ...(values !== undefined ? { values: [].concat(values) } : {}) });
before(async () => {
  await pool.query('DROP SCHEMA IF EXISTS app CASCADE; CREATE SCHEMA app');
  await pool.query(`CREATE TABLE app."_schema" (collection text PRIMARY KEY, schema jsonb NOT NULL);
    CREATE TABLE app."_files" (bucket text, id text, name text, mime text, size bigint, sha256 text, created_at timestamptz DEFAULT now(), PRIMARY KEY (bucket, id));
    CREATE TABLE app."Item" ("$id" text PRIMARY KEY, "$createdAt" timestamptz, "$updatedAt" timestamptz, n bigint, s text, tags text[], flag boolean DEFAULT false);
    CREATE UNIQUE INDEX item_s ON app."Item" (s);`);
  await pool.query(`INSERT INTO app."_schema" VALUES ('Item', $1)`, [{ attributes: [
    { key: 'n', type: 'integer', required: true, min: 0, max: 1000000 }, { key: 's', type: 'string', size: 10 },
    { key: 'tags', type: 'string', array: true, size: 20 }, { key: 'flag', type: 'boolean', default: false }] }]);
  em = await new Emulator({ pool }).load();
  for (let i = 0; i < 60; i++) await em.create('Item', `i${String(i).padStart(3, '0')}`, { n: i % 7, s: `s${i}`, tags: i % 2 ? ['odd'] : ['even'] });
});
after(() => pool.end());

test('defaults, required, unknown attribute, size, range, type', async () => {
  assert.equal((await em.get('Item', 'i000')).flag, false);
  await assert.rejects(em.create('Item', 'x1', { s: 'a' }), /Missing required attribute "n"/);
  await assert.rejects(em.create('Item', 'x1', { n: 1, zzz: 1 }), /Unknown attribute: "zzz"/);
  await assert.rejects(em.create('Item', 'x1', { n: 1, s: 'x'.repeat(11) }), /no longer than 10/);
  await assert.rejects(em.create('Item', 'x1', { n: -1 }), /valid range/);
  await assert.rejects(em.create('Item', 'x1', { n: 1.5 }), /valid integer/);
  await assert.rejects(em.update('Item', 'i000', { n: 'one' }), /valid integer/);
});

test('duplicate id and unique index -> 409; missing -> 404', async () => {
  await assert.rejects(em.create('Item', 'i000', { n: 1 }), (e) => e.status === 409);
  await assert.rejects(em.create('Item', 'zz', { n: 1, s: 's1' }), (e) => e.status === 409);
  await assert.rejects(em.get('Item', 'nope'), (e) => e.status === 404);
  await assert.rejects(em.update('Item', 'nope', { n: 1 }), (e) => e.status === 404);
  await assert.rejects(em.delete('Item', 'nope'), (e) => e.status === 404);
});

test('default limit 25, filters, array equal, ordering, offset', async () => {
  assert.equal((await em.list('Item', [])).docs.length, 25);
  const eq = await em.list('Item', [q('equal', 'n', [3, 4]), q('limit', undefined, 100)]);
  assert.ok(eq.docs.every((d) => [3, 4].includes(d.n)));
  assert.equal((await em.list('Item', [q('equal', 'tags', 'odd'), q('limit', undefined, 100)])).docs.length, 30);
  const desc = await em.list('Item', [q('orderDesc', 'n'), q('limit', undefined, 3)]);
  assert.deepEqual(desc.docs.map((d) => d.n), [6, 6, 6]);
  const page2 = await em.list('Item', [q('orderAsc', '$id'), q('limit', undefined, 5), q('offset', undefined, 5)]);
  assert.equal(page2.docs[0].$id, 'i005');
});

test('cursor pagination visits every document exactly once (asc and desc, with ties)', async () => {
  for (const dir of ['orderAsc', 'orderDesc']) {
    const seen = []; let cursor = null;
    for (;;) {
      const qs = [q(dir, 'n'), q('limit', undefined, 7)]; if (cursor) qs.push(q('cursorAfter', undefined, cursor));
      const { docs } = await em.list('Item', qs);
      seen.push(...docs.map((d) => d.$id)); if (docs.length < 7) break; cursor = docs.at(-1).$id;
    }
    assert.equal(seen.length, 60); assert.equal(new Set(seen).size, 60);
  }
});

test('select keeps system fields; count is exact', async () => {
  const { docs, where, params } = await em.list('Item', [q('select', undefined, ['n']), q('equal', 'n', 0), q('limit', undefined, 100)]);
  assert.deepEqual(Object.keys(docs[0]).filter((k) => !k.startsWith('$')), ['n']);
  assert.equal(await em.count('Item', where, params), docs.length);
});

test('transactions: rollback undoes staged work, commit keeps it, increments honour bounds', async () => {
  const client = await pool.connect();
  const ctx = { mode: 'request', client, txs: new Map(), writes: [] };
  await client.query('BEGIN');
  await als.run(ctx, async () => {
    const t1 = await em.txCreate();
    await em.txStage(t1.$id, [{ action: 'update', collectionId: 'Item', documentId: 'i001', data: { n: 999 } }]);
    assert.equal((await em.get('Item', 'i001')).n, 999, 'visible inside the transaction');
    await em.txFinish(t1.$id, false);
    assert.equal((await em.get('Item', 'i001')).n, 1, 'rolled back');
    const t2 = await em.txCreate();
    await em.txStage(t2.$id, [{ action: 'create', collectionId: 'Item', documentId: 'new1', data: { n: 5 } }]);
    await em.txFinish(t2.$id, true);
    await assert.rejects(em.txFinish(t2.$id, true), (e) => e.status === 404, 'finished tx cannot be reused');
  });
  await client.query('COMMIT'); client.release();
  assert.equal((await em.get('Item', 'new1')).n, 5);
  assert.equal((await em.increment('Item', 'new1', 'n', -5, { min: 0 })).n, 0);
  await assert.rejects(em.increment('Item', 'new1', 'n', -1, { min: 0 }), (e) => e.status === 400, 'never below min');
});
