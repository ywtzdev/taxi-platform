// Reproducible transport adaptation. Original live sources remain hash-verified.
import fs from 'node:fs';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

export const DEFINITIONS = {
  'callmetaxi-v39-business-ops-v1': ['business-ops', 'main.js', 'request'],
  'callmetaxi-trip-settlement-v1': ['settlement', 'main.js', 'request'],
  'callmetaxi-push-events-v2': ['push-events', 'main.js', 'auto'],
  'callmetaxi-order-alerts-v1': ['order-alerts', 'main.js', 'auto'],
  'mingalarpar-dispatch-control-v1': ['dispatch-control', 'main.js', 'request'],
  'mingalarpar-order-expiry-v2': ['expiry', 'worker.mjs', 'auto'],
  'mingalarpar-expiry-scheduler-v2': ['expiry', 'scheduler.mjs', 'auto'],
  'mingalarpar-expiry-watchdog-v2': ['expiry', 'watchdog.mjs', 'auto'],
  'mingalarpar-topup-id-guard-v1': ['topup-guard', 'main.js', 'auto'],
};
const root = new URL('../legacy/', import.meta.url);
// Accept path: the claim reveal time is the maximum revealNotBefore over this order's offers. The captured
// code pages through every offer row (1,300+ on a GLOBAL order) inside each concurrent accept; one indexed
// query returns the same maximum.
const MAX_REVEAL_PAGED=`  let offset=0,maxReveal=Number(fallback||0);
  const pageSize=100,maxRows=5000;
  while(offset<maxRows){
    const page=await api.list(DISPATCH_OFFERS,[
      query("equal","orderId",[orderId]),
      query("offset",undefined,[offset]),
      query("limit",undefined,[pageSize])
    ]);
    const rows=page.documents||[];
    for(const row of rows)maxReveal=Math.max(maxReveal,Number(row?.revealNotBefore||0));
    if(rows.length<pageSize)return maxReveal;
    offset+=rows.length;
  }
  throw new ClientError("Dispatch offer state is too large to verify safely",409,"DISPATCH_OFFER_STATE_TOO_LARGE");`;
const MAX_REVEAL_QUERY=`  const top=await api.list(DISPATCH_OFFERS,[query("equal","orderId",[orderId]),query("isNotNull","revealNotBefore"),
    query("orderDesc","revealNotBefore"),query("select",undefined,["revealNotBefore"]),query("limit",undefined,[1])]);
  return Math.max(Number(fallback||0),Number(top.documents?.[0]?.revealNotBefore||0));`;
