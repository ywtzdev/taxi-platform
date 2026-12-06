// CUSTOMER_DEMAND_UPDATE {orderId, demandFare, summary}
// The driver of a fixed-price Customer order (start + destination) added or removed demands during the trip.
// The new demand total is stored on the order (the Customer app shows fixed price + demands live) and the
// Customer is told in the ride chat, which also sends the push notification. Settlement charges the same lines.
import crypto from 'node:crypto';

class DemandError extends Error { constructor(status, code, message) { super(message); this.status = status; this.publicCode = code; } }
const fail = (status, code, message) => { throw new DemandError(status, code, message); };
const text = (v) => (v == null ? '' : String(v)).trim();

async function update({ client, em }, actor, body) {
  const orderId = text(body.orderId);
  if (!orderId || orderId.length > 128) fail(400, 'ORDER_ID_REQUIRED', 'orderId is required');
  const demand = Number(body.demandFare);
  if (!Number.isSafeInteger(demand) || demand < 0 || demand > 10_000_000) fail(400, 'DEMAND_INVALID', 'Demand must be 0 - 10,000,000 Ks');
  const summary = text(body.summary).slice(0, 300);
  const rows = (await client.query(`SELECT "$id", "customerPortalOrder", "isDongOrder", status, "acceptedById", "acceptedBy", "dongPrice",
      "adminOrderCommission", "customerDemandFare", "orderDisplayIdV2", "visibleOrderId" FROM app."RideOrder" WHERE "$id" = $1 FOR UPDATE`, [orderId])).rows;
  const o = rows[0];
  if (!o) fail(404, 'ORDER_NOT_FOUND', 'Order not found');
  if (o.customerPortalOrder !== true || o.isDongOrder !== true) fail(409, 'NOT_FIXED_CUSTOMER_ORDER', 'Only fixed-price Customer orders');
  if (text(o.acceptedById) !== text(actor.userId) || text(o.acceptedBy) !== text(actor.phone)) fail(403, 'NOT_ORDER_DRIVER', 'Only the driver of this order');
  if (!['accepted', 'assigned', 'in_progress', 'started', 'driving'].includes(text(o.status).toLowerCase())) fail(409, 'ORDER_NOT_ACTIVE', 'The trip is not running');
  const before = Number(o.customerDemandFare || 0);
  if (before === demand) return { orderId, demandFare: demand, unchanged: true };
  await em.update('RideOrder', orderId, { customerDemandFare: demand });
  const total = Number(o.dongPrice || 0) + Number(o.adminOrderCommission || 0) + demand;
  const delta = demand - before;
  const line = delta > 0
    ? `🧾 Driver က Demand${summary ? ` (${summary})` : ''} +${delta.toLocaleString('en-US')} Ks ထပ်ပေါင်းထည့်ထားပါသည်။`
    : `🧾 Demand ${Math.abs(delta).toLocaleString('en-US')} Ks လျှော့ပြီးပါပြီ။`;
  const message = `${line}\nလက်ရှိ ကျသင့်ငွေ: ${total.toLocaleString('en-US')} Ks`;
  const now = Date.now();
  await em.create('ChatMessage', 'unique()', { customId: crypto.randomUUID(), chatCategory: 'private_messages', channelId: orderId,
    senderId: text(actor.userId), senderName: text(actor.name) || 'Driver', senderPhone: text(actor.phone), senderRole: 'Driver',
    text: message, message, type: 'text', timestamp: now, isRead: false });
  return { orderId, demandFare: demand, total };
}

export const CUSTOMER_DEMAND_HANDLERS = { CUSTOMER_DEMAND_UPDATE: (ctx, actor, body) => update(ctx, actor, body) };
