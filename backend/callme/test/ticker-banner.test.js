import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

process.env.DATABASE_URL ??= 'postgres://unit:unit@127.0.0.1:5432/unit_test';
process.env.NODE_ENV ??= 'test';

const { check, Denied, REALTIME_COLLECTIONS } = await import('../src/public/policy.js');
const { Emulator, als } = await import('../src/compat/emulator.js');
const {
  TICKER_COLLECTION,
  TICKER_GLOBAL_ID,
  PUBLIC_TICKER_BANNER_HANDLERS,
  TICKER_BANNER_HANDLERS,
  getTickerBanner,
  updateTickerBanner,
  normalizeTickerText,
  codePointLength,
} = await import('../src/native/ticker-banner.js');
const { NATIVE_ACTIONS } = await import('../src/native/index.js');

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const company = path.basename(root);

const TICKER_SCHEMA = {
  attributes: [
    { key: 'enabled', type: 'boolean', required: true, array: false, default: false, status: 'available' },
    { key: 'text', type: 'string', size: 500, required: false, array: false, default: '', status: 'available' },
    { key: 'version', type: 'integer', min: 0, max: 9007199254740991, required: true, array: false, default: 0, status: 'available' },
    { key: 'updatedBy', type: 'string', size: 128, required: false, array: false, default: '', status: 'available' },
    { key: 'updatedAt', type: 'datetime', required: false, array: false, default: null, status: 'available' },
  ],
};

function makeHarness(seed = {}) {
  const createdAt = new Date('2026-12-03T00:00:00.000Z');
  let row = {
    $id: TICKER_GLOBAL_ID,
    $createdAt: createdAt,
    $updatedAt: createdAt,
    enabled: false,
    text: '',
    version: '0', // pg returns bigint columns as strings
    updatedBy: '',
    updatedAt: createdAt,
    ...seed,
  };
  const queries = [];
  const emittedWrites = [];

  const client = {
    async query(arg, paramsArg) {
      const text = typeof arg === 'string' ? arg : arg.text;
      const values = typeof arg === 'string' ? (paramsArg || []) : (arg.values || []);
      queries.push({ text, values });

      if (text.includes('SELECT') && text.includes('app."TickerBannerV1"')) {
        if (!row || values[0] !== TICKER_GLOBAL_ID) return { rowCount: 0, rows: [] };
        return { rowCount: 1, rows: [{ ...row }] };
      }
      if (text.includes('UPDATE "app"."TickerBannerV1"')) {
        if (!row || values[0] !== TICKER_GLOBAL_ID) return { rowCount: 0, rows: [] };
        const setPart = text.slice(text.indexOf('SET ') + 4, text.indexOf(' WHERE'));
        const assignments = setPart.split(',').map((s) => s.trim());
        const next = { ...row, $updatedAt: new Date() };
        for (const a of assignments) {
          const m = /^"([^"]+)"\s*=\s*\$(\d+)$/.exec(a);
          if (!m) continue;
          const col = m[1];
          const val = values[Number(m[2]) - 1];
          next[col] = col === 'version' ? String(val) : col === 'updatedAt' ? new Date(val) : val;
        }
        row = next;
        return { rowCount: 1, rows: [{ ...row }] };
      }
      return { rowCount: 0, rows: [] };
    },
  };

  const em = new Emulator({
    pool: {},
    databaseId: company === 'mingalarpar' ? 'mingalarpartaxi' : 'callmetaxi',
    onWrite: (writes) => emittedWrites.push(...writes),
  });
  const attrs = new Map(TICKER_SCHEMA.attributes.map((a) => [a.key, a]));
  em.schema.set(TICKER_COLLECTION, { attrs, order: [...attrs.keys()] });

  async function runInTx(fn) {
    const reqCtx = { mode: 'request', client, txs: new Map(), writes: [], failed: null, retry: false };
    const result = await als.run(reqCtx, () => fn({ client, em }));
    if (reqCtx.writes.length) em.onWrite(reqCtx.writes);
    return { result, txWrites: reqCtx.writes };
  }

  return {
    getRow: () => ({ ...row }),
    queries,
    emittedWrites,
    runInTx,
  };
}