export const META = JSON.parse(fs.readFileSync(new URL('SOURCES.json', root), 'utf8')).functions;
// MINGALARPAR_AUTO_FREEZE_SCHEDULE_V1 / _SETTINGS_V1: the owner-approved adjustable auto freeze/cancel,
// prepared for Appwrite Cloud and not yet deployed there. The exact edits (live capture -> production repo)
// are in auto-freeze-patches.json; each must match exactly once or the build stops.
const AUTO_FREEZE_PATCHES = JSON.parse(fs.readFileSync(new URL('./auto-freeze-patches.json', import.meta.url), 'utf8'));
export function autoFreezePatch(key, text) {
  let out = text;
  for (const [before, after] of AUTO_FREEZE_PATCHES[key] || []) {
    if (out.split(before).length !== 2) throw new Error(`Auto freeze adapter no longer matches captured source: ${key}`);
    out = out.replace(before, after);
  }
  return out;
}
const EXPIRY_IMPORTS = [['"./expiry.mjs"', '"./expiry.mjs.runtime.js"'], ['"./runtime-v2.mjs"', '"./runtime-v2.mjs.runtime.js"']];
function expiryImports(text) { let out = text; for (const [a, b] of EXPIRY_IMPORTS) out = out.replaceAll(a, b); return out; }
function buildExpirySupport() {
  for (const name of ['expiry.mjs', 'runtime-v2.mjs']) {
    const source = fs.readFileSync(new URL(`expiry/${name}`, root), 'utf8');
    // The three expiry functions share one folder; the watchdog deployment carries the newest copy.
    const wants = META.filter(f => DEFINITIONS[f.$id]?.[0] === 'expiry').map(f => f.sourceFiles.find(x => x.file === `src/${name}`)?.sha256);
    if (!wants.includes(crypto.createHash('sha256').update(source).digest('hex'))) throw new Error(`Captured source integrity failure: expiry/${name}`);
    const out = expiryImports(autoFreezePatch(`expiry/${name}`, source));
    const target = new URL(`expiry/${name}.runtime.js`, root);
    if (!fs.existsSync(target) || fs.readFileSync(target, 'utf8') !== out) fs.writeFileSync(target, out);
  }
}
// CANCEL_CLOSE_BROADCAST_V1 (owner 2026-12-03): when an ordinary (non smart-dispatch) pending order is cancelled,
// frozen or deleted before anyone took it, send the silent ORDER_UNAVAILABLE to every driver who received the
// order alert, so their outside-app popup closes at once instead of waiting for the 30 s re-check.
function adaptCancelCloseBroadcast(src){
  const anchor='      } else if (status === "transferred" && Number(document.dispatchRevision || 0) === 1) {';
  if(src.split(anchor).length!==2)throw Error('Cancel-close broadcast adapter anchor no longer matches captured source');
  const add=`        if (delivery && !delivery.availability && Number(document.dispatchRevision || 0) !== 1 &&
            !text(document.acceptedBy).trim() && !text(document.acceptedById).trim()) {
          const notifiedIds=new Set((delivery.targets||[]).map(u=>text(u.userId)));
          const excluded=new Set((Array.isArray(document.excludedDriverIds)?document.excludedDriverIds:[]).map(v=>text(v).trim()).filter(Boolean));
          const bystanders=(await loadOrderReceivers(databases)).filter(u=>
            !notifiedIds.has(text(u.userId)) && !excluded.has(text(u.userId)) && !excluded.has(text(u.phone)));
          if (bystanders.length>0) {
            delivery.availability={targets:bystanders,alert:{action:"ORDER_UNAVAILABLE",eventType:"AVAILABILITY",
              orderId:text(document.$id),channelId:"new_order_alerts_v2",title:"",body:"",ttlMs:300000}};
          }
        }
`;
  return src.replace(anchor, add+anchor);
}
export function buildLegacyExports() {
  buildExpirySupport();
  for (const [id, [dir, name]] of Object.entries(DEFINITIONS)) {
    const source = fs.readFileSync(new URL(`${dir}/${name}`, root), 'utf8');
    const want = META.find(f => f.$id === id)?.sourceFiles.find(f => f.file === `src/${name}`)?.sha256;
    if (crypto.createHash('sha256').update(source).digest('hex') !== want) throw new Error(`Captured source integrity failure: ${id}`);
    let out = source.replaceAll('from "node-appwrite"', 'from "../../src/compat/sdk.js"')
      .replaceAll('from "firebase-admin/app"', 'from "../../src/notifications.js"')
      .replaceAll('from "firebase-admin/messaging"', 'from "../../src/notifications.js"')
      .replaceAll('from "firebase-admin"', 'from "../../src/notifications.js"');
    if (dir === 'business-ops') out = autoFreezePatch('business-ops/main.js', out);
    if (dir === 'expiry') out = expiryImports(autoFreezePatch(`expiry/${name}`, out));
    if (dir === 'business-ops') {
      // Captured Mingalarpar source refers to this collection without declaring its name.
      // Supply the transport binding without altering the hash-verified capture.
      if (/const\s+ACTIVE_LOCATIONS\s*=/.test(out)) throw Error('Review active-location adapter: captured source now defines its own binding');
      out='const ACTIVE_LOCATIONS = "ActiveDriverLocation";\n'+out;
      const routingImport='from "./customer-fare-quote-v1.js"';
      if(out.split(routingImport).length!==2)throw Error('Customer routing adapter import no longer matches captured source');
      out=out.replace(routingImport,'from "../../src/geo/quote.js"');
      if(out.split(MAX_REVEAL_PAGED).length!==2)throw Error('Accept reveal adapter no longer matches captured source');
      out=out.replace(MAX_REVEAL_PAGED,MAX_REVEAL_QUERY);
      // SOS must work from the moment a driver has accepted (the app shows it once the trip has departed); the
      // captured rule also demanded 100 m of movement, which refused a real SOS at the start of a trip.
      const sosState='if (customerRideClosed(order) || order.distanceOver100m !== true)';
      if(out.split(sosState).length!==2)throw Error('SOS state adapter no longer matches captured source');
      out=out.replace(sosState,'if (customerRideClosed(order) || !text(order.acceptedById).trim())');
      // Owner rule: the newest manual login always wins for Driver/Staff too (Customers and Call Me already do);
      // the old device is signed out by the session device fence. Session restore never takes over.
      const operatorDeviceLock='    if (currentDeviceStillActive) {';
      if(out.split(operatorDeviceLock).length!==2)throw Error('Operator device takeover adapter no longer matches captured source');
      out=out.replace(operatorDeviceLock,'    if (currentDeviceStillActive && body.allowDeviceTakeover !== true) {');
      // Deleted accounts' User IDs are never reused (src/native/retired-ids.js).
      if(out.split('async function strictUsedIdentifierNumbers(api, kind) {').length!==2||out.split('  const used = new Set();').length!==2)throw Error('Retired user ID adapter no longer matches captured source');
      out='import {retiredIdentifierNumbers as __retiredIdentifierNumbers} from "../../src/native/retired-ids.js";\n'+out.replace('async function strictUsedIdentifierNumbers(api, kind) {','async function strictUsedIdentifierNumbers(api, kind) {\n  const __retired = await __retiredIdentifierNumbers(kind);').replace('  const used = new Set();','  const used = new Set(__retired);');
      out='import {verifyProof} from "../../src/credentials.js";\nimport {isVerifiedSettledTrip} from "../../src/settlement-policy.js";\nimport {als as __compatAls} from "../../src/compat/emulator.js";\nimport {findDriverActiveBlockingOrder as __findDriverActiveBlockingOrder, formatActiveOrderBlockMessage as __formatActiveOrderBlockMessage} from "../../src/native/active-order-guard.js";\nconst MINGALAR_PUBLIC_MEDIA_BASE=(process.env.PUBLIC_API_URL||"https://api.kaitykoko.net").replace(/\\/$/,"")+"/v1";\n'+out;
      const acceptOrderAnchor='  const { account: acceptAccount } = await requireOrderActionWallet(api, actor, "ACCEPT_ORDER");\n\n  const orderId = required(body.orderId, "orderId", 128);';
      if(out.split(acceptOrderAnchor).length!==2)throw Error('Accept order single-active-trip adapter anchor no longer matches captured source');
      out=out.replace(
        acceptOrderAnchor,
        `${acceptOrderAnchor}\n  const __activeAlsStore = __compatAls.getStore();\n  const __activeBlockingOrder = await __findDriverActiveBlockingOrder({ client: __activeAlsStore?.client, api, actor, excludeOrderId: orderId, alsStore: __activeAlsStore });\n  if (__activeBlockingOrder) {\n    throw new ClientError(__formatActiveOrderBlockMessage(__activeBlockingOrder), 409, "DRIVER_HAS_ACTIVE_ORDER");\n  }`
      );
      const acceptIceAnchor='    if (order?.iceOrder === true) {\n      throw new ClientError("Order is frozen", 409, "ORDER_FROZEN");\n    }';
      if(out.split(acceptIceAnchor).length!==2)throw Error('Accept order lock adapter anchor no longer matches captured source');
      out=out.replace(
        acceptIceAnchor,
        `    if (order?.isLocked === true) {\n      throw new ClientError("Order is locked by its creator", 409, "ORDER_LOCKED");\n    }\n${acceptIceAnchor}`
      );
      out=out.replaceAll('text(account.passcode) !== passcodeProof','!(await verifyProof(account.passcode, passcodeProof))')
        .replaceAll('text(request.passcode) !== passcodeProof','!(await verifyProof(request.passcode, passcodeProof))')
        .replace('if (!text(trip.settlementVersion).trim()) return false;','if (!isVerifiedSettledTrip(trip, driverId)) return false;');
      // Change only returned view URLs; upload/delete requests must stay in-process.
      for(const [before,after] of [
        ['return `${this.endpoint}/storage/buckets/','return `${MINGALAR_PUBLIC_MEDIA_BASE}/storage/buckets/'],
        ['payoutUrl = `${api.endpoint}/storage/buckets/','payoutUrl = `${MINGALAR_PUBLIC_MEDIA_BASE}/storage/buckets/'],
        ['data.profileImageUrl=`${text(api.endpoint).replace(/\\/$/,"")}/storage/buckets/','data.profileImageUrl=`${MINGALAR_PUBLIC_MEDIA_BASE}/storage/buckets/'],
      ]) {
        if(out.split(before).length!==2)throw new Error('Media URL adaptation no longer matches captured source');
        out=out.replace(before,after);
      }
      // Reused visible manual numbers are not identity. Resolve verified exact
      // links BEFORE a large legacy display-number search can reject cleanup.
      const exactManual='for (const trip of exactPage.documents || []) add(trip);';
      if(out.split(exactManual).length!==2)throw new Error('Manual cleanup adaptation no longer matches captured source');
      out=out.replace(exactManual,exactManual+`
  const immutableTrips = [...candidates.values()].filter((trip) =>
    manualTripSettlementRecordValid(trip, order, driverId) && (
      text(trip.$id).trim() === boundTripId || text(trip.customId).trim() === orderId ||
      text(trip.orderId).trim() === orderId || text(trip.rideOrderId).trim() === orderId));
  if (immutableTrips.length > 1) return { state: "AMBIGUOUS_NO_ACTION", candidates: immutableTrips.map(t => text(t.$id)) };
  if (immutableTrips.length === 1) return { state: "PROVED", tripId: text(immutableTrips[0].$id), proof: "IMMUTABLE_ORDER_LINK" };
`);
      out+='\nexport { Api as __Api, actorFromSession as __actorFromSession, strictFirstAvailableIdentifier as __allocateIdentity, mpVehicleClassState as __profileVehicleState, mpVehicleClassSetOnce as __profileVehicleSetOnce, mpVehicleClassUpdate as __profileVehicleUpdate };\n';
    }
    if (dir === 'business-ops') out+='\nexport const __federationHelpers={prefixFor,yangonDayKey,orderCounterDocumentId,orderReservationDocumentId};\n';
    if (dir === 'business-ops') {
      const stage='if (order.customerPortalOrder === true && ["", "STAFF"].includes(text(order.dispatchWave).toUpperCase())) return "STAFF_REVIEW";';
      if(out.split(stage).length!==2)throw Error('Review Customer stage adapter');
      out=out.replace(stage,'if (order.customerPortalOrder === true && ["pending","available","new"].includes(text(order.status).toLowerCase())) return "FINDING_DRIVER";');
      // Allow Staff participating live in Private Chat to ring CHAT_BELL_V1 & fix brand fallback name.
      const bellGate='    const order = await api.get("RideOrder", channelId);\n    if (!callmePrivateParticipant(order, actor))\n      throw new ClientError("This Private conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");';
      if(out.split(bellGate).length!==2)throw Error('Mingalarpar chat bell Staff adapter');
      out=out.replace(bellGate,'    const order = await api.get("RideOrder", channelId);\n    if (!staff && !callmePrivateParticipant(order, actor))\n      throw new ClientError("This Private conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");');
      const bellBrand='    senderName: text(actor.name).trim() || "Call Me Taxi",';
      if(out.split(bellBrand).length!==2)throw Error('Mingalarpar chat bell brand adapter');
      out=out.replace(bellBrand,'    senderName: text(actor.name).trim() || "Mingalar Par Taxi",');
      // MINGALARPAR_REPEAT_RESTORE_DECLINED_DRIVERS_V1 (same rule as Call Me):
      // record driver declines separately; Creator Repeat (RE_ALERT_ORDER) restores declined drivers
      // (and DECLINED DispatchOffers) while creator-configured exclusions stay excluded.
      out='import {recordDriverDecline as __recordDriverDecline, restoreDeclinedDriversOnRepeat as __restoreDeclinedDriversOnRepeat} from "../../src/native/order-repeat-declines.js";\n'+out;
      const declineUpdateAnchor='      await api.update(\n        ORDERS,\n        orderId,\n        { excludedDriverIds: [...excluded] },\n        transactionId\n      );\n      return { orderId, excludedDriverIds: [...excluded], duplicate };';
      if(out.split(declineUpdateAnchor).length!==2)throw Error('Mingalarpar decline repeat-restore adapter anchor no longer matches captured source');
      out=out.replace(declineUpdateAnchor,'      await api.update(\n        ORDERS,\n        orderId,\n        { excludedDriverIds: [...excluded] },\n        transactionId\n      );\n      await __recordDriverDecline({ client: __compatAls.getStore()?.client, orderId, actor });\n      return { orderId, excludedDriverIds: [...excluded], duplicate };');
      const reAlertAnchor=`  const revision = Math.max(1, Number(order.alertRevision || 1)) + 1;
  await runTransaction(api, async () => [{
    action: "update",
    databaseId: DATABASE_ID,
    collectionId: "RideOrder",
    documentId: orderId,
    data: { alertRevision: revision, alertRequestedAt: now, alertExpiresAt: now + 120000 }
  }]);`;
      if(out.split(reAlertAnchor).length!==2)throw Error('Mingalarpar re-alert restore adapter anchor no longer matches captured source');
      out=out.replace(reAlertAnchor,`  const revision = Math.max(1, Number(order.alertRevision || 1)) + 1;
  const __repeatRestore = await __restoreDeclinedDriversOnRepeat({ client: __compatAls.getStore()?.client, order, now });
  await runTransaction(api, async () => [
    ...__repeatRestore.offerUpdates.map((u) => ({
      action: "update",
      databaseId: DATABASE_ID,
      collectionId: DISPATCH_OFFERS,
      documentId: u.documentId,
      data: u.data
    })),
    {
      action: "update",
      databaseId: DATABASE_ID,
      collectionId: "RideOrder",
      documentId: orderId,
      data: {
        alertRevision: revision,
        alertRequestedAt: now,
        alertExpiresAt: now + 120000,
        excludedDriverIds: __repeatRestore.excludedDriverIds,
        ...(__repeatRestore.dispatchWave ? { dispatchWave: __repeatRestore.dispatchWave } : {})
      }
    }
  ]);`);
    }
    if (dir === 'push-events') {
      out = adaptMingalarparPushReliability(out);
      out = adaptCancelCloseBroadcast(out);
      out+=`\nexport async function __customerOfferPush(db,order,user,offer,eventId,log){
      if(!user.token)return {success:0,failed:0};
      const alert={action:"SYNC_ORDER",eventType:"CREATE",orderId:String(order.$id),displayOrderId:canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId),orderSnapshot:"1",orderAlertExpiresAt:String(offer.expiresAt),orderAlertRevision:String(order.alertRevision||1),orderIsScheduled:"0",orderScheduledAt:"0",orderIsLocked:"0",orderCreatorId:String(order.creatorId),orderIsDong:order.isDongOrder?"1":"0",orderDongPrice:String(order.dongPrice||0),orderAudioUrl:String(order.audioBase64||""),orderStatus:String(order.status),orderFrozen:"0",dispatchRevision:"1",dispatchType:"DISTANCE",dispatchWave:"D1S",requestedVehicleClass:String(order.requestedVehicleClass),offerAcceptNotBefore:String(offer.acceptNotBefore),offerRevealNotBefore:String(offer.revealNotBefore),offerExpiresAt:String(offer.expiresAt),offerVip:"0",title:"Mingalarpar Customer Order",body:String(order.pickupAddress||""),channelId:"new_order_alerts_v2",sound:"noti_sound",tag:"order:"+order.$id,ttlMs:Math.max(1,Number(offer.expiresAt)-Date.now())};
      return sendPush(db,[user],alert,eventId,log);
    }\n`;
    }
    if (dir === 'settlement') {
      const total='const total = safeSum("fixed customer total", canonical.dongPrice, canonical.adminOrderCommission);';
      if(out.split(total).length!==2)throw Error('Review Customer Demand settlement adapter');
      out=out.replace(total,'const demand=integer(canonical.customerDemandFare||0,"authoritative Demand"); if(integer(request.demandFare||0,"demandFare")!==demand)throw new Error("Demand changed; refresh before completing"); const total = safeSum("fixed customer total", canonical.dongPrice, canonical.adminOrderCommission,demand);');
      out=out.replace('"totalExtraChargesFare","demandFare","minusDemandFare"','"totalExtraChargesFare","minusDemandFare"');
      const canonical='...rules, customerPortalOrder, isManualTrip, isAdminOrder,';
      if(out.split(canonical).length!==2)throw Error('Review Customer Demand canonical adapter');
      out=out.replace(canonical,'...rules, customerDemandFare:order?.customerPortalOrder===true&&order?.isDongOrder===true?integer(order.customerDemandFare||0,"order Demand"):0, customerPortalOrder, isManualTrip, isAdminOrder,');
    }
    if (dir === 'topup-guard') out = out.replace('const ENDPOINT = "https://sgp.cloud.appwrite.io/v1";', 'const ENDPOINT = process.env.APPWRITE_FUNCTION_API_ENDPOINT;')
      .replace('const PROJECT_ID = "6a7f28e60013d4b0e62d";', 'const PROJECT_ID = process.env.APPWRITE_FUNCTION_PROJECT_ID;');
    if (dir === 'settlement') {
      // The VPS requires a canonical order for manual rides too. Preserve the
      // captured source, but use its existing order validation/transaction path
      // so completion, prices, immutable receipts and cleanup share one identity.
      const before='isManualTrip\n      ? Promise.resolve(null)\n      : databases.getDocument({ databaseId: DATABASE_ID, collectionId: ORDERS, documentId: requestedOrderId })';
      if(out.split(before).length!==2)throw new Error('Manual settlement adaptation no longer matches captured source');
      out=out.replace(before,'databases.getDocument({ databaseId: DATABASE_ID, collectionId: ORDERS, documentId: requestedOrderId })');
      // Use the real post-deduction Postgres balance (stagedSnapshotBalance) so the receipt
      // wallet watermark and fareAudit include cross-company transfer commission deducted in the same TX.
      const snap='    const snapshotBalance = projectedSnapshotBalance;';
      if(out.split(snap).length!==2)throw new Error('Receipt wallet snapshot adapter no longer matches captured source');
      out=out.replace(snap,`    const transferDeduct = Math.max(0, projectedSnapshotBalance - stagedSnapshotBalance);
    if (transferDeduct > 0) {
      fareAudit.creatorWalletDeduction = safeSum("creatorWalletDeduction", fareAudit.creatorWalletDeduction, transferDeduct);
      fareAudit.totalDriverWalletDeduction = safeSum("totalDriverWalletDeduction", fareAudit.totalDriverWalletDeduction, transferDeduct);
    }
    if (order?.transferDirection === "in" && text(order.transferCommissionKind)) {
      fareAudit.transferCommissionKind = text(order.transferCommissionKind);
      fareAudit.transferCommissionKs = integer(order.transferCommissionKs || 0, "transferCommissionKs", 0);
    }
    const snapshotBalance = stagedSnapshotBalance;`);
    }
    const target = new URL(`${dir}/${name}.runtime.js`, root);
    if (!fs.existsSync(target) || fs.readFileSync(target, 'utf8') !== out) fs.writeFileSync(target, out);
  }
}

