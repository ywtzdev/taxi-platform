// Shadow mode runs dispatch but cannot send real FCM notifications.
import crypto from 'node:crypto';
import * as app from 'firebase-admin/app';
import { getMessaging as realMessaging } from 'firebase-admin/messaging';
import {pool} from './db.js';
import {createPrimarySender,restrictedPrimaryPush,restrictedPushConfig,toRestrictedMessage} from './push-transport.js';
import {recipientMessaging} from './push-recipients.js';
const CAPTURE_PIN={project:'mingalarpartaxi-8cfb9',package:'com.chris.mingalarpar'};
const captureMode=()=>{
  if(process.env.NODE_ENV!=='test')return false;
  const url=process.env.PUSH_CAPTURE_URL||'';
  if(!url.startsWith('http://'))return false;
  try{return /_test$/.test(new URL(process.env.DATABASE_URL||'').pathname);}catch{return false;}
};
const enabled = () => {
 if(restrictedPrimaryPush())restrictedPushConfig();
 return process.env.PUSH_DELIVERY_ENABLED==='true';
};
let suppressed = 0;
const shadow = {
  async sendEachForMulticast(message) {
    const tokens = message.tokens || [];
    suppressed += tokens.length;
    return { successCount: tokens.length, failureCount: 0,
      responses: tokens.map(() => ({ success: true, messageId: 'shadow-no-delivery' })) };
  },
  async send() { suppressed++;return 'shadow-no-delivery'; },
  async sendEach(messages) { return shadow.sendEachForMulticast({tokens:messages.map(()=>null)}); },
};
const resolveMingalarparTokens=async tokens=>(await pool.query(`SELECT "fcmToken" AS token,phone,"userId" FROM app."UserAccount" u
  WHERE "fcmToken"=ANY($1) AND coalesce("bannedUntil",0)<=$2
  AND NOT EXISTS(SELECT 1 FROM backend_account_archive a WHERE a.account_id=u."$id")`,[tokens,Date.now()])).rows;
let captured;
function captureMessaging(){
  return captured||=recipientMessaging({
    resolve:resolveMingalarparTokens,
    onSuppress:info=>{
      suppressed++;
      fetch(process.env.PUSH_CAPTURE_URL,{method:'POST',headers:{'content-type':'application/json'},
        body:JSON.stringify({kind:'suppressed',ts:Date.now(),reason:'suppressed-unbound-recipient',token:info?.token||'',data:info?.data||{}})}).catch(()=>{});
    },
    send:async message=>{
      const payload=toRestrictedMessage(message,CAPTURE_PIN);
      const id=`projects/${CAPTURE_PIN.project}/messages/cap-${crypto.randomUUID()}`;
      await fetch(process.env.PUSH_CAPTURE_URL,{method:'POST',headers:{'content-type':'application/json'},
        body:JSON.stringify({kind:'delivered',ts:Date.now(),messageId:id,message:payload})}).catch(()=>{});
      return id;
    },
  });
}
export const getApps = () => {if(captureMode())return [{name:'test-capture'}];if(restrictedPrimaryPush()){restrictedPushConfig();return [{name:'restricted-primary'}];}return enabled() ? app.getApps() : [{ name: 'shadow-no-delivery' }];};
export const initializeApp = (...args) => !captureMode()&&enabled()&&!restrictedPrimaryPush() ? app.initializeApp(...args) : getApps()[0];
export const cert = (...args) => !captureMode()&&enabled()&&!restrictedPrimaryPush() ? app.cert(...args) : {};
// FCM tokens belong to installations, not accounts. Resolve the current unique
// account at delivery and stamp every payload, so an old queued push cannot be
// shown to the next account signing in on that installation.
export async function recipientPayloads(message,resolve=resolveMingalarparTokens) {
  const tokens=message.tokens||[message.token],rows=await resolve(tokens),owners=new Map();
  for(const row of rows) {const matches=owners.get(row.token)||[];matches.push(row);owners.set(row.token,matches);}
  return tokens.map(token=>{
    const candidates=owners.get(token)||[];
    if(candidates.length!==1||!candidates[0].phone||!candidates[0].userId)return null;
    const account=candidates[0];
    if(message.data?.recipientPhone&&message.data.recipientPhone!==String(account.phone)||message.data?.recipientUserId&&message.data.recipientUserId!==String(account.userId))return null;
    const copy={...message,data:{...message.data,recipientPhone:String(account.phone),recipientUserId:String(account.userId)}};
    delete copy.tokens;copy.token=token;return copy;
  });
}
const protectedMessaging={
  async sendEachForMulticast(message) {
    const messages=await recipientPayloads(message),responses=new Array(messages.length);
    let next=0;
    // Bound FCM concurrency while preserving the response-to-token ordering used
    // by legacy invalid-token cleanup. Unknown/ambiguous identities are not sent.
    await Promise.all(Array.from({length:Math.min(8,messages.length)},async()=>{
      for(;;){const index=next++;if(index>=messages.length)return;const target=messages[index];
        if(!target){suppressed++;responses[index]={success:true,messageId:'suppressed-unbound-recipient'};continue;}
        try{responses[index]={success:true,messageId:await realMessaging().send(target)};}
        catch(error){responses[index]={success:false,error};}
      }
    }));
    const successCount=responses.filter(r=>r.success).length;
    return {successCount,failureCount:responses.length-successCount,responses};
  },
  async send(message) {
    const [target]=await recipientPayloads(message);
    if(!target){suppressed++;return 'suppressed-unbound-recipient';}return realMessaging().send(target);
  },
};
let restricted;
export const getMessaging = () => {
 if(captureMode())return captureMessaging();
 if(restrictedPrimaryPush()){
  restrictedPushConfig();return restricted||=recipientMessaging({send:createPrimarySender().send,onSuppress:()=>suppressed++,resolve:resolveMingalarparTokens});
 }
 return enabled() ? protectedMessaging : shadow;
};
export const notificationStats = () => ({ deliveryEnabled: enabled(), captureMode: captureMode(), suppressed });
export default { get apps() { return getApps(); }, initializeApp, credential: { cert }, messaging: getMessaging };
