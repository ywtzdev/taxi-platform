// Who may read / write which collection through the public documents API and realtime.
//
// Derived from every direct database call in the Android app (236 call sites, see docs/public-api.md).
// On Appwrite all of these collections were read/create/update/delete("any"): anyone with the project id
// could read passcode hashes and set balances. Here:
//   * nobody receives UserAccount.passcode / RegistrationRequest passcode+token (the app never reads them)
//   * money fields (balance, cashWallet, customerTripBalance, walletBalance) only change by staff
//     or through server actions (DRIVER_REDEEM_APPLY / DRIVER_REDEEM_GENERATE)
//   * sessions, finance ledgers, dispatch internals are never exposed
//   * customers see only their own orders / chats
// A rule returns normally to allow, throws Denied to refuse (HTTP 401 user_unauthorized, like Appwrite).
import { STAFF, rank, roleOf } from './session.js';

export class Denied extends Error {
  constructor(message = 'The current user is not authorized to perform the requested action.') { super(message); this.status = 401; this.type = 'user_unauthorized'; }
}
const deny = (m) => { throw new Denied(m); };
const s = (v) => (v == null ? '' : String(v)).trim();
const isStaff = (a) => STAFF.has(a.role);
const isManager = (a) => a.role === 'superadmin' || a.role === 'admin';
const authed = (a) => a.kind !== 'anon';
const member = (a) => a.kind === 'user'; // any UserAccount role (driver / staff), not a customer
const mine = (a, ...vals) => vals.map(s).filter(Boolean).some((v) => v === a.phone || v === a.userId);
const allowGlobalSystemNoti = (a, d) => {
  if (d.chatCategory !== 'system_notifications' || s(d.channelId) !== 'global') return false;
  const t = s(d.text || d.message);
  if (!t) return false;
  if (a.kind === 'customer' || a.role === 'customer') {
    if (t.startsWith('ACCEPT_NOTI_V4|')) return s(t.split('|')[5]) === a.phone;
    if (t.startsWith('FREEZE_NOTI|')) return s(t.split('|')[2]) === a.phone;
    return false;
  }
  // Non-staff drivers/creators: order-lifecycle banner notices only (never Staff top-ups or ADMIN_CHAT_REQ alerts).
  if (t.startsWith('ACCEPT_NOTI_V4|') || t.startsWith('ACCEPT_NOTI_V3|') || t.startsWith('ACCEPT_NOTI_V2|') || t.startsWith('ACCEPT_NOTI|')) return true;
  if (t.startsWith('FREEZE_NOTI|')) return true;
  if (t.startsWith('CANCEL_NOTI|')) return s(t.split('|')[3]) === a.phone;
  return false;
};

const MONEY = ['balance', 'cashWallet', 'customerTripBalance', 'walletBalance'];
const touches = (data, keys) => keys.some((k) => Object.prototype.hasOwnProperty.call(data || {}, k));
const onlyKeys = (data, allowed) => Object.keys(data || {}).every((k) => allowed.includes(k));
const pickKeys = (doc, allowed) => Object.fromEntries(Object.entries(doc).filter(([k]) => k.startsWith('$') || allowed.includes(k)));
const stripKeys = (doc, hidden) => { const c = { ...doc }; for (const k of hidden) delete c[k]; return c; };

/** Parse Appwrite JSON queries -> equal filters (attribute -> values). */
export function equalsOf(queries) {
  const out = {};
  for (const q of queries || []) {
    try { const j = JSON.parse(q); if (j.method === 'equal' && j.attribute) out[j.attribute] = (j.values || []).map(s); } catch { /* ignored, emulator rejects it */ }
  }
  return out;
}

const PUBLIC_READ = { read: () => ({}) };
const NO_ACCESS = { read: () => deny(), create: () => deny(), update: () => deny(), delete: () => deny() };

