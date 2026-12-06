// Parameterized SQL counterparts to policy row filters. Run BEFORE pagination
// and projection so unrelated users cannot crowd a member's rows off a page.
import {equalsOf} from './policy.js';
export function readScope(collection,actor,queries,em,decision) {
  if(!decision.filter)return null;
  const staff=['superadmin','admin','monitor'].includes(actor.role);
  const identities=[actor.userId,actor.phone].filter(Boolean);
  return p=>{
    const mine=fields=>{
      const available=fields.filter(k=>em.col(collection).attrs.has(k));
      if(!available.length)return 'false';
      const value=p(identities);
      return '('+available.map(k=>`"${k}"=ANY(${value})`).join(' OR ')+')';
    };
    switch(collection) {
      case 'UserAccount':return `(${staff?'true':`"$id"=${p(actor.$id)}`}) AND NOT EXISTS
        (SELECT 1 FROM backend_account_archive archived WHERE archived.account_id=app."UserAccount"."$id")`;
      case 'DriverProfile':return `phone=${p(actor.phone)}`;
      case 'RideOrder':return actor.kind==='customer'?`"creatorId"=${p(actor.userId)}`:
        `(${mine(['creatorId','createdBy','acceptedById','acceptedBy'])} OR
          (lower(coalesce(status,''))='pending' AND NOT coalesce("isManualTrip",false) AND
           NOT(coalesce("customerPortalOrder",false) AND upper(coalesce("dispatchWave",''))='STAFF')))`;
      case 'TripRecord':return mine(['driverId','driverPhone','creatorId','createdBy']);
      case 'DispatchOffer':return `"userId"=${p(actor.userId)}`;
      case 'ChatMessage': {
        if(staff)return 'true';
        const allowed=p(identities),user=p(actor.userId),phone=p(actor.phone);
        const bodyExpr=`coalesce(NULLIF(text,''),message,'')`;
        const globalBanner=actor.kind==='customer'
          ?`("chatCategory"='system_notifications' AND "channelId"='global' AND ((${bodyExpr} LIKE 'ACCEPT_NOTI_V4|%' AND split_part(${bodyExpr},'|',6)=${phone}) OR (${bodyExpr} LIKE 'FREEZE_NOTI|%' AND split_part(${bodyExpr},'|',3)=${phone})))`
          :`("chatCategory"='system_notifications' AND "channelId"='global' AND (${bodyExpr} LIKE 'ACCEPT_NOTI_V4|%' OR ${bodyExpr} LIKE 'ACCEPT_NOTI_V3|%' OR ${bodyExpr} LIKE 'ACCEPT_NOTI_V2|%' OR ${bodyExpr} LIKE 'ACCEPT_NOTI|%' OR ${bodyExpr} LIKE 'FREEZE_NOTI|%' OR (${bodyExpr} LIKE 'CANCEL_NOTI|%' AND split_part(${bodyExpr},'|',4)=${phone})))`;
        return `(("chatCategory" IN ('support_chats','system_notifications') AND "channelId"=ANY(${allowed}))
          OR ${globalBanner}
          ${actor.kind==='user'?"OR \"chatCategory\"='public_messages'":''}
          OR ("chatCategory"='private_messages' AND EXISTS(SELECT 1 FROM app."RideOrder" r WHERE r."$id"=app."ChatMessage"."channelId"
            AND (r."creatorId"=${user} OR r."acceptedById"=${user} OR r."createdBy"=${phone} OR r."acceptedBy"=${phone}))))`;
      }
      case 'TopUpRecord':return mine(['userId','driverPhone']);
      case 'RedeemCode': {
        const codes=equalsOf(queries).code;
        return codes?.length===1?`code=${p(codes[0])}`:mine(['createdBy']);
      }
      case 'WalletHistory':return mine(['userId']);
      case 'AppVersionTracking':return mine(['phone']);
      default:throw new Error('Missing SQL ownership scope for '+collection);
    }
  };
}