// MINGALARPAR_PUSH_DELIVERY_RELIABILITY_V1:
// 1) Invalidate 60s cachedUsers/cachedStaffUsers immediately on UserAccount fcmToken/role changes via __callmeUsersVersion.
// 2) Carry offerExpiresAt on SYNC_ORDER sequential offers and chatMessageType on non-tripLifecycle chat pushes.
// 3) Include Customer/Creator + Staff in ORDER_ACCEPTED audience on DISTANCE Customer orders.
// 4) Include creatorPhone/creatorId on ORDER_CANCELLED & ORDER_FROZEN so Customer FcmService ownOrder gate accepts them.
// 5) Dismiss background popups on bystander offered drivers via silent ORDER_UNAVAILABLE when a pending order is cancelled/frozen.
function adaptMingalarparPushReliability(src){
  const edits=[
    ['const orderParticipantCache = new Map();',
     `const orderParticipantCache = new Map();
let mpUsersVersion = "";
async function mpRefreshUserCaches() {
  const versionOf = globalThis.__callmeUsersVersion;
  if (typeof versionOf !== "function") return;
  let version = "";
  try { version = text(await versionOf()); } catch { return; }
  if (version === mpUsersVersion) return;
  mpUsersVersion = version;
  cachedUsersAt = 0; cachedOrderReceiversAt = 0; cachedStaffUsersAt = 0; cachedAdminUsersAt = 0;
}`],
    ['    const databases = appwrite(req);\n    let delivery = null;',
     '    const databases = appwrite(req);\n    await mpRefreshUserCaches();\n    let delivery = null;'],
    ['"offerAcceptNotBefore", "offerRevealNotBefore", "offerVip"',
     '"offerAcceptNotBefore", "offerRevealNotBefore", "offerExpiresAt", "offerVip"'],
    [`        ...(tripLifecycle ? {
          chatMessageType: mp140TripSoundType(alert, batch[0]),
          chatMessageId: text(alert.chatMessageId),
          chatRecipientPhone: text(batch[0].phone)
        } : {}),`,
     `        ...(tripLifecycle ? {
          chatMessageType: mp140TripSoundType(alert, batch[0]),
          chatMessageId: text(alert.chatMessageId),
          chatRecipientPhone: text(batch[0].phone)
        } : (alert.chatMessageType ? { chatMessageType: text(alert.chatMessageType) } : {})),`],
    [`        action: "ORDER_FROZEN",
        eventType: "FREEZE",
        orderId: resourceId,`,
     `        action: "ORDER_FROZEN",
        eventType: "FREEZE",
        orderId: resourceId,
        creatorPhone,
        creatorId,`],
    [`        action: "ORDER_CANCELLED",
        eventType: "CANCEL",
        orderId: resourceId,`,
     `        action: "ORDER_CANCELLED",
        eventType: "CANCEL",
        orderId: resourceId,
        creatorPhone,
        creatorId,`],
    [`        if(Number(document.dispatchRevision||0)===1 &&
           text(document.dispatchType).toUpperCase()==="DISTANCE"){
          const p=await databases.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
            queries:[Query.equal("orderId",text(document.$id)),Query.limit(500)]});
          const ids=new Set((p.documents||[]).map(x=>text(x.userId)));
          users=(await loadUsers(databases)).filter(u=>ids.has(u.userId));
        } else {
          users = await loadUsers(databases);
        }`,
     `        if(Number(document.dispatchRevision||0)===1 &&
           text(document.dispatchType).toUpperCase()==="DISTANCE"){
          const p=await databases.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
            queries:[Query.equal("orderId",text(document.$id)),Query.limit(500)]});
          const ids=new Set((p.documents||[]).map(x=>text(x.userId)));
          const offeredUsers=(await loadUsers(databases)).filter(u=>ids.has(u.userId));
          users=await mergeUsers(
            Promise.resolve(offeredUsers),
            loadStaffUsers(databases),
            loadDirectUsers(databases,{phones:[text(document.createdBy)],userIds:[text(document.creatorId)]})
          );
        } else {
          users=await mergeUsers(
            loadUsers(databases),
            loadDirectUsers(databases,{phones:[text(document.createdBy)],userIds:[text(document.creatorId)]})
          );
        }`],
    [`      } else if (frozen || ["cancelled", "canceled", "deleted"].includes(status)) {
        users = await mergeUsers(
          loadStaffUsers(databases),
          loadDirectUsers(databases, {
            phones: [text(document.createdBy), text(document.acceptedBy)],
            userIds: [text(document.creatorId), text(document.acceptedById)]
          })
        );
      } else {
        users = [];
      }
      delivery = orderAlert(document, eventName, users);`,
     `      } else if (frozen || ["cancelled", "canceled", "deleted"].includes(status)) {
        users = await mergeUsers(
          loadStaffUsers(databases),
          loadDirectUsers(databases, {
            phones: [text(document.createdBy), text(document.acceptedBy)],
            userIds: [text(document.creatorId), text(document.acceptedById)]
          })
        );
        delivery = orderAlert(document, eventName, users);
        if (delivery && Number(document.dispatchRevision || 0) === 1) {
          const p=await databases.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
            queries:[Query.equal("orderId",text(document.$id)),Query.limit(500)]});
          const offeredIds=new Set((p.documents||[]).map(x=>text(x.userId)).filter(Boolean));
          if (offeredIds.size>0) {
            const notifiedIds=new Set((delivery.targets||[]).map(u=>text(u.userId)));
            const bystanders=(await loadUsers(databases)).filter(u=>offeredIds.has(text(u.userId))&&!notifiedIds.has(text(u.userId)));
            if (bystanders.length>0) {
              delivery.availability={targets:bystanders,alert:{action:"ORDER_UNAVAILABLE",eventType:"AVAILABILITY",
                orderId:text(document.$id),channelId:"new_order_alerts_v2",title:"",body:"",ttlMs:300000}};
            }
          }
        }
      } else if (status === "transferred" && Number(document.dispatchRevision || 0) === 1) {
        const p=await databases.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
          queries:[Query.equal("orderId",text(document.$id)),Query.limit(500)]});
        const offeredIds=new Set((p.documents||[]).map(x=>text(x.userId)).filter(Boolean));
        if (offeredIds.size>0) {
          const bystanders=(await loadUsers(databases)).filter(u=>offeredIds.has(text(u.userId)));
          if (bystanders.length>0) {
            delivery={resourceId:text(document.$id),fingerprint:\`transferred|\${text(document.transferId||document.$updatedAt)}\`,targets:[],
              alert:{action:"ORDER_UNAVAILABLE",eventType:"AVAILABILITY",orderId:text(document.$id),channelId:"new_order_alerts_v2",title:"",body:"",ttlMs:300000},
              availability:{targets:bystanders,alert:{action:"ORDER_UNAVAILABLE",eventType:"AVAILABILITY",
                orderId:text(document.$id),channelId:"new_order_alerts_v2",title:"",body:"",ttlMs:300000}}};
          }
        }
        users = [];
      } else {
        users = [];
      }
      if (!delivery) delivery = orderAlert(document, eventName, users);`],
    [`    if(order.customerPortalOrder===true && !(await sd1CustomerContinuationOpen(db,order)))return {...total,dispatchClosed:true};`,
     `    if(!(await sd1CustomerContinuationOpen(db,order)))return {...total,dispatchClosed:true};`],
    [`  if (category === "support_chats") {
    // MINGALARPAR_SOS_PUSH_ALL_STAFF_V1_4
    if (messageType === "sos") return loadStaffUsers(databases);
    // MINGALARPAR_SUPPORT_SYSTEM_TARGET_ONLY_CUSTOM_AUDIO_V1
    if (senderId === "system") {
      return loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
    }
    return isStaff(senderRole)
      ? loadDirectUsers(databases, { phones: [channelId] })
      : loadStaffUsers(databases);
  }`,
     `  if (category === "support_chats") {
    // MINGALARPAR_SOS_PUSH_ALL_STAFF_V1_4
    if (messageType === "sos") return loadStaffUsers(databases);
    if (messageType === "chat_bell") {
      return isStaff(senderRole)
        ? loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] })
        : loadStaffUsers(databases);
    }
    // MINGALARPAR_SUPPORT_SYSTEM_TARGET_ONLY_CUSTOM_AUDIO_V1
    if (senderId === "system") {
      return loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
    }
    return isStaff(senderRole)
      ? loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] })
      : loadStaffUsers(databases);
  }`],
    [`      if (messageType === "customer_contacting") {
        // MINGALARPAR_CUSTOMER_CONTACTING_CREATOR_ONLY_V1
        return loadDirectUsers(databases, {
          phones: [participants.creatorPhone],
          userIds: [participants.creatorId]
        });
      }
      return loadDirectUsers(databases, {
        phones: [participants.creatorPhone, participants.driverPhone],
        userIds: [participants.creatorId, participants.driverId]
      });`,
     `      if (messageType === "admin_connect_request") {
        return loadStaffUsers(databases);
      }
      if (messageType === "customer_contacting") {
        // MINGALARPAR_CUSTOMER_CONTACTING_CREATOR_ONLY_V1
        return loadDirectUsers(databases, {
          phones: [participants.creatorPhone],
          userIds: [participants.creatorId]
        });
      }
      const direct = loadDirectUsers(databases, {
        phones: [participants.creatorPhone, participants.driverPhone],
        userIds: [participants.creatorId, participants.driverId]
      });
      const escalated = senderId !== "system" && typeof globalThis.__taxiPrivateEscalated === "function" && await globalThis.__taxiPrivateEscalated(channelId);
      return escalated ? mergeUsers(direct, loadStaffUsers(databases)) : direct;`],
    [`  // The Order update already sends ORDER_ACCEPTED. Keep the system ChatMessage for history only.
  if (category === "system_notifications" &&
      (rawBody.startsWith("ACCEPT_NOTI_V4|") || rawBody.startsWith("ACCEPT_NOTI_V3|"))) {
    return null;
  }`,
     `  // The Order update already sends ORDER_ACCEPTED. Keep the system ChatMessage for history only.
  if (category === "system_notifications" &&
      (rawBody.startsWith("ACCEPT_NOTI_V4|") || rawBody.startsWith("ACCEPT_NOTI_V3|") || normalizedType === "admin_connect_request")) {
    return null;
  }`],
    [`  const body = rawBody ||
    (text(document.audioBase64) ? "အသံ Message အသစ်ရောက်ပါသည်။" :
      text(document.imageBase64) ? "ဓာတ်ပုံ Message အသစ်ရောက်ပါသည်။" : "Message အသစ်ရောက်ပါသည်။");`,
     `  const isChatBell = normalizedType === "chat_bell";
  const body = isChatBell ? "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ" : (rawBody ||
    (text(document.audioBase64) ? "အသံ Message အသစ်ရောက်ပါသည်။" :
      text(document.imageBase64) ? "ဓာတ်ပုံ Message အသစ်ရောက်ပါသည်။" : "Message အသစ်ရောက်ပါသည်။"));`],
    [`      title: mpSosAlertV13 ? "🆘 Mingalar Par SOS" : (isWallet ? "Mingalar Par Taxi Wallet" : text(document.senderName || "Mingalar Par Taxi Message")),`,
     `      title: mpSosAlertV13 ? "🆘 Mingalar Par SOS" : (isWallet ? "Mingalar Par Taxi Wallet" : (isChatBell ? "Mingalar Par Taxi" : (normalizedType === "admin_connect_request" ? text(document.senderName || "🔔 Admin ချိတ်ဆက်မှု") : text(document.senderName || "Mingalar Par Taxi Message")))),`],
    [`      chatMessageType,`,
     `      chatMessageType: text(chatMessageType).trim().toLowerCase(),`],
    [`      tag: \`chat:\${resourceId}\`,
      ttlMs: 86400000`,
     `      tag: \`chat:\${resourceId}\`,
      ttlMs: isChatBell ? 120000 : (normalizedType === "admin_connect_request" ? 300000 : 86400000)`],
    // MINGALARPAR_GLOBAL_INSTANT_NO_VIP_NO_STAFF_DELAY_V1:
    // Global orders have no VIP and no 30s Staff-first exclusive gate — every idle online driver (5m presence)
    // and Staff member receives GLOBAL offers immediately. Busy drivers on active orders (<12h, excluding unstarted
    // scheduled bookings) are excluded from GLOBAL offers, and ACCEPT_ORDER also enforces single-active-trip.
    [`async function sd1AcceptedAppIds(db){
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ORDERS,
    queries:[Query.equal("status",["accepted","in_progress"]),Query.equal("isManualTrip",false),
      Query.select(["acceptedById"]),Query.limit(5000)]});
  return new Set((p.documents||[]).map(x=>sd1Norm(x.acceptedById)).filter(Boolean));
}`,
     `async function sd1AcceptedAppIds(db){
  const cutoff=new Date(Date.now()-12*3600*1000).toISOString();
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ORDERS,
    queries:[Query.equal("status",["accepted","in_progress"]),Query.equal("isManualTrip",false),
      Query.greaterThan("$updatedAt",cutoff),
      Query.select(["acceptedById","status","isScheduled"]),Query.limit(5000)]});
  return new Set((p.documents||[])
    .filter(x=>!(x.isScheduled===true&&text(x.status).trim().toLowerCase()==="accepted"))
    .map(x=>sd1Norm(x.acceptedById)).filter(Boolean));
}`],
    [`const SD1_PRESENCE_FRESH_MS=150000;`,
     `const SD1_PRESENCE_FRESH_MS=300000;
async function sd1OnlineGlobalPhones(db){
  const now=Date.now(),cutoff=now-SD1_PRESENCE_FRESH_MS;
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ACTIVE_LOCATIONS,
    queries:[Query.greaterThan("$updatedAt",new Date(cutoff).toISOString()),Query.limit(5000)]});
  const online=new Set();
  for(const r of p.documents||[]){
    const ph=sd1Norm(r.phone),seen=Date.parse(text(r.$updatedAt));
    const role=text(r.role).trim().toLowerCase();
    if(ph&&role!=="offline"&&Number.isFinite(seen)&&seen>=cutoff) online.add(ph);
  }
  return online;
}`],
    [`function sd1GlobalActiveCandidates(users, freshLocations, acceptedAppIds=new Set()){
  return users.filter(user=>canReceiveOrder(user.role)&&
    freshLocations.has(sd1Norm(user.phone))&&!acceptedAppIds.has(sd1Norm(user.userId)));
}`,
     `function sd1GlobalStaffRole(role){
  return ["superadmin","admin","monitor"].includes(text(role).trim().toLowerCase().replace(/[\\s_-]/g,"").replace(/role$/,""));
}
function sd1GlobalActiveCandidates(users, onlinePhones, acceptedAppIds=new Set()){
  return users.filter(user=>canReceiveOrder(user.role)&&
    !acceptedAppIds.has(sd1Norm(user.userId))&&
    (sd1GlobalStaffRole(user.role)||onlinePhones.has(sd1Norm(user.phone))));
}`],
    [`  const acceptedAppIds=await sd1AcceptedAppIds(db);
  const all=users.filter(u=>canReceiveOrder(u.role)&&!preExcludedUserIds.has(sd1Norm(u.userId))&&!acceptedAppIds.has(sd1Norm(u.userId)));
  // GLOBAL driver delivery is restricted to fresh active presence. STAFF review
  // keeps its separate role-priority audience and is intentionally unchanged.
  const freshGlobalLocations=type==="GLOBAL"?await sd1FreshLocations(db):new Map();
  const globalActive=type==="GLOBAL"?sd1GlobalActiveCandidates(all,freshGlobalLocations,acceptedAppIds):all;`,
     `  const acceptedAppIds=await sd1AcceptedAppIds(db);
  const all=users.filter(u=>canReceiveOrder(u.role)&&!preExcludedUserIds.has(sd1Norm(u.userId))&&!acceptedAppIds.has(sd1Norm(u.userId)));
  const onlineGlobalPhones=type==="GLOBAL"?await sd1OnlineGlobalPhones(db):new Set();
  const globalActive=type==="GLOBAL"?sd1GlobalActiveCandidates(all,onlineGlobalPhones,acceptedAppIds):all;`],
    [`  if(type==="GLOBAL"){
    // ONLY staff-created orders (immutable isAdminOrder) receive role priority.
    if(order.isAdminOrder===true && !skipRoleStaffGate){`,
     `  if(type==="GLOBAL"){
    // Instant GLOBAL fanout for BOTH Staff-created and Driver-created orders (no VIP, no 30s Staff-first delay).
    if(false && order.isAdminOrder===true && !skipRoleStaffGate){`]
  ];
  for(const [from,to] of edits){
    if(src.split(from).length!==2)throw Error('Mingalarpar push reliability adapter no longer matches captured source: '+from.slice(0,60));
    src=src.replace(from,to);
  }
  return src;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) buildLegacyExports();
