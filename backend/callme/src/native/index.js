// Native business-ops actions (new server code, same envelope and session rules as the original function).
import { runNative, legacy } from '../compat/functions.js';
import { LIVE_HANDLERS } from './ride-location.js';
import { WALLET_HANDLERS } from './wallet.js';
import {PHONE_BAN_HANDLERS} from './phone-bans.js';
import {SAVED_SNAPSHOT_HANDLERS} from './saved-snapshot.js';
import { ACTIVE_USER_HANDLERS } from './active-users.js';
import {ORDER_EVENT_HANDLERS} from './order-events.js';
import {ACTIVE_TAXI_HANDLERS} from './active-taxis.js';
import { CUSTOMER_DEMAND_HANDLERS } from './customer-demand.js';
import { ORDER_CANCEL_HANDLERS } from './order-cancel.js';
import { PRIVATE_CHAT_ADMIN_HANDLERS } from './private-chat-admin.js';
import { PUBLIC_TICKER_BANNER_HANDLERS, TICKER_BANNER_HANDLERS } from './ticker-banner.js';
import {settlementHandlers} from '../federation/commission.js';
import {federation} from '../federation/runtime.js';
const TRANSFER_RECORD_HANDLERS=settlementHandlers(federation);

const HANDLERS = { ...ACTIVE_TAXI_HANDLERS, ...ORDER_EVENT_HANDLERS, ...ORDER_CANCEL_HANDLERS, ...PRIVATE_CHAT_ADMIN_HANDLERS, ...PUBLIC_TICKER_BANNER_HANDLERS, ...TICKER_BANNER_HANDLERS, ...SAVED_SNAPSHOT_HANDLERS, ...PHONE_BAN_HANDLERS, ...LIVE_HANDLERS, ...WALLET_HANDLERS, ...ACTIVE_USER_HANDLERS, ...CUSTOMER_DEMAND_HANDLERS, ...TRANSFER_RECORD_HANDLERS };
export const NATIVE_ACTIONS = new Set(Object.keys(HANDLERS));

/** Same response envelope and error mapping as the original business-ops handler. */
export async function handleNative(action, body, log = () => {}) {
  try {
    const result = await runNative(async (ctx) => {
      const publicHandler = PUBLIC_TICKER_BANNER_HANDLERS[action];
      const anonTickerUpdate = action === 'TICKER_BANNER_UPDATE' && !String(body?.sessionToken || '').trim();
      const actor = (publicHandler || anonTickerUpdate) ? null : await legacy().actorFromSession(ctx.api, body);
      return HANDLERS[action](ctx, actor, body);
    }, { isolation: 'READ COMMITTED' }); // advisory/row locks + latest committed rows
    return { status: 200, body: { ok: true, action, result } };
  } catch (e) {
    if (e?.publicCode) return { status: e.status || 400, body: { ok: false, code: e.publicCode, message: e.message } };
    if (e?.body && Number.isInteger(e.status)) { // AppwriteError from the original Api class
      return { status: e.status === 409 ? 409 : 500, body: { ok: false, code: 'BACKEND_ERROR', message: e.message } };
    }
    if (e?.type && Number.isInteger(e.status)) { // EmulatorError (e.g. increment below min)
      return { status: e.status === 409 ? 409 : 400, body: { ok: false, code: 'BACKEND_ERROR', message: e.message } };
    }
    log(e?.stack || String(e));
    return { status: 500, body: { ok: false, code: 'INTERNAL_ERROR', message: 'Operation failed' } };
  }
}
