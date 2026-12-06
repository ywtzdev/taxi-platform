// UNIVERSAL_ORDER_CANCEL_V1
// Unified cancellation authority for BOTH Call Me and Mingalarpar (in-app & transferred):
// 1. Once an order reaches Arrived & Waiting (driver_arrived / in_progress / arrived)
//    OR Departed (trip_departed / distanceOver100m / departed), cancellation is locked
//    for EVERYONE — Order Creator (Driver) AND Staff (Admin / Monitor / SuperAdmin).
// 2. Before arrival/departure, both Order Creator and Staff may cancel:
//    - Unaccepted orders (pending/frozen/scheduled): CANCEL_ORDER cancels cleanly (no fee).
//    - Accepted App orders: MUST go through STAFF_CANCEL_FINANCE_PREVIEW +
//      STAFF_CANCEL_ORDER_WITH_FINANCE with one of 3 choices:
//        * COMPENSATE_2000: deduct 2,000 Ks from Creator wallet, credit 2,000 Ks to Driver wallet
//          (applies regardless of whether Creator or Staff initiates cancellation).
//        * DEDUCT_COMMISSIONS: deduct live App + Admin Commission from Driver wallet.
//        * NO_FEE: cancel with no wallet change.
import crypto from 'node:crypto';

export const CANCEL_CHOICE = Object.freeze({
  COMPENSATE_2000: 'COMPENSATE_2000',
  DEDUCT_COMMISSIONS: 'DEDUCT_COMMISSIONS',
  NO_FEE: 'NO_FEE',
});

export const COMPENSATION_KS = 2000;
const MAX_KS = 2_000_000_000;
const LOCKED_STATUSES = new Set(['in_progress', 'driving', 'started', 'arrived', 'driver_arrived', 'departed']);
const LOCKED_RIDE_STAGES = new Set(['arrived', 'driver_arrived', 'started', 'departed', 'driving', 'in_progress']);
const ACCEPTED_STATUSES = new Set(['accepted', 'assigned', 'active']);

const fail = (status, code, message) => {
  throw Object.assign(new Error(message), { status, publicCode: code });
};
const text = (v, max = 256) => String(v ?? '').trim().slice(0, max);
const norm = (v) => text(v).toLowerCase();
const cleanRole = (v) => norm(v).replace(/[ _-]/g, '');
const isStaff = (actor) => ['superadmin', 'admin', 'monitor'].includes(cleanRole(actor?.role));
const hash = (v) => crypto.createHash('sha256').update(String(v)).digest('hex');
const stableId = (prefix, seed) => {
  const cleanPrefix = String(prefix).replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 14);
  const digest = hash(`${cleanPrefix}:${seed}`).slice(0, Math.max(8, 36 - cleanPrefix.length - 1));
  return `${cleanPrefix}_${digest}`.slice(0, 36);
};
const intVal = (v, name) => {
  const n = Number(v);
  if (!Number.isSafeInteger(n) || n < 0 || n > MAX_KS) {
    fail(400, 'VALIDATION_ERROR', `${name} is invalid`);
  }
  return n;
};
const filtered = (em, collection, data) => {
  const col = em.col(collection);
  return Object.fromEntries(Object.entries(data).filter(([k]) => col.attrs.has(k)));
};

export function normalizeChoice(value) {
  const c = text(value, 64).toUpperCase();
  if (!Object.values(CANCEL_CHOICE).includes(c)) {
    fail(400, 'STAFF_CANCEL_CHOICE_INVALID', 'Cancellation finance choice is invalid');
  }
  return c;
}

export function isLockedStatus(status) {
  return LOCKED_STATUSES.has(norm(status));
}

export function isLockedRideStage(stage) {
  return LOCKED_RIDE_STAGES.has(norm(stage));
}

export function hasAcceptedDriver(order) {
  return Boolean(text(order?.acceptedById) || text(order?.acceptedBy));
}

export function displayIdOf(order, orderId = '') {
  return text(order?.orderDisplayIdV2) || text(order?.visibleOrderId) || text(order?.$id) || text(orderId);
}

