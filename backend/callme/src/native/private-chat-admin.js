// Native handlers for Private Chat "Admin နှင့်ချိတ်ဆက်ရန်" escalation & live Staff Support Chat feed.
// Keeps escalated Private Chats visible in Staff Support Chat ONLY while the trip is active;
// as soon as the RideOrder completes, cancels, or freezes, it disappears automatically.
import crypto from 'node:crypto';
import { displayIdOf } from './order-cancel.js';

const STAFF_ROLES = new Set(['admin', 'superadmin', 'monitor']);
const TERMINAL_STATUSES = new Set(['completed', 'cancelled', 'canceled', 'deleted', 'expired', 'rejected', 'archived', 'frozen', 'ice', 'iced']);
const REQUEST_COOLDOWN_MS = 15_000;

const text = (v) => (v == null ? '' : String(v)).trim();
const cleanRole = (v) => text(v).toLowerCase().replace(/[ _-]/g, '');
const fail = (status, code, message) => { throw Object.assign(new Error(message), { status, publicCode: code }); };

export const isStaffActor = (actor) => STAFF_ROLES.has(cleanRole(actor?.role));

export function isOrderTerminalForAdminChat(order) {
  if (!order) return true;
  const st = text(order.status).toLowerCase();
  return order.iceOrder === true || TERMINAL_STATUSES.has(st);
}

export function canRequestAdminInPrivateChat(actor, order) {
  if (!actor || !order) return false;
  if (isStaffActor(actor)) return true;
  const uid = text(actor.userId);
  const phone = text(actor.phone);
  const stripTenant = (v) => {
    const s = text(v);
    const i = s.indexOf(':');
    return i > 0 ? s.slice(i + 1) : s;
  };
  const ids = [order.creatorId, order.acceptedById, order.acceptedByPublicId].map(stripTenant).filter(Boolean);
  const phones = [
    order.createdBy,
    order.acceptedBy,
    order.customerPhone,
    order.transferCreatorPhone,
    order.transferDriverPhone,
  ].map(stripTenant).filter(Boolean);
  return (uid && ids.includes(uid)) || (phone && phones.includes(phone));
}

function stableId(prefix, key) {
  const maxHex = Math.max(8, 35 - prefix.length);
  return `${prefix}-${crypto.createHash('sha256').update(key).digest('hex').slice(0, maxHex)}`;
}

function filtered(em, collection, data) {
  const attrs = em.col(collection).attrs;
  return Object.fromEntries(Object.entries(data).filter(([k]) => attrs.has(k)));
}

let tableEnsured = false;
export async function ensurePrivateEscalationTable(client) {
  if (tableEnsured) return;
  // Production creates the table in a migration (026/031); the runtime role may not CREATE in schema public,
  // and CREATE ... IF NOT EXISTS still checks that privilege. Only create it here when it is truly missing
  // (fresh test/dev databases owned by the connecting role).
  if ((await client.query(`SELECT to_regclass('private_chat_escalations') AS t`)).rows[0]?.t) {
    tableEnsured = true;
    return;
  }
  await client.query(`
    CREATE TABLE IF NOT EXISTS private_chat_escalations (
      order_id TEXT PRIMARY KEY,
      display_id TEXT NOT NULL DEFAULT '',
      requester_id TEXT NOT NULL DEFAULT '',
      requester_name TEXT NOT NULL DEFAULT '',
      requester_phone TEXT NOT NULL DEFAULT '',
      requester_role TEXT NOT NULL DEFAULT '',
      requested_at BIGINT NOT NULL DEFAULT 0,
      updated_at BIGINT NOT NULL DEFAULT 0
    )
  `);
  await client.query(`CREATE INDEX IF NOT EXISTS idx_pce_updated_at ON private_chat_escalations (updated_at DESC)`);
  tableEnsured = true;
}

export function registerPrivateEscalationHook(pool) {
  globalThis.__taxiPrivateEscalated = async (orderId) => {
    const id = text(orderId);
    if (!id) return false;
    try {
      const r = await pool.query(
        `SELECT 1
         FROM private_chat_escalations e
         JOIN app."RideOrder" r ON r."$id" = e.order_id
         WHERE e.order_id = $1
           AND lower(coalesce(r.status,'')) NOT IN ('completed','cancelled','canceled','deleted','expired','rejected','archived','frozen','ice','iced')
           AND coalesce(r."iceOrder", false) = false
         LIMIT 1`,
        [id]
      );
      return r.rowCount > 0;
    } catch (e) {
      if (e?.code === '42P01') return false;
      return false;
    }
  };
}