// read(actor, {queries}) -> { filter?(doc, actor, ctx), project?(doc, actor, ctx), strip?: string[], maxLimit?: number, select?: string[] }
const RULES = {
  UserAccount: {
    read(a, { queries }) {
      if (isStaff(a)) return { strip: ['passcode'] };
      if (authed(a)) {
        return {
          project: (d) => d.$id === a.$id
            ? stripKeys(d, ['passcode'])
            : pickKeys(d, ['userId', 'publicUserId', 'name', 'role', 'phone', 'profileImageUrl', 'vehicleClass']),
        };
      }
      // Before login the app only asks "is this phone registered?" (RegistrationRepository).
      if (equalsOf(queries).phone?.length !== 1) deny();
      return { select: ['$id', 'phone', 'role'], maxLimit: 1 };
    },
    create(a, data) {
      if (!isStaff(a)) deny();
      if (rank(data.role) > rank(a.role)) deny('You cannot create an account above your own role.');
    },
    update(a, before, data) {
      const self = a.$id === before.$id;
      if (self && onlyKeys(data, ['fcmToken', 'currentDeviceId', 'name', 'passcode', 'firstLogin', 'profileImageUrl'])) return;
      if (!isStaff(a)) deny();
      if (!self && a.role !== 'superadmin' && rank(before.role) > rank(a.role)) deny();
      if ('role' in data && a.role !== 'superadmin' && rank(data.role) > rank(a.role)) deny();
    },
    delete(a, before) {
      if (!isManager(a)) deny();
      if (a.role !== 'superadmin' && rank(before.role) > rank(a.role)) deny();
    },
  },
  DriverProfile: {
    read: (a) => {
      if (!authed(a)) deny();
      if (isStaff(a)) return {};
      return {
        project: (d) => s(d.phone) === a.phone
          ? d
          : pickKeys(d, ['phone', 'name', 'carType', 'carNo', 'hasCng', 'vehicleClass', 'profileImageUrl', 'profilePicBase64']),
      };
    },
    create: (a, data) => { if (!(member(a) && (isStaff(a) || s(data.phone) === a.phone))) deny(); },
    update: (a, before, data) => {
      if (!member(a)) deny();
      if (isStaff(a)) return;
      if (s(before.phone) !== a.phone || ('phone' in data && s(data.phone) !== a.phone)) deny();
    },
    delete: (a) => { if (!isStaff(a)) deny(); },
  },
  RideOrder: {
    read: (a) => {
      if (member(a) && isStaff(a)) return {};
      // A start-only Customer order in Staff review (dispatchWave STAFF) is for SuperAdmin/Admin/Monitor only:
      // drivers never see it until a staff member releases it to the distance dispatch.
      if (member(a)) return { filter: (d) => !(d.customerPortalOrder === true && s(d.dispatchWave).toUpperCase() === 'STAFF') &&
        (d.transferDirection!=='out'||mine(a,d.creatorId,d.createdBy)) };
      if (a.kind === 'customer') return { filter: (d) => s(d.creatorId) === a.userId };
      return deny();
    },
  },
  DispatchOffer: {
    read: (a) => {
      if (!member(a)) deny();
      // Even staff get only their own signal; no coordinates/other recipients.
      // This never grants visibility/acceptance: DISPATCH_MY_OFFERS still decides.
      return { filter: (d) => s(d.userId) === a.userId, select: ['orderId', 'userId', 'status'] };
    },
  },
  TripRecord: {
    read: (a) => {
      if (!member(a)) deny();
      return isStaff(a) ? {} : { filter: (d) => mine(a, d.driverId, d.driverPhone, d.creatorId, d.createdBy) };
    },
  },
  ChatMessage: {
    read(a) {
      if (member(a) && isStaff(a)) return {};
      if (member(a)) {
        return {
          filter: (d, _a, ctx) =>
            (d.chatCategory === 'public_messages' && !(process.env.FEDERATION_ENABLED === 'true' && d.transferId)) ||
            (['support_chats', 'system_notifications'].includes(d.chatCategory) && mine(a, d.channelId)) ||
            allowGlobalSystemNoti(a, d) ||
            (d.chatCategory === 'private_messages' && ctx.customerOrders?.has(s(d.channelId))),
          needsCustomerOrders: true,
        };
      }
      if (a.kind === 'customer') return { filter: (d, _a, ctx) => mine(a, d.channelId, d.senderPhone, d.senderId) || allowGlobalSystemNoti(a, d) || ctx.customerOrders?.has(s(d.channelId)) , needsCustomerOrders: true };
      return deny();
    },
    create(a, data) {
      if (member(a)) {
        if (s(data.senderId) === 'system') return; // the app writes system notices itself
        if (!mine(a, data.senderPhone, data.senderId)) deny('senderPhone must be your own phone.');
        return;
      }
      if (a.kind === 'customer' && s(data.senderId) !== 'system' && mine(a, data.senderPhone)) return;
      deny();
    },
    update(a, before, data) {
      if (!member(a)) deny();
      if (touches(data, ['senderId', 'senderPhone', 'senderName', 'senderRole', 'channelId', 'chatCategory']) && !isStaff(a)) deny();
    },
    delete: (a) => { if (!isStaff(a)) deny(); },
  },
  ActiveDriverLocation: {
    read: (a) => { if (!member(a)) deny(); return {}; },
    create: (a, data) => { if (!member(a) || s(data.phone) !== a.phone) deny(); },
    update: (a, before, data) => { if (!member(a) || s(before.phone) !== a.phone || ('phone' in data && s(data.phone) !== a.phone)) deny(); },
    delete: (a, before) => { if (!member(a) || !(isStaff(a) || s(before.phone) === a.phone)) deny(); },
  },
  AppSettings: {
    read: () => ({}),
    create: (a) => { if (a.role !== 'superadmin') deny(); },
    update: (a) => { if (a.role !== 'superadmin') deny(); },
  },
  AppUpdateSettings: PUBLIC_READ,
  AnnouncementV1: PUBLIC_READ,
  AppGuideContentV1: PUBLIC_READ,
  AppGuideUsageSectionV2: PUBLIC_READ,
  AppGuideUsageImageV1: PUBLIC_READ,
  TickerBannerV1: {
    read: () => ({}),
    create: () => deny(),
    update: () => deny(),
    delete: () => deny(),
  },
  TopUpRecord: {
    read: (a) => { if (isStaff(a)) return {}; if (member(a)) return { filter: (d) => mine(a, d.userId, d.driverPhone) }; return deny(); },
    create: (a, data) => {
      if (isStaff(a)) return;
      if (!member(a) || s(data.userId) !== a.userId || s(data.driverPhone) !== a.phone || s(data.status).toLowerCase() !== 'pending') deny();
    },
    update: (a) => { if (!isStaff(a)) deny(); },
  },
  RedeemCode: {
    read: (a, { queries }) => {
      if (isStaff(a)) return {};
      if (!member(a)) deny();
      const code = equalsOf(queries).code;
      if (code?.length === 1) return { filter: (d) => s(d.code) === code[0] }; // redeem by exact code
      return { filter: (d) => mine(a, d.createdBy) };
    },
    create: (a) => { if (!isStaff(a)) deny('Use DRIVER_REDEEM_GENERATE.'); },
    update: (a) => { if (!isStaff(a)) deny('Use DRIVER_REDEEM_APPLY.'); },
  },
  WalletHistory: {
    read: (a) => { if (isStaff(a)) return {}; if (member(a)) return { filter: (d) => mine(a, d.userId) }; return deny(); },
    create: (a) => { if (!isStaff(a)) deny(); },
  },
  RegistrationRequest: {
    read(a, { queries }) {
      if (isStaff(a)) return {};
      if (equalsOf(queries).phone?.length !== 1) deny();
      return {select:['$id','phone','status','userId','selectedRole','declineReason'],maxLimit:1};
    },
    create(a, data) {
      if (isStaff(a)) return;
      if (s(data.status).toLowerCase() !== 'pending' || s(data.selectedRole) || Number(data.initialWallet || 0) !== 0 || s(data.userId) || s(data.reviewedBy) || Number(data.reviewedAt || 0) !== 0) deny();
    },
    update(a, before, data) {
      if (isStaff(a)) return;
      // Re-applying after a decline (RegistrationRepository): same phone, back to pending, no review fields.
      if (s(before.status).toLowerCase() !== 'declined' || ('phone' in data && s(data.phone) !== s(before.phone))) deny();
      RULES.RegistrationRequest.create(a, { ...before, ...data, reviewedBy: data.reviewedBy ?? '', reviewedAt: data.reviewedAt ?? 0, userId: data.userId ?? '', selectedRole: data.selectedRole ?? '', initialWallet: data.initialWallet ?? 0 });
    },
  },
  SystemCounters: {
    read: (a) => { if (!member(a)) deny(); return {}; },
    create: (a) => { if (!member(a)) deny(); },
    update: (a, before, data) => { if (!member(a) || !onlyKeys(data, ['count'])) deny(); },
  },
  AppVersionTracking: {
    read: (a) => { if (!authed(a)) deny(); return isStaff(a) ? {} : { filter: (d) => mine(a, d.phone) }; },
    create: (a, data) => { if (!authed(a) || !mine(a, data.phone)) deny(); },
    update: (a, before) => { if (!authed(a) || !(isStaff(a) || mine(a, before.phone))) deny(); },
  },
  UpdateLogs: { create: (a, data) => { if (!authed(a) || !mine(a, data.userId)) deny(); } },
  ChatExpiration: { create: (a) => { if (!member(a)) deny(); } },
};