export function appIdOf(displayId) {
  const v = text(displayId);
  return v.toLowerCase().startsWith('app-') ? `AppID-${v.slice(4)}` : `AppID-${v}`;
}

export function isCreatorOfOrder(actor, order) {
  if (!actor || !order) return false;
  const uid = text(actor.userId);
  const phone = text(actor.phone);
  const creatorId = text(order.creatorId);
  const createdBy = text(order.createdBy);
  if (creatorId) return Boolean(uid && creatorId === uid);
  return Boolean(phone && createdBy === phone);
}

export function requireCreatorOrStaff(actor, order) {
  if (isStaff(actor) || isCreatorOfOrder(actor, order)) return true;
  fail(403, 'ORDER_CANCEL_ACCESS_DENIED', 'Only the order creator or Staff can cancel this order');
}

export async function hasArrivalOrDepartureChat(ctx, orderId) {
  const r = await ctx.client.query(
    `SELECT 1 FROM app."ChatMessage"
     WHERE "channelId"=$1
       AND lower(coalesce(type,'')) IN ('driver_arrived','trip_departed')
       AND lower(coalesce("senderId",''))='system'
     LIMIT 1`,
    [orderId]
  );
  return r.rowCount > 0;
}

export async function assertNotArrivedOrDeparted(ctx, order) {
  const locked =
    isLockedStatus(order?.status) ||
    order?.distanceOver100m === true ||
    isLockedRideStage(order?.transferRideStage) ||
    (order?.$id ? await hasArrivalOrDepartureChat(ctx, order.$id) : false);
  if (locked) {
    fail(
      409,
      'ORDER_CANCEL_AFTER_ARRIVAL_LOCKED',
      'ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်း (သို့) စတင်ထွက်ခွာပြီးဖြစ်၍ Order ကို ဖျက်သိမ်း၍ မရတော့ပါ။'
    );
  }
}

export async function readLiveCommissionPlan(ctx) {
  const r = await ctx.client.query('SELECT * FROM app."AppSettings" LIMIT 2');
  if (r.rowCount !== 1) fail(409, 'SETTINGS_INVALID', 'AppSettings must have one document');
  const settings = r.rows[0];
  const appCommission = intVal(Number(settings.appCommission ?? 0), 'appCommission');
  const adminCommission = intVal(
    Number(settings.adminOrderFee ?? settings.adminOrderCommission ?? 0),
    'adminCommission'
  );
  const deductionAmount = appCommission + adminCommission;
  if (!Number.isSafeInteger(deductionAmount) || deductionAmount > MAX_KS) {
    fail(409, 'STAFF_CANCEL_COMMISSION_INVALID', 'Configured commission total is invalid');
  }
  return { settings, appCommission, adminCommission, deductionAmount };
}

export async function findUserAccount(ctx, em, { userId = '', phone = '' }) {
  const uid = text(userId);
  const ph = text(phone);
  if (uid) {
    const r = await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE "userId"=$1 LIMIT 2', [uid]);
    if (r.rowCount === 1) return em.get('UserAccount', r.rows[0].$id);
    if (r.rowCount > 1) fail(409, 'ACCOUNT_AMBIGUOUS', 'Multiple accounts match userId');
  }
  if (ph) {
    const r = await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE phone=$1 LIMIT 2', [ph]);
    if (r.rowCount === 1) return em.get('UserAccount', r.rows[0].$id);
    if (r.rowCount > 1) fail(409, 'ACCOUNT_AMBIGUOUS', 'Multiple accounts match phone');
  }
  return null;
}

export async function lockAccountsById(ctx, ids) {
  const unique = [...new Set(ids.map((x) => text(x)).filter(Boolean))].sort();
  if (!unique.length) return;
  await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE "$id"=ANY($1) ORDER BY "$id" FOR UPDATE', [unique]);
}