function requesterRoleLabel(actor, order) {
  if (isStaffActor(actor)) {
    const r = cleanRole(actor.role);
    return r === 'monitor' ? 'Monitor' : 'Admin';
  }
  const role = cleanRole(actor?.role);
  if (role === 'customer' || actor?.kind === 'customer') return 'Customer';
  const uid = text(actor?.userId);
  const phone = text(actor?.phone);
  if ((uid && uid === text(order?.acceptedById)) || (phone && phone === text(order?.acceptedBy))) return 'Driver';
  if ((uid && uid === text(order?.creatorId)) || (phone && phone === text(order?.createdBy))) return 'Order Creator';
  return 'Driver';
}

export async function requestAdminInPrivateChat(ctx, actor, body) {
  const orderId = text(body?.orderId);
  if (!orderId || orderId.length > 128) fail(400, 'ORDER_ID_REQUIRED', 'orderId is required');
  const { em, client } = ctx;
  await ensurePrivateEscalationTable(client);

  let order;
  try {
    order = await em.get('RideOrder', orderId);
  } catch (e) {
    if (Number(e?.status || e?.code) === 404) fail(404, 'ORDER_NOT_FOUND', 'Order ကို ရှာမတွေ့ပါ။');
    throw e;
  }

  if (!canRequestAdminInPrivateChat(actor, order)) {
    fail(403, 'PRIVATE_CHAT_ACCESS_DENIED', 'ဤ Private Chat တွင် Admin နှင့်ချိတ်ဆက်ခွင့် မရှိပါ။');
  }
  if (isOrderTerminalForAdminChat(order)) {
    fail(409, 'PRIVATE_CHAT_CLOSED', 'ခရီးစဉ် ပြီးဆုံး (သို့) ပယ်ဖျက်ပြီးဖြစ်၍ Admin ချိတ်ဆက်မှု မလုပ်နိုင်တော့ပါ။');
  }

  // Serialize concurrent requests on the same order.
  await client.query('SELECT pg_advisory_xact_lock(hashtextextended($1, 0))', [`pce:${orderId}`]);
  const now = Date.now();
  const displayId = displayIdOf(order, orderId);
  const requesterId = text(actor.userId || actor.$id);
  const requesterPhone = text(actor.phone);
  const requesterRole = requesterRoleLabel(actor, order);
  const requesterName = text(actor.name) || requesterId || requesterPhone || requesterRole;

  const prev = (await client.query('SELECT requested_at, updated_at FROM private_chat_escalations WHERE order_id = $1', [orderId])).rows[0];
  if (prev && now - Number(prev.updated_at || 0) < REQUEST_COOLDOWN_MS) {
    return {
      orderId,
      displayId,
      alreadyRequested: true,
      requestedAt: Number(prev.requested_at || now),
      updatedAt: Number(prev.updated_at || now),
    };
  }

  await client.query(
    `INSERT INTO private_chat_escalations (order_id, display_id, requester_id, requester_name, requester_phone, requester_role, requested_at, updated_at)
     VALUES ($1, $2, $3, $4, $5, $6, $7, $7)
     ON CONFLICT (order_id) DO UPDATE SET
       display_id = EXCLUDED.display_id,
       requester_id = EXCLUDED.requester_id,
       requester_name = EXCLUDED.requester_name,
       requester_phone = EXCLUDED.requester_phone,
       requester_role = EXCLUDED.requester_role,
       updated_at = EXCLUDED.updated_at`,
    [orderId, displayId, requesterId, requesterName, requesterPhone, requesterRole, now]
  );

  const label = requesterId ? `${requesterName} (ID: ${requesterId}, ${requesterRole})` : `${requesterName} (${requesterRole})`;
  const noticeText = `🔔 ${label} မှ Admin နှင့်ချိတ်ဆက်ရန် တောင်းဆိုထားပါသည် (${displayId})`;

  if (em.schema.has('ChatMessage')) {
    const nonce = crypto.randomBytes(4).toString('hex');
    const chatDocId = stableId('admreqm', `${orderId}:${now}:${nonce}`);
    await em.create('ChatMessage', chatDocId, filtered(em, 'ChatMessage', {
      customId: chatDocId,
      chatCategory: 'private_messages',
      channelId: orderId,
      senderId: 'system',
      senderName: `Admin ချိတ်ဆက်မှု (${displayId})`,
      senderPhone: requesterPhone || 'Admin',
      senderRole: 'System',
      text: noticeText,
      message: noticeText,
      imageBase64: '',
      audioBase64: '',
      type: 'admin_connect_request',
      isRead: false,
      timestamp: now,
    }));

    // Persist/refresh a Notification Center entry for Staff (DB history + Realtime).
    // FCM on this system_notifications doc is suppressed in push-events so Staff gets ONE clean alert.
    const notiDocId = stableId('admreqn', orderId);
    const safeField = (s) => text(s).replace(/\|/g, '/');
    const notiPayload = `ADMIN_CHAT_REQ|${safeField(orderId)}|${safeField(displayId)}|${safeField(requesterId)}|${safeField(requesterName)}|${safeField(requesterRole)}`;
    const existing = await client.query('SELECT 1 FROM app."ChatMessage" WHERE "$id" = $1 LIMIT 1', [notiDocId]);
    const notiFields = filtered(em, 'ChatMessage', {
      customId: notiDocId,
      chatCategory: 'system_notifications',
      channelId: 'global',
      senderId: 'system',
      senderName: 'System',
      senderPhone: 'Admin',
      senderRole: 'Admin',
      text: notiPayload,
      message: notiPayload,
      imageBase64: '',
      audioBase64: '',
      type: 'admin_connect_request',
      isRead: false,
      timestamp: now,
    });
    if (existing.rowCount > 0) {
      await em.update('ChatMessage', notiDocId, notiFields);
    } else {
      await em.create('ChatMessage', notiDocId, notiFields);
    }
  }

  return {
    orderId,
    displayId,
    alreadyRequested: false,
    requestedAt: Number(prev?.requested_at || now),
    updatedAt: now,
  };
}

