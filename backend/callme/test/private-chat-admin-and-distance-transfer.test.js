import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  PRIVATE_CHAT_ADMIN_HANDLERS,
  canRequestAdminInPrivateChat,
  isOrderTerminalForAdminChat,
} from '../src/native/private-chat-admin.js';
import { buildLegacyExports } from '../scripts/legacy-exports.js';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const company = path.basename(root);

function makeEscalationCtx({ orders = {} } = {}) {
  const escalations = new Map();
  const chats = new Map();
  const orderMap = new Map(Object.entries(orders).map(([k, v]) => [k, { $id: k, ...v }]));
  const schemas = new Map(['RideOrder', 'ChatMessage'].map((c) => [c, { attrs: { has: () => true } }]));
  const em = {
    schema: { has: (c) => schemas.has(c) },
    col: (c) => schemas.get(c),
    async get(c, id) {
      if (c === 'RideOrder') {
        const row = orderMap.get(id);
        if (!row) throw Object.assign(new Error('not found'), { status: 404 });
        return { ...row };
      }
      throw Object.assign(new Error('not found'), { status: 404 });
    },
    async create(c, id, data) {
      if (c === 'ChatMessage') chats.set(id, { $id: id, ...data });
      return { $id: id, ...data };
    },
    async update(c, id, data) {
      if (c === 'ChatMessage') chats.set(id, { ...(chats.get(id) || {}), $id: id, ...data });
      return { $id: id, ...data };
    },
  };
  const client = {
    async query(sql, params = []) {
      if (sql.includes('CREATE TABLE IF NOT EXISTS private_chat_escalations') || sql.includes('CREATE INDEX') || sql.includes('pg_advisory_xact_lock')) {
        return { rowCount: 0, rows: [] };
      }
      if (sql.includes('SELECT requested_at, updated_at FROM private_chat_escalations')) {
        const hit = escalations.get(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [hit] : [] };
      }
      if (sql.includes('INSERT INTO private_chat_escalations')) {
        const [order_id, display_id, requester_id, requester_name, requester_phone, requester_role, ts] = params;
        const prev = escalations.get(order_id);
        escalations.set(order_id, {
          order_id, display_id, requester_id, requester_name, requester_phone, requester_role,
          requested_at: prev ? prev.requested_at : ts,
          updated_at: ts,
        });
        return { rowCount: 1, rows: [] };
      }
      if (sql.includes('FROM app."ChatMessage" WHERE "$id" = $1')) {
        const hit = chats.has(params[0]);
        return { rowCount: hit ? 1 : 0, rows: hit ? [{ '?column?': 1 }] : [] };
      }
      if (sql.includes('FROM private_chat_escalations e') && sql.includes('JOIN app."RideOrder" r')) {
        const rows = [];
        for (const e of escalations.values()) {
          const r = orderMap.get(e.order_id);
          if (!r) continue;
          if (isOrderTerminalForAdminChat(r)) continue;
          rows.push({
            ...e,
            order_status: r.status,
            order_display_v2: r.orderDisplayIdV2 || '',
            visible_order_id: r.visibleOrderId || '',
            creator_id: r.creatorId || '',
            creator_phone: r.createdBy || '',
            driver_id: r.acceptedById || '',
            driver_phone: r.acceptedBy || '',
            driver_name: r.acceptedByName || '',
            latest_message_at: e.updated_at,
            latest_message_text: 'help',
          });
        }
        return { rowCount: rows.length, rows };
      }
      return { rowCount: 0, rows: [] };
    },
  };
  return { ctx: { em, client }, escalations, chats, orderMap };
}

