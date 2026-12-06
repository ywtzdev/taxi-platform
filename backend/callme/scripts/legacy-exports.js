// Build step: legacy/business-ops/main.exports.js = the ORIGINAL main.js, byte for byte, plus one
// export line, so new code (live tracking) can reuse the original session/actor logic instead of
// re-implementing it. The original file is verified against legacy/DEPLOYED.SHA256 first.
import fs from 'node:fs';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const dir = new URL('../legacy/', import.meta.url);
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
export function buildLegacyExports() {
  // Quote issuance AND booking verification must use one actual-distance price contract.
  const quoteSource = fs.readFileSync(new URL('business-ops/customer-fare-quote-v1.js', dir), 'utf8');
  const quoteImport = "from './customer-fixed-fare-v1.js'";
  if (quoteSource.split(quoteImport).length !== 2) throw Error('Quote verifier adaptation no longer matches');
  const quoteRuntime = quoteSource.replace(quoteImport, "from '../../src/geo/fixed-fare.js'");
  const quoteTarget = new URL('business-ops/customer-fare-quote.runtime.js', dir);
  if (!fs.existsSync(quoteTarget) || fs.readFileSync(quoteTarget, 'utf8') !== quoteRuntime) fs.writeFileSync(quoteTarget, quoteRuntime);

  const src = fs.readFileSync(new URL('business-ops/main.js', dir));
  const want = fs.readFileSync(new URL('DEPLOYED.SHA256', dir), 'utf8').split('\n').find((l) => l.endsWith(' business-ops/main.js'))?.split(/\s+/)[0];
  const got = crypto.createHash('sha256').update(src).digest('hex');
  if (want !== got) throw new Error(`legacy/business-ops/main.js was modified (sha256 ${got}, expected ${want})`);
  const originalImport='from "./customer-fare-quote-v1.js"';
  if(src.toString().split(originalImport).length!==2)throw Error('Customer routing adapter import no longer matches captured source');
  let adapted=src.toString().replace(
    originalImport,
    'from "../../src/geo/quote.js";\nimport { als as __compatAls } from "../../src/compat/emulator.js";\nimport { findDriverActiveBlockingOrder as __findDriverActiveBlockingOrder, formatActiveOrderBlockMessage as __formatActiveOrderBlockMessage } from "../../src/native/active-order-guard.js";\nimport { recordDriverDecline as __recordDriverDecline, restoreDeclinedDriversOnRepeat as __restoreDeclinedDriversOnRepeat } from "../../src/native/order-repeat-declines.js"'
  );
  const acceptOrderAnchor='  await requireOrderActionWallet(api, actor);\n\n  const orderId = required(body.orderId, "orderId", 128);';
  if(adapted.split(acceptOrderAnchor).length!==2)throw Error('Accept order single-active-trip adapter anchor no longer matches captured source');
  adapted=adapted.replace(
    acceptOrderAnchor,
    `${acceptOrderAnchor}\n  const __activeAlsStore = __compatAls.getStore();\n  const __activeBlockingOrder = await __findDriverActiveBlockingOrder({ client: __activeAlsStore?.client, api, actor, excludeOrderId: orderId, alsStore: __activeAlsStore });\n  if (__activeBlockingOrder) {\n    throw new ClientError(__formatActiveOrderBlockMessage(__activeBlockingOrder), 409, "DRIVER_HAS_ACTIVE_ORDER");\n  }`
  );
  if(adapted.split(MAX_REVEAL_PAGED).length!==2)throw Error('Accept reveal adapter no longer matches captured source');
  adapted=adapted.replace(MAX_REVEAL_PAGED,MAX_REVEAL_QUERY);
  // Deleted accounts' User IDs are never reused (src/native/retired-ids.js).
  if(adapted.split('async function strictUsedIdentifierNumbers(api, kind) {').length!==2||adapted.split('  const used = new Set();').length!==2)throw Error('Retired user ID adapter no longer matches captured source');
  adapted='import {retiredIdentifierNumbers as __retiredIdentifierNumbers} from "../../src/native/retired-ids.js";\n'+adapted.replace('async function strictUsedIdentifierNumbers(api, kind) {','async function strictUsedIdentifierNumbers(api, kind) {\n  const __retired = await __retiredIdentifierNumbers(kind);').replace('  const used = new Set();','  const used = new Set(__retired);');
  const loginCompare='if (text(account.passcode) !== passcodeProof) throw new ClientError("Login proof is invalid", 401, "AUTH_FAILED");';
  if(adapted.split(loginCompare).length!==2)throw Error('Passcode verification adapter no longer matches captured source');
  adapted='import {verifyProof as __verifyProof} from "../../src/credentials.js";\n'+adapted.replace(loginCompare,
    'if (!(await __verifyProof(text(account.passcode), passcodeProof))) throw new ClientError("Login proof is invalid", 401, "AUTH_FAILED");');
  // CALLME_LOGIN_UNKNOWN_PHONE_UNIFORM_V1: a phone with no account answers exactly like a wrong
  // passcode (401 AUTH_FAILED, same Argon2 cost), so login cannot be used to list registered phones.
  // A real duplicate (2+ accounts) still fails loudly as IDENTITY_AMBIGUOUS.
  const authLookup='async function canonicalAuthAccount(api, phone) {\n  const customer = await customerByPhoneMaybe(api, phone);\n  if (customer) return customer;\n  return exactlyOne(api, USERS, "phone", phone);\n}';
  if(adapted.split(authLookup).length!==2)throw Error('Login unknown-phone adapter no longer matches captured source');
  adapted='import {verifyAgainstDummy as __verifyAgainstDummy} from "../../src/credentials.js";\n'+adapted.replace(authLookup,
    'async function canonicalAuthAccount(api, phone, passcodeProof) {\n  const customer = await customerByPhoneMaybe(api, phone);\n  if (customer) return customer;\n  const __page = await api.list(USERS, [query("equal", "phone", [phone]), query("limit", undefined, [2])]);\n  const __docs = __page.documents || [];\n  if (__docs.length === 0) {\n    await __verifyAgainstDummy(passcodeProof);\n    throw new ClientError("Login proof is invalid", 401, "AUTH_FAILED");\n  }\n  if (__docs.length !== 1) throw new ClientError(`${USERS}.phone must identify one record`, 409, "IDENTITY_AMBIGUOUS");\n  return __docs[0];\n}');
  const authCall='  const account = await canonicalAuthAccount(api, phone);\n  if (!(await __verifyProof(';
  if(adapted.split(authCall).length!==2)throw Error('Login unknown-phone call adapter no longer matches captured source');
  adapted=adapted.replace(authCall,'  const account = await canonicalAuthAccount(api, phone, passcodeProof);\n  if (!(await __verifyProof(');
  // Allow Staff (Admin/SuperAdmin/Monitor) participating live in Private Chat to ring CHAT_BELL_V1.
  const bellGate='    const order = await api.get("RideOrder", channelId);\n    if (!callmePrivateParticipant(order, actor))\n      throw new ClientError("This Private conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");';
  if(adapted.split(bellGate).length!==2)throw Error('Chat bell Staff adapter no longer matches captured source');
  adapted=adapted.replace(bellGate,'    const order = await api.get("RideOrder", channelId);\n    if (!staff && !callmePrivateParticipant(order, actor))\n      throw new ClientError("This Private conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");');
  // CALLME_REPEAT_RESTORE_DECLINED_DRIVERS_V1:
  // Track driver declines and restore declined drivers (plus DECLINED DispatchOffers) when
  // Creator/Staff triggers RE_ALERT_ORDER (Repeat), while preserving creator-configured exclusions.
  const declineUpdateAnchor='      await api.update(ORDERS,orderId,{excludedDriverIds:[...excluded],...extra},transactionId);\n      return { orderId, excludedDriverIds: [...excluded], duplicate };';
  if(adapted.split(declineUpdateAnchor).length!==2)throw Error('Decline order repeat-restore adapter anchor no longer matches captured source');
  adapted=adapted.replace(
    declineUpdateAnchor,
    '      await api.update(ORDERS,orderId,{excludedDriverIds:[...excluded],...extra},transactionId);\n      await __recordDriverDecline({ client: __compatAls.getStore()?.client, orderId, actor });\n      return { orderId, excludedDriverIds: [...excluded], duplicate };'
  );
  const reAlertAnchor=`  const revision = Math.max(1, Number(order.alertRevision || 1)) + 1;
  await runTransaction(api, async () => [{
    action: "update",
    databaseId: DATABASE_ID,
    collectionId: "RideOrder",
    documentId: orderId,
    data: { alertRevision: revision, alertRequestedAt: now, alertExpiresAt: now + 120000 }
  }]);`;
  if(adapted.split(reAlertAnchor).length!==2)throw Error('Re-alert order restore adapter anchor no longer matches captured source');
  adapted=adapted.replace(
    reAlertAnchor,
    `  const revision = Math.max(1, Number(order.alertRevision || 1)) + 1;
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
  ]);`
  );
  const out = Buffer.concat([Buffer.from(adapted), Buffer.from('\n// callme-core build: expose original helpers; self-host route adapter defaults off.\nexport { Api as __Api, actorFromSession as __actorFromSession };\nexport const __federationHelpers={prefixFor,yangonDayKey,orderCounterDocumentId,orderReservationDocumentId};\n')]);
  const target = new URL('business-ops/main.exports.js', dir);
  if (!fs.existsSync(target) || !fs.readFileSync(target).equals(out)) fs.writeFileSync(target, out);
  const manifest=fs.readFileSync(new URL('DEPLOYED.SHA256',dir),'utf8');
  for(const name of ['push-events','order-alerts']){
    const relative=name+'/main.js',original=fs.readFileSync(new URL(relative,dir),'utf8');
    const expected=manifest.split('\n').find(line=>line.endsWith(' '+relative))?.split(/\s+/)[0];
    if(crypto.createHash('sha256').update(original).digest('hex')!==expected)
      throw new Error('Captured event source integrity failure: '+relative);
    let runtime=original.replaceAll('from "firebase-admin/app"','from "../../src/notifications.js"')
      .replaceAll('from "firebase-admin/messaging"','from "../../src/notifications.js"')
      .replaceAll('from "firebase-admin"','from "../../src/notifications.js"');
    if(name==='push-events')runtime=adaptCancelCloseBroadcast(adaptPushDeliveryReliability(adaptGlobalActiveDrivers(adaptFakeOrderRealism(adaptFakeOrderOpenWindow(runtime)))));
    if(name==='order-alerts')runtime=adaptOrderAlertsRepeatReliability(runtime);
    const file=new URL(name+'/main.runtime.js',dir);
    if(!fs.existsSync(file)||fs.readFileSync(file,'utf8')!==runtime)fs.writeFileSync(file,runtime);
  }
  return fileURLToPath(target);
}