function driverMessageForChoice(choice, displayId) {
  if (choice === CANCEL_CHOICE.NO_FEE) {
    return `OrderID ${displayId} ကို အခကြေးငွေမယူဘဲ ပယ်ဖျက်လိုက်ပါသည်။ ငွေပေါင်းထည့်ခြင်း၊ ဖြတ်တောက်ခြင်း မရှိပါ။`;
  }
  if (choice === CANCEL_CHOICE.COMPENSATE_2000) {
    return `OrderID ${displayId} ကိုဖျက်သိမ်းလိုက်ပါသဖြင့် နစ်နာကြေး ၂၀၀၀ ပေါင်းထည့်ပေးထားပါသည်`;
  }
  return `${appIdOf(displayId)} အား လက်ခံပြီး ခိုင်လုံသည့်အကြောင်းတစ်စုံတစ်ရာမရှိဘဲ ပြီးဆုံးသည့်တိုင် ပို့ဆောင်ခြင်းမရှိသည့်အတွက် အသင်းမှ ခရီးစဉ်တစ်ကြောင်းစာ ဖြတ်တောက်ပါသည်။`;
}

async function createDocOnce(ctx, em, collection, docId, data) {
  const exists = await ctx.client.query(`SELECT 1 FROM app."${collection}" WHERE "$id"=$1 LIMIT 1`, [docId]);
  if (exists.rowCount > 0) return false;
  await em.create(collection, docId, filtered(em, collection, data));
  return true;
}

export async function cancelPendingOffers(ctx, em, orderId) {
  if (!em.schema.has('DispatchOffer')) return;
  const offers = await ctx.client.query(
    `SELECT "$id" FROM app."DispatchOffer" WHERE "orderId"=$1 AND lower(coalesce(status,'')) IN ('pending','offered','claimed') FOR UPDATE SKIP LOCKED`,
    [orderId]
  );
  for (const row of offers.rows) {
    try {
      await em.update('DispatchOffer', row.$id, { status: 'cancelled' });
    } catch (e) {
      // Worker dispatch cleanup may prune resolved offers concurrently on accepted orders.
      if (Number(e?.code || e?.status) === 404) continue;
      throw e;
    }
  }
}

export async function emitCancelNotifications(ctx, em, order, actorName) {
  if (!em.schema.has('ChatMessage')) return;
  const orderId = order.$id;
  const display = displayIdOf(order, orderId);
  const name = text(actorName) || 'System';
  const acceptedBy = text(order.acceptedBy);
  const content = `CANCEL_NOTI|${display}|${name}|${acceptedBy}`;
  const docId = stableId('cancel-noti', orderId);
  await createDocOnce(ctx, em, 'ChatMessage', docId, {
    customId: docId,
    chatCategory: 'system_notifications',
    channelId: 'global',
    senderId: 'system',
    senderName: 'System',
    senderPhone: 'Admin',
    senderRole: 'Admin',
    text: content,
    message: content,
    imageBase64: '',
    audioBase64: '',
    type: 'alert',
    isRead: false,
    timestamp: Date.now(),
  });
}

/**
 * Idempotently deduct 2,000 Ks from Creator's UserAccount wallet (creator may go negative).
 * Used for both local COMPENSATE_2000 cancellations and Origin-side transferred COMPENSATE_2000.
 */
export async function applyCreatorPenaltyDebit(ctx, em, { creator, orderId, displayId, descriptionSuffix = '' }) {
  if (!creator) return false;
  const walletHistoryId = stableId('cancel-creator-w', orderId);
  const already = await ctx.client.query('SELECT 1 FROM app."WalletHistory" WHERE "$id"=$1 LIMIT 1', [walletHistoryId]);
  if (already.rowCount > 0) return false;

  const fresh = await em.get('UserAccount', creator.$id);
  const oldBalance = Number(fresh.balance ?? 0);
  if (!Number.isSafeInteger(oldBalance) || oldBalance - COMPENSATION_KS < -MAX_KS) {
    fail(409, 'ORDER_CANCEL_CREATOR_BALANCE_INVALID', 'Creator Wallet balance is invalid');
  }
  const timestamp = Date.now();
  await em.update('UserAccount', fresh.$id, { balance: oldBalance - COMPENSATION_KS });
  await em.create('WalletHistory', walletHistoryId, filtered(em, 'WalletHistory', {
    userId: text(fresh.userId),
    amount: -COMPENSATION_KS,
    type: 'cancel_fee_deduct',
    description: `Cancellation penalty 2000 Ks for Order ${displayId}${descriptionSuffix}`,
    timestamp,
  }));

  const creatorPhone = text(fresh.phone);
  if (creatorPhone && em.schema.has('ChatMessage')) {
    const chatId = stableId('cancel-creator-m', orderId);
    await createDocOnce(ctx, em, 'ChatMessage', chatId, {
      customId: chatId,
      chatCategory: 'support_chats',
      channelId: creatorPhone,
      senderId: 'system',
      senderName: 'System Auto Message',
      senderPhone: 'Admin',
      senderRole: 'Admin',
      text: `⚠️ အသိပေးချက်: ${displayId} ပယ်ဖျက်မှုအတွက် Wallet မှ ${COMPENSATION_KS} Ks ဖြတ်တောက်ပါသည်။`,
      message: '',
      imageBase64: '',
      audioBase64: '',
      type: 'money_sound',
      isRead: false,
      timestamp,
    });
  }
  return true;
}

