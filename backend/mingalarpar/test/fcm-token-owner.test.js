import test from 'node:test';
import assert from 'node:assert/strict';
import { claimUniqueFcmToken } from '../src/native/fcm-token-owner.js';
import { recipientMessaging } from '../src/push-recipients.js';

process.env.NODE_ENV ||= 'test';
process.env.DATABASE_URL ||= 'postgres://test:test@127.0.0.1:5432/test';
const { rule, shape, REALTIME_COLLECTIONS, Denied } = await import('../src/public/policy.js');

function fakeEmulator({ collections = ['UserAccount', 'Customer'], rows = {} } = {}) {
  const store = new Map(
    collections.map((c) => [c, (rows[c] || []).map((r) => ({ ...r }))])
  );
  const queries = [];
  return {
    schema: new Map(collections.map((c) => [c, {}])),
    store,
    queries,
    async sql(text, params) {
      queries.push({ text, params });
      const m = /UPDATE app\."([^"]+)" SET "fcmToken" = ''/.exec(text);
      assert.ok(m, `unexpected SQL: ${text}`);
      const col = m[1];
      const list = store.get(col) || [];
      const [token, excludeId] = params;
      let rowCount = 0;
      for (const row of list) {
        if (row.fcmToken === token && (!excludeId || row.$id !== excludeId)) {
          row.fcmToken = '';
          rowCount += 1;
        }
      }
      return { rowCount };
    },
  };
}

test('claimUniqueFcmToken clears stale copy on previous account & customer so first push is delivered', async () => {
  const sharedTok = 'fcm-device-token-123';
  const em = fakeEmulator({
    collections: ['UserAccount', 'Customer'],
    rows: {
      UserAccount: [
        { $id: 'u1', userId: '0001', phone: '09111', fcmToken: sharedTok },
        { $id: 'u2', userId: '0002', phone: '09222', fcmToken: '' },
        { $id: 'u3', userId: '0003', phone: '09333', fcmToken: 'other-phone-tok' },
      ],
      Customer: [
        { $id: 'c1', userId: 'C001', phone: '09999', fcmToken: sharedTok },
      ],
    },
  });

  // Account u2 logs in fresh on the phone previously used by u1 and c1.
  const cleared = await claimUniqueFcmToken(em, 'UserAccount', 'u2', { fcmToken: sharedTok });
  assert.equal(cleared, 2);
  em.store.get('UserAccount').find((r) => r.$id === 'u2').fcmToken = sharedTok;

  assert.equal(em.store.get('UserAccount').find((r) => r.$id === 'u1').fcmToken, '');
  assert.equal(em.store.get('Customer').find((r) => r.$id === 'c1').fcmToken, '');
  assert.equal(em.store.get('UserAccount').find((r) => r.$id === 'u3').fcmToken, 'other-phone-tok');

  // Recipient resolution must now uniquely bind sharedTok to u2 (never suppressed).
  const sent = [];
  let suppressed = 0;
  const messaging = recipientMessaging({
    send: async (msg) => { sent.push(msg); return 'ok-id'; },
    onSuppress: () => { suppressed += 1; },
    resolve: async (tokens) => [
      ...em.store.get('UserAccount'),
      ...em.store.get('Customer'),
    ]
      .filter((r) => tokens.includes(r.fcmToken))
      .map((r) => ({ token: r.fcmToken, phone: r.phone, userId: r.userId })),
  });

  const res = await messaging.send({ token: sharedTok, data: { action: 'SYNC_ORDER', orderId: 'ord-1' } });
  assert.equal(res, 'ok-id');
  assert.equal(suppressed, 0);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].data.recipientUserId, '0002');
  assert.equal(sent[0].data.recipientPhone, '09222');
});

test('claimUniqueFcmToken skips absent collections, empty tokens, and non-account collections', async () => {
  const em = fakeEmulator({
    collections: ['UserAccount'],
    rows: { UserAccount: [{ $id: 'u1', fcmToken: 'tok-1' }] },
  });

  assert.equal(await claimUniqueFcmToken(em, 'UserAccount', 'u2', { fcmToken: '' }), 0);
  assert.equal(await claimUniqueFcmToken(em, 'UserAccount', 'u2', { fcmToken: '   ' }), 0);
  assert.equal(await claimUniqueFcmToken(em, 'RideOrder', 'o1', { fcmToken: 'tok-1' }), 0);
  assert.equal(em.queries.length, 0);

  // Only queries existing collections (skips absent Customer table cleanly).
  assert.equal(await claimUniqueFcmToken(em, 'UserAccount', 'u2', { fcmToken: 'tok-1' }), 1);
  assert.equal(em.queries.length, 1);
});

test('DispatchOffer realtime policy scopes to own userId only and exposes minimal signal fields', () => {
  assert.ok(REALTIME_COLLECTIONS.has('DispatchOffer'));
  const driver = { kind: 'user', role: 'driver', userId: '0008', phone: '0979', $id: 'u8' };
  const decision = rule('DispatchOffer').read(driver, { queries: [] });
  const visible = shape([
    { $id: 'o1', orderId: 'ord1', userId: '0008', status: 'OFFERED', distanceMeters: 120, phone: '0979' },
    { $id: 'o2', orderId: 'ord1', userId: '0009', status: 'OFFERED', distanceMeters: 50, phone: '0980' },
  ], decision, driver);
  assert.deepEqual(visible, [{ $id: 'o1', orderId: 'ord1', userId: '0008', status: 'OFFERED' }]);

  assert.throws(() => rule('DispatchOffer').read({ kind: 'anon' }, { queries: [] }), Denied);
  assert.throws(() => rule('DispatchOffer').read({ kind: 'customer', userId: 'C1' }, { queries: [] }), Denied);
});