// Fake (test) order accept window, as the latest app on the hosted backend (owner: that version is authoritative):
// accept opens after intro audio + recorded audio + a 3 s countdown + a random 1-3 s delay chosen by the server
// (was: 3.001 s after creation). The delay travels as postUnlockDelayMs and is recoverable from the stored
// timestamps, so retries keep the same deadline. createdAt is taken after the audio upload.
function adaptFakeOrderOpenWindow(src){
  const edits=[
    ['function callmeTestPushPayload(event, action) {',
     `// Store the random choice in existing event timestamps; no schema migration and
// idempotent CREATE retries keep the same deadline. Older events use a safe 2s UI gap.
function callmeTestPostUnlockDelay(event) {
  const delay = Number(event.acceptAt) - Number(event.createdAt) -
    Number(event.introAudioDurationMs || 0) - Number(event.recordedAudioDurationMs || 0) - 3_000;
  return [1_000, 2_000, 3_000].includes(delay) ? delay : 2_000;
}

function callmeTestPushPayload(event, action) {`],
    ['    acceptAt: String(event.acceptAt || 0),\n',
     '    acceptAt: String(event.acceptAt || 0),\n    postUnlockDelayMs: String(callmeTestPostUnlockDelay(event)),\n'],
    [`  const createdAt = callmeTestNow();
  // CALLMETAXI_FAKE_ACCEPT_AFTER_3S_PLUS_1MS_V1
  // Acceptance truth is independent from playback duration. Slower recipients keep
  // hearing their already-started local snapshot after this server truth update.
  const acceptAt = createdAt + 3_001;
  const expiresAt = createdAt + CALLME_TEST_EVENT_TTL_MS;
  let audioUrl = "";
  let eventCreated = false;

  try {
    audioUrl = await callmeTestUploadAudio(runtime, audioFileId, audio);
`,
     `  let audioUrl = "";
  let eventCreated = false;

  try {
    audioUrl = await callmeTestUploadAudio(runtime, audioFileId, audio);
    // Start after upload, so slow media storage cannot consume the presentation window.
    const createdAt = callmeTestNow();
    const postUnlockDelayMs = crypto.randomInt(1, 4) * 1_000;
    const acceptAt = createdAt + introAudioDurationMs + recordedAudioDurationMs + 3_000 + postUnlockDelayMs;
    const expiresAt = createdAt + CALLME_TEST_EVENT_TTL_MS;
`],
    [`        fakeAcceptAfterThreeSecondsV1: true,
        fakeRecordedAudioCompletionIndependentV1: true
      }, 200);`,
     `        fakeAcceptAfterThreeSecondsV1: false,
        fakeRecordedAudioCompletionIndependentV1: false,
        fakeAcceptOpenRandomDelayV2: true,
        fakeAcceptCountdownMs: 3_000,
        fakePostUnlockDelaySeconds: [1, 2, 3],
        fakeAcceptTapHasNoEffect: true
      }, 200);`],
  ];
  for(const [before,after] of edits){
    if(src.split(before).length!==2)throw Error('Fake order open-window adapter no longer matches captured source');
    src=src.replace(before,after);
  }
  return src;
}
// Fake order realism v2 (2026-11-19, same code as the Appwrite production repo): creator-chosen take time
// (FAST 1-3 s / MEDIUM 3-10 s / SLOW 10-30 s / NONE = alert runs out), typed pickup text in the NEW push,
// real GLOBAL-order body shape, and a worker that splits long waits. The whole test-order block is swapped
// only when the adapted captured block is exactly the reviewed one.
const FAKE_REALISM_BEFORE_SHA256='ec77fd6da554e48d4e1e3ab505f7bdc084ecec7278b27b3eac65a7c0390e9169';
function adaptFakeOrderRealism(src){
  const begin='// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_BEGIN',end='// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_END';
  const a=src.indexOf(begin),b=src.indexOf(end);
  if(a<0||b<a||src.indexOf(begin,a+1)>=0)throw Error('Fake order realism adapter: test-order block not found once');
  const current=src.slice(a,b);
  if(crypto.createHash('sha256').update(current).digest('hex')!==FAKE_REALISM_BEFORE_SHA256)
    throw Error('Fake order realism adapter no longer matches captured source');
  const next=fs.readFileSync(new URL('./fake-order-realism-v2.block.js',import.meta.url),'utf8');
  return src.slice(0,a)+next+src.slice(b);
}