/**
 * Apply the accepted-driver side of COMPENSATE_2000 / DEDUCT_COMMISSIONS / NO_FEE atomically.
 * Shared by local cancellations and Destination-side transferred cancellations.
 */
export async function applyDriverCancelFinance(ctx, em, {
  order,
  driver,
  choice,
  expectedAppCommission,
  expectedAdminCommission,
  displayId,
  originLabel = '',
}) {
  const orderId = order.$id;
  const driverUserId = text(driver.userId);
  const driverPhone = text(order.acceptedBy) || text(driver.phone);
  const driverName = text(order.acceptedByName) || text(driver.driverName) || driverUserId;
  const noFee = choice === CANCEL_CHOICE.NO_FEE;
  const currentBalance = noFee ? 0 : Number(driver.balance ?? 0);
  if (!Number.isSafeInteger(currentBalance) || currentBalance < -MAX_KS || currentBalance > MAX_KS) {
    fail(409, 'STAFF_CANCEL_BALANCE_INVALID', 'Driver Wallet balance is invalid');
  }

  let amount = noFee ? 0 : COMPENSATION_KS;
  let appCommission = 0;
  let adminCommission = 0;
  let settings = null;

  if (choice === CANCEL_CHOICE.DEDUCT_COMMISSIONS) {
    const plan = await readLiveCommissionPlan(ctx);
    settings = plan.settings;
    appCommission = plan.appCommission;
    adminCommission = plan.adminCommission;
    amount = plan.deductionAmount;
    const expApp = intVal(Number(expectedAppCommission), 'expectedAppCommission');
    const expAdmin = intVal(Number(expectedAdminCommission), 'expectedAdminCommission');
    if (expApp !== appCommission || expAdmin !== adminCommission) {
      fail(
        409,
        'STAFF_CANCEL_SETTINGS_CHANGED',
        'Price Settings changed. Review the latest commission amount and confirm again.'
      );
    }
  }

  const walletDelta = noFee ? 0 : (choice === CANCEL_CHOICE.COMPENSATE_2000 ? amount : -amount);
  const newBalance = currentBalance + walletDelta;
  if (!Number.isSafeInteger(newBalance) || newBalance < -MAX_KS || newBalance > MAX_KS) {
    fail(409, 'STAFF_CANCEL_BALANCE_LIMIT', 'Driver Wallet result is outside the supported range');
  }

  const timestamp = Date.now();
  const driverUpdate = noFee ? {} : { balance: newBalance };
  if (text(driver.connectedOrderId) === orderId) driverUpdate.connectedOrderId = '';
  if (Object.keys(driverUpdate).length > 0) {
    await em.update('UserAccount', driver.$id, driverUpdate);
  }

  if (amount > 0) {
    const suffix = originLabel ? ` (Transferred from ${originLabel})` : '';
    const description = choice === CANCEL_CHOICE.COMPENSATE_2000
      ? `Cancellation compensation 2000 Ks for Order ${displayId}${suffix}`
      : `App Commission ${appCommission} Ks + Admin Commission ${adminCommission} Ks for cancelled Order ${displayId}${suffix}`;
    const walletHistoryId = stableId('cancel-driver-w', orderId);
    await createDocOnce(ctx, em, 'WalletHistory', walletHistoryId, {
      userId: driverUserId,
      amount: walletDelta,
      type: choice === CANCEL_CHOICE.COMPENSATE_2000 ? 'cancel_fee_credit' : 'commission_deduct',
      description,
      timestamp,
    });
  }

  if (
    choice === CANCEL_CHOICE.DEDUCT_COMMISSIONS &&
    settings?.adminCommissionEnabled === true &&
    adminCommission > 0 &&
    em.schema.has('AdminCommissionAccountV2') &&
    em.schema.has('AdminCommissionLedgerV2')
  ) {
    const r = await ctx.client.query(
      'SELECT "$id" FROM app."AdminCommissionAccountV2" WHERE "$id"=$1 FOR UPDATE',
      ['global']
    );
    if (r.rowCount === 1) {
      const adminAccount = await em.get('AdminCommissionAccountV2', 'global');
      const adminBalance = intVal(Number(adminAccount.balance || 0), 'Admin Commission balance');
      const lifetimeEarned = intVal(Number(adminAccount.lifetimeEarned || 0), 'Admin Commission lifetimeEarned');
      const lifetimeCleared = intVal(Number(adminAccount.lifetimeCleared || 0), 'Admin Commission lifetimeCleared');
      if (adminBalance + adminCommission > MAX_KS || lifetimeEarned + adminCommission > MAX_KS) {
        fail(409, 'STAFF_CANCEL_ADMIN_LIMIT', 'Admin Commission balance exceeds the supported limit');
      }
      const opKeyHash = hash(`STAFF_CANCEL_FINANCE:${orderId}`);
      await createDocOnce(ctx, em, 'AdminCommissionLedgerV2', stableId('admin-comm-led', `staff-cancel:${orderId}`), {
        tripId: orderId,
        visibleOrderId: text(order.visibleOrderId) || displayId,
        orderDisplayIdV2: text(order.orderDisplayIdV2),
        amount: adminCommission,
        driverAccountId: driver.$id,
        driverId: driverUserId,
        driverName,
        timestamp,
        source: 'APP',
        settlementVersion: 'STAFF_CANCEL_FINANCE_V1',
        operationKeyHash: opKeyHash,
      });
      await em.update('AdminCommissionAccountV2', 'global', {
        balance: adminBalance + adminCommission,
        lifetimeEarned: lifetimeEarned + adminCommission,
        lifetimeCleared,
        updatedAt: timestamp,
        lastLedgerAt: timestamp,
      });
    }
  }

  if (driverPhone && em.schema.has('ChatMessage')) {
    const msgId = stableId('cancel-driver-m', orderId);
    await createDocOnce(ctx, em, 'ChatMessage', msgId, {
      customId: msgId,
      chatCategory: 'support_chats',
      channelId: driverPhone,
      senderId: 'system',
      senderName: 'System Auto Message',
      senderPhone: 'Admin',
      senderRole: 'Admin',
      text: driverMessageForChoice(choice, displayId),
      message: '',
      imageBase64: '',
      audioBase64: '',
      type: noFee ? 'system' : 'money_sound',
      isRead: false,
      timestamp,
    });
  }

  return { choice, amount, appCommission, adminCommission, walletDelta, timestamp };
}

