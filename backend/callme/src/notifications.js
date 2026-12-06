// Primary recipient-bound delivery. Explicitly disabled delivery is only a simulation.
import crypto from 'node:crypto';
import * as app from 'firebase-admin/app';
import {getMessaging as realMessaging} from 'firebase-admin/messaging';
import {createPrimarySender,restrictedPrimaryPush,restrictedPushConfig,toRestrictedMessage} from './push-transport.js';
import {recipientMessaging} from './push-recipients.js';
let suppressed=0;
const CAPTURE_PIN={project:'callmetaxi-578f3',package:'com.christayza.pickuptaxi'};
const captureMode=()=>{
  if(process.env.NODE_ENV!=='test')return false;
  const url=process.env.PUSH_CAPTURE_URL||'';
  if(!url.startsWith('http://'))return false;
  try{return /_test$/.test(new URL(process.env.DATABASE_URL||'').pathname);}catch{return false;}
};
const shadowMode=()=>process.env.PUSH_DELIVERY_ENABLED==='false'&&!captureMode();
function realAllowed(){
  if(process.env.PUSH_DELIVERY_ENABLED==='false')throw new Error('Push delivery is disabled; delivery is explicitly disabled');
}
const shadow={
  async sendEachForMulticast(message){
    const tokens=message.tokens||[];suppressed+=tokens.length;
    return {simulated:true,successCount:tokens.length,failureCount:0,
      responses:tokens.map(()=>({success:true,messageId:'disabled-suppressed-no-delivery'}))};
  },
  async send(){suppressed++;return 'disabled-suppressed-no-delivery';},
  async sendEach(messages){return shadow.sendEachForMulticast({tokens:messages.map(()=>null)});},
};
const resolveCallMeTokens=async tokens=>{
  const {pool}=await import('./db.js');return (await pool.query(`
   SELECT "fcmToken" AS token,phone,"userId" FROM app."UserAccount" WHERE "fcmToken"=ANY($1) AND coalesce("bannedUntil",0)<=$2
   UNION ALL SELECT "fcmToken" AS token,phone,"userId" FROM app."Customer" WHERE "fcmToken"=ANY($1) AND coalesce("bannedUntil",0)<=$2`,[tokens,Date.now()])).rows;
};
let captured;
function captureMessaging(){
  return captured||=recipientMessaging({
    resolve:resolveCallMeTokens,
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
let restricted;
function primaryMessaging(){
 restrictedPushConfig();
 return restricted||=recipientMessaging({send:createPrimarySender().send,onSuppress:()=>suppressed++,resolve:resolveCallMeTokens});
}
export const getApps=()=>{if(captureMode())return [{name:'test-capture'}];if(shadowMode())return [{name:'disabled-suppressed-no-delivery'}];if(restrictedPrimaryPush()){restrictedPushConfig();return [{name:'restricted-primary'}];}realAllowed();return app.getApps();};
export const initializeApp=(...args)=>{if(captureMode()||shadowMode()||restrictedPrimaryPush())return getApps()[0];realAllowed();return app.initializeApp(...args);};
export const cert=(...args)=>{if(captureMode()||shadowMode()||restrictedPrimaryPush())return {};realAllowed();return app.cert(...args);};
export const getMessaging=()=>{if(captureMode())return captureMessaging();if(shadowMode())return shadow;if(restrictedPrimaryPush())return primaryMessaging();realAllowed();return realMessaging();};
export const notificationStats=()=>({deliveryEnabled:!shadowMode()&&process.env.PUSH_DELIVERY_ENABLED!=='false',
  shadowMode:shadowMode(),captureMode:captureMode(),restrictedPackage:restrictedPrimaryPush()?restrictedPushConfig().package:null,suppressed,simulatedResponsesAreNotDeliveryProof:true});
// The captured order-alert function used the removed Firebase namespace API.
// Adapt just that API shape to the modular SDK; do not alter dispatch rules.
export default {get apps(){return getApps();},initializeApp,credential:{cert},messaging:getMessaging};
