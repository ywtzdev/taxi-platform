import crypto from 'node:crypto';
const MUTATIONS=new Set(`CUSTOMER_OFFER_AUDIO_COMPLETE CUSTOMER_DISPATCH_SETTINGS_UPDATE CUSTOMER_DEMAND_UPDATE ACCOUNT_ADMIN_PERMANENT_BAN ACCOUNT_ADMIN_LIFT_PERMANENT_BAN ACCOUNT_ADMIN_CREATE ACCOUNT_ADMIN_EDIT ACCOUNT_ADMIN_RESET_VEHICLE ORDER_SYSTEM_EVENT ACCOUNT_ADMIN_ARCHIVE WALLET_DEPOSIT_SUBMIT PROFILE_SAVE REGISTRATION_REVIEW ACCOUNT_PASSCODE_CHANGE ACCOUNT_ADMIN_RESET_PASSWORD ACCOUNT_ADMIN_SET_BAN
DRIVER_REDEEM_APPLY DRIVER_REDEEM_GENERATE ANNOUNCEMENT_PUBLISH ANNOUNCEMENT_REPEAT ANNOUNCEMENT_DELETE CHAT_BELL_V1
CUSTOMER_CANCEL_SEARCH CUSTOMER_PROFILE_UPDATE CUSTOMER_RIDE_SOS CUSTOMER_REVIEW_BANK_DEPOSIT
CUSTOMER_ADMIN_SET_BAN CUSTOMER_ADMIN_RESET_PASSWORD CUSTOMER_ADMIN_DELETE CUSTOMER_ADMIN_DIRECT_TOPUP
GUIDE_USAGE_SECTION_DELETE GUIDE_USAGE_SECTION_MOVE GUIDE_USAGE_SECTION_UPDATE GUIDE_USAGE_SECTION_CREATE GUIDE_TERMS_UPDATE
DECLINE_ORDER_OFFER CREATE_ORDER MANAGE_USER_ROLE CANCEL_ORDER STAFF_CANCEL_ORDER_WITH_FINANCE COMPLETE_ORDER FINISH_MANUAL_TRIP SET_ORDER_FREEZE
MARK_ORDER_DISTANCE_THRESHOLD DECLINE_ORDER_FOR_DRIVER DELETE_ARCHIVED_ORDER SET_ORDER_STATUS_AUTHORIZED ACCEPT_ORDER
CONNECT_ORDER_CUSTOMER START_ORDER CREATE_MANUAL_TRIP ALLOCATE_ORDER_ID BIND_ORDER_ID COIN_REDEEM COIN_ADMIN_REDEEM
CUSTOMER_BANK_DEPOSIT REVIEW_WALLET_DEPOSIT CUSTOMER_CANCEL_ORDER CUSTOMER_WALLET_REDEEM_CODE
DIRECT_WITHDRAWAL DIRECT_DEPOSIT DIRECT_TRANSFER GENERATE_REDEEM SUBMIT_CASH_WITHDRAWAL REVIEW_CASH_WITHDRAWAL
REQUEST_ADMIN_COMMISSION_CLEAR APPROVE_ADMIN_COMMISSION_CLEAR SET_ORDER_LOCK RE_ALERT_ORDER PRIVATE_CHAT_SEND_SAVED_LOCATION
PROFILE_VEHICLE_CLASS_SET_ONCE PROFILE_VEHICLE_CLASS_UPDATE ORDER_RELAY_SETTINGS_UPDATE SAVED_LOCATION_CREATE
SAVED_LOCATION_UPDATE SAVED_LOCATION_DELETE SAVE_ORDER_SETTING DECLINE_STAFF_OFFER
TRANSFER_SETTLEMENT_CREATE TRANSFER_SETTLEMENT_APPROVE TRANSFER_SETTLEMENT_REJECT PRIVATE_CHAT_REQUEST_ADMIN`.split(/\s+/));
const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
const canonical=v=>Array.isArray(v)?v.map(canonical):v && typeof v==='object'?Object.fromEntries(Object.keys(v).sort().filter(k=>k!=='sessionToken').map(k=>[k,canonical(v[k])])):v;
export const requestHash=body=>crypto.createHash('sha256').update(JSON.stringify(canonical(body))).digest('hex');
export async function prepareCommand(client,functionId,body,payloadHash,actorFromSession,api) {
  const action=String(body?.action||'').toUpperCase();
  const settlement=functionId==='callmetaxi-trip-settlement-v1' && action==='SETTLE_TRIP';
  if(!settlement && !MUTATIONS.has(action))return null;
  const key=settlement?`settlement:${String(body.trip?.id||'')}`:String(body.operationKey||'').trim();
  if(!key || key.length>256 || (settlement && !body.trip?.id))fail(400,'OPERATION_KEY_REQUIRED','A stable operationKey is required for this command');
  const actor=await actorFromSession(api,body);
  if(['CREATE_ORDER','CREATE_MANUAL_TRIP','ACCEPT_ORDER','START_ORDER'].includes(action)) {
    // Serialize the operational check with a staff reset. Otherwise an order
    // could be created between the reset's active-order check and its commit.
    await client.query('SELECT "$id" FROM app."UserAccount" WHERE "$id"=$1 FOR UPDATE',[actor.$id]);
    if((await client.query('SELECT 1 FROM backend_account_vehicle_reset WHERE account_id=$1',[actor.$id])).rowCount)
      fail(428,'VEHICLE_CLASS_SETUP_REQUIRED','Choose a vehicle class before using orders');
  }
  const r=await client.query(`INSERT INTO command_receipts(actor_id,function_id,operation_key,payload_hash)
    VALUES($1,$2,$3,$4) ON CONFLICT(actor_id,function_id,operation_key)
    DO UPDATE SET operation_key=EXCLUDED.operation_key RETURNING payload_hash,response`,[actor.$id,functionId,key,payloadHash]);
  if(r.rows[0].payload_hash!==payloadHash)fail(409,'IDEMPOTENCY_CONFLICT','operationKey was already used with a different payload');
  return {actorId:actor.$id,actor,functionId,key,cached:r.rows[0].response};
}
export async function finishCommand(client,command,response) {
  if(command)await client.query(`UPDATE command_receipts SET response=$4 WHERE actor_id=$1 AND function_id=$2 AND operation_key=$3`,
    [command.actorId,command.functionId,command.key,response]);
}
