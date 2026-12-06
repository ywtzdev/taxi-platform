import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildLegacyExports } from '../scripts/legacy-exports.js';
import { recipientMessaging } from '../src/push-recipients.js';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const company = path.basename(root);

test('buildLegacyExports builds push-events runtime with all push-delivery reliability invariants', () => {
  buildLegacyExports();
  const runtimePath = company === 'mingalarpar'
    ? path.join(root, 'legacy/push-events/main.js.runtime.js')
    : path.join(root, 'legacy/push-events/main.runtime.js');
  const src = fs.readFileSync(runtimePath, 'utf8');

  // 1. Customer & Staff ORDER_ACCEPTED audience merged on DISTANCE orders.
  assert.match(src, /loadDirectUsers\(databases,\s*\{\s*phones:\s*\[text\(document\.createdBy\)\],\s*userIds:\s*\[text\(document\.creatorId\)\]/);
  assert.match(src, /loadStaffUsers\(databases\)/);

  // 2. ORDER_FROZEN and ORDER_CANCELLED carry creatorPhone & creatorId for Android Customer ownOrder gate.
  assert.match(src, /action:\s*"ORDER_FROZEN"[\s\S]{0,160}creatorPhone,/);
  assert.match(src, /action:\s*"ORDER_CANCELLED"[\s\S]{0,160}creatorPhone,/);

  // 3. Pending cancel/freeze emits silent ORDER_UNAVAILABLE popup-dismiss to bystander offered drivers.
  assert.match(src, /action:\s*"ORDER_UNAVAILABLE"/);
  assert.match(src, /delivery\.availability\s*=/);

  // 4. SmartOffer / Popup FCM fields preserved (GLOBAL + sequential offerExpiresAt).
  assert.match(src, /offerExpiresAt/);
  assert.match(src, /offerAcceptNotBefore/);

  // 5. Chat lifecycle chatMessageType propagated on FCM payloads.
  assert.match(src, /chatMessageType:\s*text\(alert\.chatMessageType\)/);

  if (company === 'callme') {
    // Call Me: GLOBAL App Orders carry SmartOffer fields & private chat preserves creator/driver phones.
    assert.match(src, /alert\.action==="SYNC_ORDER"&&text\(alert\.dispatchRevision\)==="1"/);
    assert.match(src, /privateCreatorPhone:\s*text\(alert\.privateCreatorPhone\)/);
    assert.match(src, /privateDriverPhone:\s*text\(alert\.privateDriverPhone\)/);
  } else {
    // Mingalarpar: user recipient cache invalidates immediately via globalThis.__callmeUsersVersion.
    assert.match(src, /"offerAcceptNotBefore",\s*"offerRevealNotBefore",\s*"offerExpiresAt",\s*"offerVip"/);
    assert.match(src, /function mpRefreshUserCaches\(\)/);
    assert.match(src, /globalThis\.__callmeUsersVersion/);
  }
});

test('recipientMessaging passes { token, data } to onSuppress when a token has no unique owner', async () => {
  const suppressed = [];
  const sent = [];
  const messaging = recipientMessaging({
    send: async (msg) => { sent.push(msg); return 'ok'; },
    resolve: async () => [],
    onSuppress: (info) => suppressed.push(info),
  });

  const res = await messaging.send({ token: 'orphan-tok', data: { action: 'SYNC_ORDER', orderId: 'o-1' } });
  assert.equal(res, 'suppressed-unbound-recipient');
  assert.equal(sent.length, 0);
  assert.deepEqual(suppressed, [{ token: 'orphan-tok', data: { action: 'SYNC_ORDER', orderId: 'o-1' } }]);
});

test('recipientMessaging.sendEach resolves all batch tokens in a single query and preserves order + binding', async () => {
  let resolveCalls = 0;
  const suppressed = [];
  const sent = [];
  const messaging = recipientMessaging({
    send: async (msg) => { sent.push(msg); return `id:${msg.token}`; },
    resolve: async (tokens) => {
      resolveCalls++;
      return tokens
        .filter((t) => t === 'tok-1' || t === 'tok-2')
        .map((t) => ({ token: t, phone: t === 'tok-1' ? '0911111111' : '0922222222', userId: t === 'tok-1' ? 'U1' : 'U2' }));
    },
    onSuppress: (info) => suppressed.push(info),
  });

  const out = await messaging.sendEach([
    { token: 'tok-1', data: { action: 'SYNC_ORDER', orderId: 'o-1' } },
    { token: 'tok-missing', data: { action: 'SYNC_ORDER', orderId: 'o-1' } },
    { token: 'tok-2', data: { action: 'SYNC_ORDER', orderId: 'o-1', recipientUserId: 'U2' } },
    { token: 'tok-2', data: { action: 'SYNC_ORDER', orderId: 'o-1', recipientUserId: 'WRONG' } },
  ]);

  assert.equal(resolveCalls, 1, 'sendEach must resolve all unique tokens in ONE DB query');
  assert.equal(out.successCount, 4);
  assert.equal(out.failureCount, 0);
  assert.equal(out.responses[0].messageId, 'id:tok-1');
  assert.equal(out.responses[1].messageId, 'suppressed-unbound-recipient');
  assert.equal(out.responses[2].messageId, 'id:tok-2');
  assert.equal(out.responses[3].messageId, 'suppressed-unbound-recipient');
  assert.equal(sent.length, 2);
  assert.equal(sent[0].data.recipientPhone, '0911111111');
  assert.equal(sent[0].data.recipientUserId, 'U1');
  assert.equal(suppressed.length, 2);
});