function financeOpIdentity(orderId) {
  const operationKeyHash = hash(`STAFF_CANCEL_FINANCE:${orderId}`);
  return {
    operationKeyHash,
    operationId: stableId('staff-cancel-f', operationKeyHash),
  };
}

function resultFromFinanceOp(op, duplicate = true) {
  const choice = normalizeChoice(op.errorCode || CANCEL_CHOICE.NO_FEE);
  const amount = intVal(Number(op.amount || 0), 'amount');
  return {
    orderId: text(op.referenceId),
    status: 'cancelled',
    choice,
    amount,
    walletDelta: choice === CANCEL_CHOICE.NO_FEE ? 0 : (choice === CANCEL_CHOICE.COMPENSATE_2000 ? amount : -amount),
    duplicate,
  };
}

async function previewLocal(ctx, actor, body) {
  const orderId = text(body.orderId, 128);
  if (!orderId) fail(400, 'VALIDATION_ERROR', 'orderId is required');
  const order = await ctx.em.get('RideOrder', orderId);
  requireCreatorOrStaff(actor, order);
  if (order.isManualTrip === true) {
    fail(409, 'ORDER_CANCEL_STATE_INVALID', 'Manual trips cannot use this cancellation flow');
  }
  const status = norm(order.status);
  if (status === 'completed' || status === 'cancelled') {
    fail(409, 'ORDER_CANCEL_STATE_INVALID', 'Order is already closed');
  }
  await assertNotArrivedOrDeparted(ctx, order);
  if (!ACCEPTED_STATUSES.has(status) || !hasAcceptedDriver(order)) {
    fail(409, 'STAFF_CANCEL_ORDER_STATE_INVALID', 'Order has no accepted driver');
  }
  const driver = await findUserAccount(ctx, ctx.em, {
    userId: order.acceptedById,
    phone: order.acceptedBy,
  });
  if (!driver) fail(409, 'STAFF_CANCEL_DRIVER_MISSING', 'Accepted driver account not found');
  const plan = await readLiveCommissionPlan(ctx);
  return {
    orderId,
    displayId: displayIdOf(order, orderId),
    driverUserId: text(driver.userId),
    driverName: text(order.acceptedByName) || text(driver.driverName) || text(driver.userId),
    compensationAmount: COMPENSATION_KS,
    appCommission: plan.appCommission,
    adminCommission: plan.adminCommission,
    deductionAmount: plan.deductionAmount,
  };
}