const actors = {
  anon: { kind: 'anon', role: 'anon', userId: '', phone: '', $id: '' },
  customer: { kind: 'customer', role: 'customer', userId: 'C001', phone: '095550001', $id: 'c1' },
  driver: { kind: 'user', role: 'driver', userId: '0856', phone: '091110001', $id: 'd1' },
  monitor: { kind: 'user', role: 'monitor', userId: 'M001', phone: '092220001', $id: 'm1' },
  admin: { kind: 'user', role: 'Admin', userId: 'A001', phone: '093330001', $id: 'a1' },
  superadmin: { kind: 'user', role: 'SuperAdmin', userId: 'SA01', phone: '094440001', $id: 's1' },
};

test('policy.js allows public read for anon/customer/driver/staff and denies all direct writes without widening AppSettings', () => {
  for (const actor of Object.values(actors)) {
    assert.deepEqual(check('read', TICKER_COLLECTION, actor, { queries: [] }), {});
    for (const op of ['create', 'update', 'delete']) {
      assert.throws(
        () => check(op, TICKER_COLLECTION, actor, { enabled: true, text: 'x' }),
        (e) => e instanceof Denied && e.status === 401
      );
    }
  }
  assert.equal(REALTIME_COLLECTIONS.has(TICKER_COLLECTION), true);
  // AppSettings must stay superadmin-only for direct writes (never widened; policy.js uses normalized lowercase roles).
  const policyAdmin = { ...actors.admin, role: 'admin' };
  const policySuperAdmin = { ...actors.superadmin, role: 'superadmin' };
  assert.throws(() => check('update', 'AppSettings', policyAdmin, {}), (e) => e instanceof Denied);
  assert.throws(() => check('update', TICKER_COLLECTION, policySuperAdmin, {}), (e) => e instanceof Denied);
  assert.doesNotThrow(() => check('update', 'AppSettings', policySuperAdmin, {}));
});

test('TICKER_BANNER_GET works for anon, customer, driver and returns initial seeded state', async () => {
  const h = makeHarness();
  for (const actor of [null, actors.anon, actors.customer, actors.driver]) {
    const { result } = await h.runInTx((ctx) => PUBLIC_TICKER_BANNER_HANDLERS.TICKER_BANNER_GET(ctx, actor, {}));
    assert.equal(result.enabled, false);
    assert.equal(result.text, '');
    assert.equal(result.version, 0);
    assert.equal(result.updatedBy, '');
    assert.equal(result.updatedAt, '2026-12-03T00:00:00.000Z');
  }
});

test('driver, monitor, customer, and anon all get 403 FORBIDDEN on TICKER_BANNER_UPDATE', async () => {
  const h = makeHarness();
  for (const actor of [null, undefined, actors.anon, actors.customer, actors.driver, actors.monitor]) {
    await assert.rejects(
      () => h.runInTx((ctx) => TICKER_BANNER_HANDLERS.TICKER_BANNER_UPDATE(ctx, actor, {
        enabled: true,
        text: 'Unauthorized update',
        expectedVersion: 0,
      })),
      (e) => e.status === 403 && e.publicCode === 'FORBIDDEN'
    );
  }
  assert.equal(h.emittedWrites.length, 0);
  assert.equal(h.getRow().version, '0');
});

