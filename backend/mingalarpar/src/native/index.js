// Native business-ops actions (new server code, same envelope and session rules as the original function).
import { runNative, legacy } from '../compat/functions.js';
import { WALLET_HANDLERS } from './wallet.js';
import {PHONE_BAN_HANDLERS} from './phone-bans.js';
import {SAVED_SNAPSHOT_HANDLERS} from './saved-snapshot.js';
import {ACCOUNT_HANDLERS,PUBLIC_ACCOUNT_HANDLERS} from './accounts.js';
import {prepareCommand,finishCommand,requestHash} from '../commands.js';
import {verifyMediaReferences} from '../public/media.js';
import {CUSTOMER_DISPATCH_HANDLERS} from '../customer/dispatch.js';
import {CUSTOMER_DEMAND_HANDLERS} from './customer-demand.js';
import {ORDER_EVENT_HANDLERS} from './order-events.js';
import {ORDER_CANCEL_HANDLERS} from './order-cancel.js';
import {PRIVATE_CHAT_ADMIN_HANDLERS} from './private-chat-admin.js';
import {PUBLIC_TICKER_BANNER_HANDLERS,TICKER_BANNER_HANDLERS} from './ticker-banner.js';
import {ACTIVE_TAXI_HANDLERS} from './active-taxis.js';
import {settlementHandlers} from '../federation/commission.js';
import {federation} from '../federation/runtime.js';
const TRANSFER_RECORD_HANDLERS=settlementHandlers(federation);

// Do not override Mingalarpar actions with Call Me-specific behavior.
const HANDLERS = { ...ACTIVE_TAXI_HANDLERS, ...CUSTOMER_DISPATCH_HANDLERS,...CUSTOMER_DEMAND_HANDLERS, ...SAVED_SNAPSHOT_HANDLERS, ...PHONE_BAN_HANDLERS, ...WALLET_HANDLERS,...ACCOUNT_HANDLERS,...PUBLIC_ACCOUNT_HANDLERS,...PUBLIC_TICKER_BANNER_HANDLERS,...TICKER_BANNER_HANDLERS,...ORDER_EVENT_HANDLERS,...ORDER_CANCEL_HANDLERS,...PRIVATE_CHAT_ADMIN_HANDLERS,...TRANSFER_RECORD_HANDLERS };
export const NATIVE_ACTIONS = new Set(Object.keys(HANDLERS));

/** Same response envelope and error mapping as the original business-ops handler. */
export async function handleNative(action, body, log = () => {}) {
  try {
    const result = await runNative(async (ctx) => {
      const publicHandler=PUBLIC_ACCOUNT_HANDLERS[action]||PUBLIC_TICKER_BANNER_HANDLERS[action];
      const anonTickerUpdate=action==='TICKER_BANNER_UPDATE'&&!String(body?.sessionToken||'').trim();
      const command=(publicHandler||anonTickerUpdate)?null:await prepareCommand(ctx.client,'callmetaxi-v39-business-ops-v1',body,requestHash(body),legacy().actorFromSession,ctx.api);
      if(command?.cached)return command.cached.body.result;
      const actor=(publicHandler||anonTickerUpdate)?null:command?.actor||await legacy().actorFromSession(ctx.api,body);
      if(actor)await verifyMediaReferences(ctx.em,actor,body);
      const result=await HANDLERS[action](ctx,actor,body);
      await finishCommand(ctx.client,command,{status:200,body:{ok:true,action,result}});
      return result;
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