async function cancelLocalWithFinance(ctx, actor, body) {
  const orderId = text(body.orderId, 128);
  if (!orderId) fail(400, 'VALIDATION_ERROR', 'orderId is required');
  const choice = normalizeChoice(body.financeChoice);
  const identity = financeOpIdentity(orderId);

  if (ctx.em.schema.has('FinanceOperationV2')) {
    const prev = await ctx.client.query(
      'SELECT "$id" FROM app."FinanceOperationV2" WHERE "$id"=$1 LIMIT 1',
      [identity.operationId]
    );
    if (prev.rowCount === 1) {
      const op = await ctx.em.get('FinanceOperationV2', identity.operationId);
      if (norm(op.status) === 'completed') return resultFromFinanceOp(op, true);
    }
  }

  await ctx.client.query('SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE', [orderId]);
  const order = await ctx.em.get('RideOrder', orderId);
  requireCreatorOrStaff(actor, order);
  if (order.isManualTrip === true) {
    fail(409, 'ORDER_CANCEL_STATE_INVALID', 'Manual trips cannot use this cancellation flow');
  }

  const status = norm(order.status);
  if (status === 'cancelled') {
    return { orderId, status: 'cancelled', choice, amount: 0, walletDelta: 0, duplicate: true };
  }
  if (status === 'completed') {
    fail(409, 'ORDER_CANCEL_STATE_INVALID', 'Completed orders cannot be cancelled');
  }
  await assertNotArrivedOrDeparted(ctx, order);
  if (!ACCEPTED_STATUSES.has(status) || !hasAcceptedDriver(order)) {
    fail(409, 'STAFF_CANCEL_ORDER_STATE_INVALID', 'Order has no accepted driver');
  }

  const driver = await findUserAccount(ctx, ctx.em, {
    userId: order.acceptedById,
    phone: order.acceptedBy,
  });
  if (!driver) fail(409, 'STAFF_CANCEL_DRIVER_MISSING', 'Accepted driver account not found');

  let creator = null;
  if (choice === CANCEL_CHOICE.COMPENSATE_2000 && order.customerPortalOrder !== true) {
    creator = await findUserAccount(ctx, ctx.em, {
      userId: order.creatorId,
      phone: order.createdBy,
    });
    if (creator && text(creator.userId) === text(driver.userId)) {
      fail(409, 'ORDER_CANCEL_ACTOR_CONFLICT', 'Creator and accepted driver cannot be the same account');
    }
  }

  // Deadlock-free locking of both accounts in canonical $id order.
  await lockAccountsById(ctx, [driver.$id, creator?.$id]);
  const lockedDriver = await ctx.em.get('UserAccount', driver.$id);
  const lockedCreator = creator ? await ctx.em.get('UserAccount', creator.$id) : null;
  const displayId = displayIdOf(order, orderId);

  if (choice === CANCEL_CHOICE.COMPENSATE_2000 && lockedCreator) {
    await applyCreatorPenaltyDebit(ctx, ctx.em, {
      creator: lockedCreator,
      orderId,
      displayId,
    });
  }

  const finance = await applyDriverCancelFinance(ctx, ctx.em, {
    order,
    driver: lockedDriver,
    choice,
    expectedAppCommission: body.expectedAppCommission,
    expectedAdminCommission: body.expectedAdminCommission,
    displayId,
  });

  await ctx.em.update('RideOrder', orderId, { status: 'cancelled', iceOrder: false });
  await cancelPendingOffers(ctx, ctx.em, orderId);

  if (ctx.em.schema.has('FinanceOperationV2')) {
    await createDocOnce(ctx, ctx.em, 'FinanceOperationV2', identity.operationId, {
      operationKeyHash: identity.operationKeyHash,
      operationType: 'STAFF_CANCEL_FINANCE',
      status: 'COMPLETED',
      actorAccountId: actor?.$id || '',
      actorUserId: text(actor?.userId),
      targetAccountId: lockedDriver.$id,
      targetUserId: text(lockedDriver.userId),
      amount: finance.amount,
      referenceId: orderId,
      errorCode: choice,
      createdAt: finance.timestamp,
      completedAt: finance.timestamp,
    });
  }

  await emitCancelNotifications(ctx, ctx.em, order, actor?.name || actor?.userId || 'System');

  return {
    orderId,
    status: 'cancelled',
    choice: finance.choice,
    amount: finance.amount,
    appCommission: finance.appCommission,
    adminCommission: finance.adminCommission,
    walletDelta: finance.walletDelta,
    duplicate: false,
  };
}