export function rule(collection) { return RULES[collection] || NO_ACCESS; }
export function check(op, collection, actor, ...args) {
  const r = rule(collection)[op];
  if (!r) deny();
  return r(actor, ...args);
}
export const REALTIME_COLLECTIONS = new Set(['ChatMessage', 'RideOrder', 'TripRecord', 'ActiveDriverLocation', 'AnnouncementV1',
  'TopUpRecord', 'RedeemCode', 'WalletHistory', 'RegistrationRequest', 'UserAccount', 'DriverProfile', 'AppSettings', 'AppUpdateSettings', 'DispatchOffer', 'TickerBannerV1']);
export { MONEY, roleOf };

/** Apply a read decision to documents (row filter + field strip/select). */
export function shape(docs, decision, actor, ctx = {}) {
  let out = docs;
  if (decision.filter) out = out.filter((d) => decision.filter(d, actor, ctx));
  if (decision.project) out = out.map((d) => decision.project(d, actor, ctx));
  if (decision.select) out = out.map((d) => Object.fromEntries(Object.entries(d).filter(([k]) => k.startsWith('$') || decision.select.includes(k))));
  if (decision.strip?.length) out = out.map((d) => { const c = { ...d }; for (const k of decision.strip) delete c[k]; return c; });
  if (decision.maxLimit) out = out.slice(0, decision.maxLimit);
  return out;
}