export async function listActivePrivateChatEscalations(ctx, actor) {
  if (!isStaffActor(actor)) {
    fail(403, 'STAFF_REQUIRED', 'Admin, SuperAdmin, သို့မဟုတ် Monitor သာ ကြည့်ရှုခွင့်ရှိပါသည်။');
  }
  const { client } = ctx;
  await ensurePrivateEscalationTable(client);
  const res = await client.query(`
    SELECT
      e.order_id,
      e.display_id,
      e.requester_id,
      e.requester_name,
      e.requester_phone,
      e.requester_role,
      e.requested_at,
      e.updated_at,
      r.status AS order_status,
      r."orderDisplayIdV2" AS order_display_v2,
      r."visibleOrderId" AS visible_order_id,
      r."creatorId" AS creator_id,
      r."createdBy" AS creator_phone,
      r."acceptedById" AS driver_id,
      r."acceptedBy" AS driver_phone,
      r."acceptedByName" AS driver_name,
      lm.latest_ts AS latest_message_at,
      lm.latest_text AS latest_message_text
    FROM private_chat_escalations e
    JOIN app."RideOrder" r ON r."$id" = e.order_id
    LEFT JOIN LATERAL (
      SELECT c.timestamp AS latest_ts, coalesce(nullif(c.text, ''), nullif(c.message, ''), '') AS latest_text
      FROM app."ChatMessage" c
      WHERE c."chatCategory" = 'private_messages'
        AND c."channelId" = e.order_id
        AND lower(coalesce(c.type, '')) <> 'chat_bell'
      ORDER BY c.timestamp DESC
      LIMIT 1
    ) lm ON true
    WHERE lower(coalesce(r.status, '')) NOT IN ('completed','cancelled','canceled','deleted','expired','rejected','archived','frozen','ice','iced')
      AND coalesce(r."iceOrder", false) = false
    ORDER BY greatest(e.updated_at, coalesce(lm.latest_ts, 0)) DESC
    LIMIT 100
  `);

  return {
    escalations: res.rows.map((row) => ({
      orderId: row.order_id,
      displayId: text(row.order_display_v2) || text(row.visible_order_id) || text(row.display_id) || row.order_id.slice(-8),
      requesterId: text(row.requester_id),
      requesterName: text(row.requester_name),
      requesterPhone: text(row.requester_phone),
      requesterRole: text(row.requester_role),
      requestedAt: Number(row.requested_at || 0),
      updatedAt: Number(row.updated_at || 0),
      orderStatus: text(row.order_status),
      creatorId: text(row.creator_id),
      creatorPhone: text(row.creator_phone),
      driverId: text(row.driver_id),
      driverPhone: text(row.driver_phone),
      driverName: text(row.driver_name),
      latestMessageAt: Number(row.latest_message_at || row.updated_at || 0),
      latestMessageText: text(row.latest_message_text).slice(0, 140),
    })),
  };
}

export const PRIVATE_CHAT_ADMIN_HANDLERS = {
  PRIVATE_CHAT_REQUEST_ADMIN: requestAdminInPrivateChat,
  LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS: listActivePrivateChatEscalations,
};