// CALLME_GLOBAL_ACTIVE_DRIVERS_V1 (owner, 2026-11-20: "Active drivers only"): a GLOBAL order (driver/staff
// order, and a released Customer meter order) is offered only to drivers who are online now, like Mingalarpar:
// ActiveDriverLocation written within the last 5 min by the server clock ($updatedAt). The app's presence
// heartbeat is 120 s, so 5 min tolerates two missed heartbeats. Staff keep receiving every order. Distance
// orders already use fresh GPS and are unchanged. Before: every registered driver (~1,100) got an offer row,
// which saturated the server when many orders arrived together.
const GLOBAL_ACTIVE_MS=300000;
function adaptGlobalActiveDrivers(src){
  const edits=[
    ['  const all=users.filter(u=>canReceiveOrder(u.role)&&customerVehicleEligible(order,u)),sent=new Set(),total={success:0,failed:0,offers:0};',
     `  const activePhones=type==="GLOBAL"?await callmeActiveDriverPhones(db):null;
  const all=users.filter(u=>canReceiveOrder(u.role)&&customerVehicleEligible(order,u)&&
    (!activePhones||isStaff(u.role)||activePhones.has(sd1Norm(u.phone)))),sent=new Set(),total={success:0,failed:0,offers:0};`],
    ['async function sd1RunCreate(db,order,users,eventId,log,skipCustomerStaffGate=false){',
     `async function callmeActiveDriverPhones(db){
  const cutoff=new Date(Date.now()-${GLOBAL_ACTIVE_MS}).toISOString(),out=new Set();
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ACTIVE_LOCATIONS,
    queries:[Query.greaterThan("$updatedAt",cutoff),Query.select(["phone","role"]),Query.limit(5000)]});
  for(const r of p.documents||[])if(text(r.role).trim().toLowerCase()!=="offline"&&sd1Norm(r.phone))out.add(sd1Norm(r.phone));
  return out;
}
async function sd1RunCreate(db,order,users,eventId,log,skipCustomerStaffGate=false){`]];
  for(const [from,to] of edits){
    if(src.split(from).length!==2)throw Error('Global active drivers adapter no longer matches captured source');
    src=src.replace(from,to);
  }
  return src;
}