test('admin and superadmin can update; writes via em.update emit realtime event; audit logs omit banner text; Off with empty text preserves previous text', async () => {
  const h = makeHarness();
  const logs = [];
  const t1 = new Date('2026-12-03T11:30:00.000Z');
  const t2 = new Date('2026-12-03T11:35:00.000Z');
  const t3 = new Date('2026-12-03T11:40:00.000Z');

  // 1. Admin enables ticker with Myanmar text containing newlines & tabs (normalized to single line).
  const r1 = await h.runInTx((ctx) =>
    updateTickerBanner(
      ctx,
      actors.admin,
      { enabled: true, text: '  ဒီနေ့ည\r\n\tUpdate   လုပ်ရန်ရှိပါသည် \n ', expectedVersion: 0 },
      { now: () => t1, auditLog: (line) => logs.push(line) }
    )
  );
  assert.equal(r1.result.enabled, true);
  assert.equal(r1.result.text, 'ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်');
  assert.equal(r1.result.version, 1);
  assert.equal(r1.result.updatedBy, 'A001');
  assert.equal(r1.result.updatedAt, t1.toISOString());

  // Realtime write event emitted on commit via em.update.
  assert.equal(h.emittedWrites.length, 1);
  assert.equal(h.emittedWrites[0].collection, TICKER_COLLECTION);
  assert.equal(h.emittedWrites[0].type, 'update');
  assert.equal(h.emittedWrites[0].doc.$id, TICKER_GLOBAL_ID);
  assert.equal(h.emittedWrites[0].doc.enabled, true);
  assert.equal(h.emittedWrites[0].doc.text, 'ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်');

  // SELECT ... FOR UPDATE used to serialize concurrent admins.
  assert.ok(h.queries.some((q) => q.text.includes('FOR UPDATE')));

  // Audit line includes who, on/off, length — NEVER the text itself.
  assert.equal(logs.length, 1);
  assert.ok(logs[0].includes('actor=A001'));
  assert.ok(logs[0].includes('enabled=true'));
  assert.ok(logs[0].includes(`length=${codePointLength('ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်')}`));
  assert.equal(logs[0].includes('Update'), false);
  assert.equal(logs[0].includes('ဒီနေ့ည'), false);

  // 2. SuperAdmin turns Off with empty text -> previous text is preserved so turning On restores it.
  const r2 = await h.runInTx((ctx) =>
    updateTickerBanner(
      ctx,
      actors.superadmin,
      { enabled: false, text: '', expectedVersion: 1 },
      { now: () => t2, auditLog: (line) => logs.push(line) }
    )
  );
  assert.equal(r2.result.enabled, false);
  assert.equal(r2.result.text, 'ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်');
  assert.equal(r2.result.version, 2);
  assert.equal(r2.result.updatedBy, 'SA01');
  assert.equal(r2.result.updatedAt, t2.toISOString());
  assert.equal(h.emittedWrites.length, 2);
  assert.equal(h.emittedWrites[1].doc.enabled, false);

  // 3. SuperAdmin updates with new text and turns On again.
  const r3 = await h.runInTx((ctx) =>
    updateTickerBanner(
      ctx,
      actors.superadmin,
      { enabled: true, text: 'မနက်ဖြန် ၉ နာရီ စစ်ဆေးမှုရှိပါသည်', expectedVersion: 2 },
      { now: () => t3, auditLog: (line) => logs.push(line) }
    )
  );
  assert.equal(r3.result.enabled, true);
  assert.equal(r3.result.text, 'မနက်ဖြန် ၉ နာရီ စစ်ဆေးမှုရှိပါသည်');
  assert.equal(r3.result.version, 3);
  assert.equal(h.emittedWrites.length, 3);

  // Anon read reflects the latest state.
  const readAfter = await h.runInTx((ctx) => getTickerBanner(ctx));
  assert.deepEqual(readAfter.result, r3.result);
});