async function cancelLocalGeneric(ctx, actor, body) {
  if (cleanRole(actor?.role) === 'customer') {
    const { legacy } = await import('../compat/functions.js');
    return legacy().hooks.customerSearchingCancel(ctx.api, actor, body);
  }
  const orderId = text(body.orderId, 128);
  if (!orderId) fail(400, 'VALIDATION_ERROR', 'orderId is required');
  await ctx.client.query('SELECT "$id" FROM app."RideOrder" WHERE "$id"=$1 FOR UPDATE', [orderId]);
  const order = await ctx.em.get('RideOrder', orderId);
  requireCreatorOrStaff(actor, order);

  const status = norm(order.status);
  if (status === 'cancelled') {
    return { orderId, status: 'cancelled', duplicate: true, feeCredited: false };
  }
  if (status === 'completed') {
    fail(409, 'ORDER_CANCEL_STATE_INVALID', 'Completed orders cannot be cancelled');
  }
  await assertNotArrivedOrDeparted(ctx, order);

  // Accepted App orders MUST go through the 3-choice confirmation flow (Creator AND Staff).
  if (order.isManualTrip !== true && ACCEPTED_STATUSES.has(status) && hasAcceptedDriver(order)) {
    fail(
      409,
      'STAFF_CANCEL_FINANCE_REQUIRED',
      'Choose Driver compensation, commission deduction, or No Fee before cancelling this accepted App Order'
    );
  }

  await ctx.em.update('RideOrder', orderId, { status: 'cancelled', iceOrder: false });
  await cancelPendingOffers(ctx, ctx.em, orderId);
  await emitCancelNotifications(ctx, ctx.em, order, actor?.name || actor?.userId || 'System');
  return { orderId, status: 'cancelled', duplicate: false, feeCredited: false };
}

export const ORDER_CANCEL_HANDLERS = {
  STAFF_CANCEL_FINANCE_PREVIEW: previewLocal,
  STAFF_CANCEL_ORDER_WITH_FINANCE: cancelLocalWithFinance,
  CANCEL_ORDER: cancelLocalGeneric,
};