// CALLME_PUSH_DELIVERY_RELIABILITY_V1:
// 1) Carry Smart Dispatch offer/expiry fields on ALL SYNC_ORDER (GLOBAL + DISTANCE) pushes so
//    Android SmartDispatchOfferStore + IncomingOrderOverlayService always receive authoritative metadata.
// 2) Propagate chatMessageType & private lifecycle participant identities computed by chatAlert().
// 3) Include Customer/Creator + Staff in ORDER_ACCEPTED audience on DISTANCE & Customer orders.
// 4) Include creatorPhone/creatorId on ORDER_CANCELLED & ORDER_FROZEN so Customer FcmService ownOrder gate accepts them.
// 5) Dismiss background popups on bystander offered drivers via silent ORDER_UNAVAILABLE when a pending order is cancelled/frozen.
function adaptPushDeliveryReliability(src){
  const edits=[
    [`        ...(alert.distanceSequential?{dispatchRevision:alert.dispatchRevision,dispatchType:alert.dispatchType,dispatchWave:alert.dispatchWave,
          offerAcceptNotBefore:alert.offerAcceptNotBefore,offerRevealNotBefore:alert.offerRevealNotBefore,
          offerExpiresAt:alert.offerExpiresAt,offerVip:alert.offerVip,orderAlertExpiresAt:alert.orderAlertExpiresAt}:{}),`,
     `        ...(alert.action==="SYNC_ORDER"&&text(alert.dispatchRevision)==="1"?{dispatchRevision:text(alert.dispatchRevision),dispatchType:text(alert.dispatchType),dispatchWave:text(alert.dispatchWave),
          offerAcceptNotBefore:text(alert.offerAcceptNotBefore),offerRevealNotBefore:text(alert.offerRevealNotBefore),
          offerExpiresAt:text(alert.offerExpiresAt),offerVip:text(alert.offerVip),orderAlertExpiresAt:text(alert.orderAlertExpiresAt)}:{}),`],
    [`        chatTimestamp: alert.chatTimestamp || "",
        chatReadReceiptV1: alert.chatDocumentId ? "1" : "",`,
     `        chatTimestamp: alert.chatTimestamp || "",
        chatMessageType: text(alert.chatMessageType),
        privateCreatorPhone: text(alert.privateCreatorPhone),
        privateCreatorId: text(alert.privateCreatorId),
        privateDriverPhone: text(alert.privateDriverPhone),
        privateDriverId: text(alert.privateDriverId),
        chatReadReceiptV1: alert.chatDocumentId ? "1" : "",`],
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
        cleanupResolvedDispatch = Number(document.dispatchRevision || 0) === 1;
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
        cleanupResolvedDispatch = Number(document.dispatchRevision || 0) === 1;
        users = await mergeUsers(
          loadStaffUsers(databases),
          loadDirectUsers(databases, {
            phones: [text(document.createdBy), text(document.acceptedBy)],
            userIds: [text(document.creatorId), text(document.acceptedById)]
          })
        );
        delivery = orderAlert(document, eventName, users);
        if (delivery && cleanupResolvedDispatch) {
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
        cleanupResolvedDispatch = true;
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
    [`  if (cached && now - cached.loadedAt < ORDER_PARTICIPANT_CACHE_MS) return cached;`,
     `  if (cached && (cached.driverId || cached.driverPhone) && now - cached.loadedAt < ORDER_PARTICIPANT_CACHE_MS) return cached;`],
    [`  if (category === "private_messages" && channelId) {
    try {
      const participants = await loadOrderParticipants(databases, channelId);
      if (messageType === "customer_contacting") {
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
     `  if (category === "private_messages" && channelId) {
    try {
      if (messageType === "admin_connect_request") {
        return loadStaffUsers(databases);
      }
      const participants = await loadOrderParticipants(databases, channelId);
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
      (rawBody.startsWith("ACCEPT_NOTI_V4|") || rawBody.startsWith("ACCEPT_NOTI_V3|") || rawType.trim().toLowerCase() === "admin_connect_request")) {
    return null;
  }`],
    [`      title: isWallet ? "CallMeTaxi Wallet" : (isChatBell ? "Call Me Taxi" : text(document.senderName || "CallMeTaxi Message")),`,
     `      title: isWallet ? "CallMeTaxi Wallet" : (isChatBell ? "Call Me Taxi" : (rawType.trim().toLowerCase() === "admin_connect_request" ? text(document.senderName || "🔔 Admin ချိတ်ဆက်မှု") : text(document.senderName || "CallMeTaxi Message"))),`],
    [`      // CALLMETAXI_CHAT_MESSAGE_TYPE_PUSH_PROPAGATION_V1
      chatMessageType: text(document.type).trim().toLowerCase(),
      chatMessageType,`,
     `      // CALLMETAXI_CHAT_MESSAGE_TYPE_PUSH_PROPAGATION_V1
      chatMessageType: text(chatMessageType).trim().toLowerCase(),`],
    [`      ttlMs: isChatBell ? 120000 : 86400000`,
     `      ttlMs: isChatBell ? 120000 : (rawType.trim().toLowerCase() === "admin_connect_request" ? 300000 : 86400000)`],
    [`    const result = await sendPush(databases, delivery.targets, delivery.alert, eventId, log);`,
     `    const closed = delivery.availability
      ? await sendPush(databases, delivery.availability.targets, delivery.availability.alert, \`\${eventId}:close\`, log)
      : { success: 0, failed: 0 };
    const result = delivery.targets.length > 0
      ? await sendPush(databases, delivery.targets, delivery.alert, eventId, log)
      : { success: 0, failed: 0 };
    result.success += closed.success; result.failed += closed.failed;`]
  ];
  for(const [from,to] of edits){
    if(src.split(from).length!==2)throw Error('Push delivery reliability adapter no longer matches captured source: '+from.slice(0,60));
    src=src.replace(from,to);
  }
  return src;
}

// CALLME_ORDER_ALERTS_REPEAT_RELIABILITY_V1:
// 1) Paginate UserAccount & DispatchOffer in receivers(db, order) instead of stopping at 500 rows.
// 2) Include dispatchRevision/dispatchType/dispatchWave in Repeat snapshot so Android refreshes SmartDispatchOfferStore.
function adaptOrderAlertsRepeatReliability(src){
  const edits=[
    [`async function receivers(db, order) {
  const r = await db.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [Query.limit(500)]
  });`,
     `async function oaListAll(db, collectionId, extraQueries = []) {
  const docs = [];
  const pageSize = 500;
  for (let offset = 0; offset < 10000; offset += pageSize) {
    const page = await db.listDocuments({
      databaseId: DATABASE_ID,
      collectionId,
      queries: [...extraQueries, Query.limit(pageSize), Query.offset(offset)]
    });
    const batch = page.documents || [];
    docs.push(...batch);
    if (batch.length < pageSize) break;
  }
  return docs;
}
async function receivers(db, order) {
  const r = { documents: await oaListAll(db, USERS) };`],
    [`  const offerPage = await db.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: "DispatchOffer",
    queries: [
      Query.equal("orderId", [text(order.$id)]),
      Query.limit(500)
    ]
  });`,
     `  const offerPage = { documents: await oaListAll(db, "DispatchOffer", [Query.equal("orderId", [text(order.$id)])]) };`],
    [`function snapshot(o){return{orderSnapshot:"1",displayOrderId:text(o.orderDisplayIdV2||o.visibleOrderId||o.$id),orderCreatorId:text(o.creatorPublicUserId||o.creatorId),orderIsDong:o.isDongOrder===true?"1":"0",orderDongPrice:text(o.dongPrice||0),orderAudioUrl:text(o.audioBase64||o.audioFileId),orderStatus:text(o.status,"pending"),orderFrozen:o.iceOrder===true?"1":"0",orderAlertExpiresAt:text(o.alertExpiresAt),orderAlertRevision:text(o.alertRevision),orderIsScheduled:o.isScheduled===true?"1":"0",orderScheduledAt:text(o.scheduledAt),orderIsLocked:o.isLocked===true?"1":"0"};}`,
     `function snapshot(o){return{orderSnapshot:"1",displayOrderId:text(o.orderDisplayIdV2||o.visibleOrderId||o.$id),orderCreatorId:text(o.creatorPublicUserId||o.creatorId),orderIsDong:o.isDongOrder===true?"1":"0",orderDongPrice:text(o.dongPrice||0),orderAudioUrl:text(o.audioBase64||o.audioFileId),orderStatus:text(o.status,"pending"),orderFrozen:o.iceOrder===true?"1":"0",orderAlertExpiresAt:text(o.alertExpiresAt),orderAlertRevision:text(o.alertRevision),orderIsScheduled:o.isScheduled===true?"1":"0",orderScheduledAt:text(o.scheduledAt),orderIsLocked:o.isLocked===true?"1":"0",dispatchRevision:text(o.dispatchRevision||0),dispatchType:text(o.dispatchType||""),dispatchWave:text(o.dispatchWave||"")};}`]
  ];
  for(const [from,to] of edits){
    if(src.split(from).length!==2)throw Error('Order-alerts repeat reliability adapter no longer matches captured source: '+from.slice(0,60));
    src=src.replace(from,to);
  }
  return src;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) console.log('written', buildLegacyExports());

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