test('validation rejects 201 code points, empty+on, control chars, bad types, and accepts 200 code points including emoji and Myanmar', async () => {
  const h = makeHarness();

  // Newline/CR/tab normalization helper.
  assert.equal(normalizeTickerText('a\r\nb\tc   d'), 'a b c d');
  assert.equal(normalizeTickerText('  \n\t  '), '');

  // 200 Unicode code points (including astral emoji surrogate pairs) -> allowed.
  const emoji200 = '🚕'.repeat(200);
  assert.equal(codePointLength(emoji200), 200);
  const ok200 = await h.runInTx((ctx) =>
    updateTickerBanner(
      ctx,
      actors.admin,
      { enabled: true, text: emoji200, expectedVersion: 0 },
      { auditLog: () => {} }
    )
  );
  assert.equal(ok200.result.text, emoji200);
  assert.equal(ok200.result.version, 1);

  // 201 chars (ASCII, Myanmar, and emoji) -> rejected 400 TICKER_TEXT_TOO_LONG.
  for (const tooLong of ['a'.repeat(201), 'က'.repeat(201), '🚕'.repeat(201)]) {
    await assert.rejects(
      () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: true, text: tooLong, expectedVersion: 1 }, { auditLog: () => {} })),
      (e) => e.status === 400 && e.publicCode === 'TICKER_TEXT_TOO_LONG'
    );
  }

  // Empty + enabled=true (including whitespace/newline-only) -> rejected 400 TICKER_TEXT_REQUIRED.
  for (const emptyText of ['', '   ', '\r\n\t  ', null, undefined]) {
    await assert.rejects(
      () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: true, text: emptyText, expectedVersion: 1 }, { auditLog: () => {} })),
      (e) => e.status === 400 && e.publicCode === 'TICKER_TEXT_REQUIRED'
    );
  }

  // Control characters (NUL, BEL, ESC, DEL, NEL) -> rejected 400 TICKER_TEXT_INVALID.
  for (const bad of ['hello\u0000world', 'bell\u0007', 'esc\u001B[31m', 'del\u007F', 'c1\u0085x']) {
    await assert.rejects(
      () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: true, text: bad, expectedVersion: 1 }, { auditLog: () => {} })),
      (e) => e.status === 400 && e.publicCode === 'TICKER_TEXT_INVALID'
    );
  }

  // Invalid enabled or expectedVersion -> rejected 400.
  await assert.rejects(
    () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: 'true', text: 'hi', expectedVersion: 1 }, { auditLog: () => {} })),
    (e) => e.status === 400 && e.publicCode === 'TICKER_ENABLED_INVALID'
  );
  await assert.rejects(
    () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: true, text: 'hi', expectedVersion: -1 }, { auditLog: () => {} })),
    (e) => e.status === 400 && e.publicCode === 'TICKER_VERSION_INVALID'
  );
  await assert.rejects(
    () => h.runInTx((ctx) => updateTickerBanner(ctx, actors.admin, { enabled: true, text: 'hi', expectedVersion: '1' }, { auditLog: () => {} })),
    (e) => e.status === 400 && e.publicCode === 'TICKER_VERSION_INVALID'
  );
});

test('stale expectedVersion returns 409 TICKER_VERSION_CONFLICT so two admins never silently overwrite each other', async () => {
  const h = makeHarness();

  // Admin 1 saves version 0 -> 1.
  const first = await h.runInTx((ctx) =>
    updateTickerBanner(ctx, actors.admin, { enabled: true, text: 'Admin 1 notice', expectedVersion: 0 }, { auditLog: () => {} })
  );
  assert.equal(first.result.version, 1);

  // Admin 2 tries to save with stale expectedVersion 0 -> 409 TICKER_VERSION_CONFLICT.
  await assert.rejects(
    () => h.runInTx((ctx) =>
      updateTickerBanner(ctx, actors.superadmin, { enabled: true, text: 'Admin 2 overwrite', expectedVersion: 0 }, { auditLog: () => {} })
    ),
    (e) => e.status === 409 && e.publicCode === 'TICKER_VERSION_CONFLICT'
  );

  // First admin's notice remains untouched and no extra realtime event was emitted.
  assert.equal(h.getRow().text, 'Admin 1 notice');
  assert.equal(h.getRow().version, '1');
  assert.equal(h.emittedWrites.length, 1);
});

test('actions are registered in native/index.js, TickerBannerV1 is in emulator list-cache, and migration seeds global row', () => {
  assert.equal(NATIVE_ACTIONS.has('TICKER_BANNER_GET'), true);
  assert.equal(NATIVE_ACTIONS.has('TICKER_BANNER_UPDATE'), true);

  const emulatorSrc = fs.readFileSync(path.join(root, 'src/compat/emulator.js'), 'utf8');
  assert.match(emulatorSrc, /const CACHED = new Set\(\[[^\]]*'TickerBannerV1'/);

  const migrationFiles = fs.readdirSync(path.join(root, 'migrations')).filter((f) => f.endsWith('_ticker_banner.sql'));
  assert.equal(migrationFiles.length, 1);
  const sql = fs.readFileSync(path.join(root, 'migrations', migrationFiles[0]), 'utf8');
  assert.match(sql, /CREATE TABLE IF NOT EXISTS app\."TickerBannerV1"/);
  assert.match(sql, /VALUES \('global', now\(\), now\(\), false, '', 0, '', now\(\)\)/);
  assert.match(sql, /callme_cache_gen/);
  assert.match(sql, /callme_rt_external/);
  assert.match(sql, /GRANT SELECT, INSERT, UPDATE ON app\."TickerBannerV1"/);
});