test('PRIVATE_CHAT_REQUEST_ADMIN alerts staff, enforces participant & cooldown, and disappears from Support Chat when trip completes', async () => {
  const { ctx, chats, orderMap } = makeEscalationCtx({
    orders: {
      ord1: {
        status: 'accepted',
        iceOrder: false,
        orderDisplayIdV2: 'App-M007',
        creatorId: 'D1',
        createdBy: '09111',
        acceptedById: 'D2',
        acceptedBy: '09222',
        acceptedByName: 'DriverTwo',
      },
      ordDone: {
        status: 'completed',
        iceOrder: false,
        orderDisplayIdV2: 'App-M008',
        creatorId: 'D1',
        createdBy: '09111',
      },
    },
  });

  // Stranger is rejected.
  await assert.rejects(
    () => PRIVATE_CHAT_ADMIN_HANDLERS.PRIVATE_CHAT_REQUEST_ADMIN(ctx, { userId: 'D9', phone: '09999', role: 'Driver' }, { orderId: 'ord1' }),
    (e) => e.publicCode === 'PRIVATE_CHAT_ACCESS_DENIED'
  );

  // Completed trip is rejected.
  await assert.rejects(
    () => PRIVATE_CHAT_ADMIN_HANDLERS.PRIVATE_CHAT_REQUEST_ADMIN(ctx, { userId: 'D1', phone: '09111', role: 'Driver' }, { orderId: 'ordDone' }),
    (e) => e.publicCode === 'PRIVATE_CHAT_CLOSED'
  );

  // Driver participant requests Admin -> writes private_messages alert + system_notifications entry.
  const first = await PRIVATE_CHAT_ADMIN_HANDLERS.PRIVATE_CHAT_REQUEST_ADMIN(
    ctx,
    { userId: 'D2', phone: '09222', name: 'DriverTwo', role: 'Driver' },
    { orderId: 'ord1' }
  );
  assert.equal(first.orderId, 'ord1');
  assert.equal(first.displayId, 'App-M007');
  assert.equal(first.alreadyRequested, false);
  const allChats = [...chats.values()];
  assert.equal(allChats.filter((m) => m.chatCategory === 'private_messages' && m.type === 'admin_connect_request').length, 1);
  assert.equal(allChats.filter((m) => m.chatCategory === 'system_notifications' && m.text.startsWith('ADMIN_CHAT_REQ|ord1|App-M007|')).length, 1);
  for (const m of allChats) assert.ok(m.$id.length <= 36, `documentId exceeds 36 chars: ${m.$id}`);

  // Immediate repeat hits 15s cooldown cleanly without duplicate spam.
  const second = await PRIVATE_CHAT_ADMIN_HANDLERS.PRIVATE_CHAT_REQUEST_ADMIN(
    ctx,
    { userId: 'D2', phone: '09222', name: 'DriverTwo', role: 'Driver' },
    { orderId: 'ord1' }
  );
  assert.equal(second.alreadyRequested, true);

  // Non-staff cannot list active escalations.
  await assert.rejects(
    () => PRIVATE_CHAT_ADMIN_HANDLERS.LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS(ctx, { userId: 'D2', phone: '09222', role: 'Driver' }),
    (e) => e.publicCode === 'STAFF_REQUIRED'
  );

  // Staff sees ord1 in Support Chat while trip is active.
  const active = await PRIVATE_CHAT_ADMIN_HANDLERS.LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS(
    ctx,
    { userId: 'A1', phone: '09000', role: 'Admin' }
  );
  assert.equal(active.escalations.length, 1);
  assert.equal(active.escalations[0].orderId, 'ord1');
  assert.equal(active.escalations[0].displayId, 'App-M007');

  // Once the trip completes, it disappears immediately from Support Chat!
  orderMap.get('ord1').status = 'completed';
  const afterComplete = await PRIVATE_CHAT_ADMIN_HANDLERS.LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS(
    ctx,
    { userId: 'M1', phone: '09001', role: 'Monitor' }
  );
  assert.equal(afterComplete.escalations.length, 0);
});

test('canRequestAdminInPrivateChat supports Customer, transferred tenant-prefixed phones, and Staff', () => {
  const transferredOrder = {
    creatorId: 'callme:D1',
    createdBy: 'callme:09111',
    transferCreatorPhone: '09111',
    acceptedById: 'M2',
    acceptedBy: '09222',
    customerPhone: '09555',
  };
  assert.equal(canRequestAdminInPrivateChat({ userId: 'C1', phone: '09555', role: 'Customer', kind: 'customer' }, transferredOrder), true);
  assert.equal(canRequestAdminInPrivateChat({ userId: 'D1', phone: '09111', role: 'Driver' }, transferredOrder), true);
  assert.equal(canRequestAdminInPrivateChat({ userId: 'S1', phone: '09000', role: 'SuperAdmin' }, transferredOrder), true);
  assert.equal(canRequestAdminInPrivateChat({ userId: 'X1', phone: '09888', role: 'Driver' }, transferredOrder), false);
});

test('legacy-exports builds push-events & business-ops with Admin escalation, chat_bell parity, and Distance transfer guards', () => {
  buildLegacyExports();
  const pushRuntime = fs.readFileSync(
    path.join(root, company === 'mingalarpar' ? 'legacy/push-events/main.js.runtime.js' : 'legacy/push-events/main.runtime.js'),
    'utf8'
  );
  const opsRuntime = fs.readFileSync(
    path.join(root, company === 'mingalarpar' ? 'legacy/business-ops/main.js.runtime.js' : 'legacy/business-ops/main.exports.js'),
    'utf8'
  );

  // Admin connect escalation push routing + dedupe + live staff fanout.
  assert.match(pushRuntime, /messageType === "admin_connect_request"/);
  assert.match(pushRuntime, /globalThis\.__taxiPrivateEscalated/);
  assert.match(pushRuntime, /=== "admin_connect_request"\)\)\s*\{\s*return null;/);

  // Staff can ring CHAT_BELL_V1 in private chat on both companies.
  assert.match(opsRuntime, /if \(!staff && !callmePrivateParticipant\(order, actor\)\)/);

  // Transferred order closes origin offered driver popups.
  assert.match(pushRuntime, /status === "transferred"/);

  if (company === 'mingalarpar') {
    // Mingalarpar chat_bell brand fix + 120s TTL + unconditional distance wave stop check.
    assert.match(opsRuntime, /senderName: text\(actor\.name\)\.trim\(\) \|\| "Mingalar Par Taxi"/);
    assert.match(pushRuntime, /isChatBell \? "Mingalar Par Taxi"/);
    assert.match(pushRuntime, /ttlMs: isChatBell \? 120000/);
    assert.match(pushRuntime, /if\(!\(await sd1CustomerContinuationOpen\(db,order\)\)\)return \{\.\.\.total,dispatchClosed:true\};/);
  } else {
    // Call Me stale participant cache fix & clean lowercased chatMessageType.
    assert.match(pushRuntime, /cached\.driverId \|\| cached\.driverPhone/);
    assert.match(pushRuntime, /chatMessageType: text\(chatMessageType\)\.trim\(\)\.toLowerCase\(\)/);
  }
});
