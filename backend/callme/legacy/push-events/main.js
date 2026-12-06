import crypto from "node:crypto";
import { createHash, randomBytes } from "node:crypto";
// CALLMETAXI_PUSH_CALLME_BRAND_CANONICAL_V1
import { getApps, initializeApp, cert } from "firebase-admin/app";
import { getMessaging } from "firebase-admin/messaging";
import { Client, Databases, ID, Query } from "node-appwrite";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "callmetaxi";
const USERS = "UserAccount";
const CUSTOMERS = "Customer";
const PUSH_STATE = "PushDeliveryState";
const ORDERS = "RideOrder";
const ACTIVE_LOCATIONS = "ActiveDriverLocation";
const DISPATCH_VIPS = "DispatchVip";
const DISPATCH_OFFERS = "DispatchOffer";
const DISPATCH_CLAIMS = "DispatchClaim";
const USER_CACHE_MS = 60_000;
const ORDER_PARTICIPANT_CACHE_MS = 5 * 60_000;
let cachedUsers = [];
let cachedUsersAt = 0;
let cachedOrderReceivers = [];
let cachedOrderReceiversAt = 0;
let cachedStaffUsers = [];
let cachedStaffUsersAt = 0;
let cachedAdminUsers = [];
let cachedAdminUsersAt = 0;
// CALLMETAXI_FINAL_FREEZE_CONSUMPTION_V1
let cachedSmartDispatchCandidates = [];
let cachedSmartDispatchCandidatesAt = 0;
const orderParticipantCache = new Map();

function initializeFirebase() {
  if (getApps().length > 0) return;
  const encoded = process.env.FIREBASE_SERVICE_ACCOUNT_B64 || "";
  if (!encoded) throw new Error("FIREBASE_SERVICE_ACCOUNT_B64 is missing");
  const serviceAccount = JSON.parse(Buffer.from(encoded, "base64").toString("utf8"));
  const app = initializeApp({ credential: cert(serviceAccount) });
  // CALLME_PUSH_WARM_START_V1: fetch the Google sign-in for FCM now, not when the first order is sent
  // (on a just-started worker that first sign-in delayed the first order's notifications by seconds).
  try { app.options.credential?.getAccessToken?.().catch(() => {}); } catch {}
}

function appwrite(req) {
  const endpoint = process.env.APPWRITE_FUNCTION_API_ENDPOINT;
  const project = process.env.APPWRITE_FUNCTION_PROJECT_ID;
  const key = req.headers["x-appwrite-key"];
  if (!endpoint || !project || !key) {
    throw new Error("Appwrite function runtime credentials are missing");
  }
  const client = new Client().setEndpoint(endpoint).setProject(project).setKey(key);
  return new Databases(client);
}

const text = (value) => (value == null ? "" : String(value));

// CALLME_USER_CACHE_FRESHNESS_V1: the recipient lists are cached for a minute. A driver who signed in again
// (new push token), a new or re-enabled driver, or a changed role was missed for up to that minute: the order
// did not reach them or their phone did not ring. callme-core gives a cheap version of UserAccount (row count
// + last change); when it moves, every cached list is read again before this event is handled.
let callmeUsersVersion = "";
async function callmeRefreshUserCaches() {
  const versionOf = globalThis.__callmeUsersVersion;
  if (typeof versionOf !== "function") return;
  let version = "";
  try { version = text(await versionOf()); } catch { return; }
  if (version === callmeUsersVersion) return;
  callmeUsersVersion = version;
  cachedUsersAt = 0; cachedOrderReceiversAt = 0; cachedStaffUsersAt = 0; cachedAdminUsersAt = 0; cachedSmartDispatchCandidatesAt = 0;
}
const normalizedRole = (value) => text(value).replaceAll(" ", "").toLowerCase();
const isStaff = (role) => ["superadmin", "admin", "monitor"].includes(normalizedRole(role));
const isDriver = (role) => normalizedRole(role) === "driver";
const canReceiveOrder = (role) => ["driver", "admin", "monitor", "superadmin"].includes(normalizedRole(role));

function mappedUsers(documents) {
  return documents
    .map((document) => ({
      documentId: document.$id,
      userId: text(document.userId),
      phone: text(document.phone),
      role: text(document.role),
      token: text(document.fcmToken).trim()
    }))
    .filter((user) => user.token.length > 0);
}

function userFields() {
  return Query.select(["userId", "phone", "role", "fcmToken"]);
}

async function loadUsers(databases) {
  const now = Date.now();
  if (cachedUsers.length > 0 && now - cachedUsersAt < USER_CACHE_MS) return cachedUsers;
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [userFields(), Query.limit(5000)]
  });
  cachedUsers = mappedUsers(result.documents);
  cachedUsersAt = now;
  return cachedUsers;
}

async function loadOrderReceivers(databases) {
  const now = Date.now();
  if (cachedOrderReceivers.length > 0 && now - cachedOrderReceiversAt < USER_CACHE_MS) return cachedOrderReceivers;
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [
      Query.equal("role", ["Driver", "driver", "Admin", "admin", "Monitor", "monitor"]),
      userFields(),
      Query.limit(5000)
    ]
  });
  cachedOrderReceivers = mappedUsers(result.documents);
  cachedOrderReceiversAt = now;
  return cachedOrderReceivers;
}

async function loadSmartDispatchCandidates(databases) {
  const now = Date.now();
  if (
    cachedSmartDispatchCandidates.length > 0 &&
    now - cachedSmartDispatchCandidatesAt < USER_CACHE_MS
  ) return cachedSmartDispatchCandidates;

  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [
      Query.equal("role", [
        "Driver", "driver",
        "Admin", "admin",
        "Monitor", "monitor",
        "SuperAdmin", "Super Admin", "superadmin"
      ]),
      Query.select(["userId", "phone", "role", "fcmToken", "bannedUntil", "vehicleClass"]),
      Query.limit(5000)
    ]
  });
  cachedSmartDispatchCandidates = (result.documents || [])
    .map((document) => ({
      documentId: document.$id,
      userId: text(document.userId).trim(),
      phone: text(document.phone).trim(),
      role: text(document.role),
      token: text(document.fcmToken).trim(),
      bannedUntil: Number(document.bannedUntil || 0),
      vehicleClass: text(document.vehicleClass).trim().toUpperCase()
    }))
    .filter((user) =>
      user.userId.length > 0 &&
      canReceiveOrder(user.role) &&
      (!Number.isFinite(user.bannedUntil) || user.bannedUntil <= now)
    );
  cachedSmartDispatchCandidatesAt = now;
  return cachedSmartDispatchCandidates;
}

async function loadStaffUsers(databases) {
  const now = Date.now();
  if (cachedStaffUsers.length > 0 && now - cachedStaffUsersAt < USER_CACHE_MS) return cachedStaffUsers;
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [
      Query.equal("role", ["SuperAdmin", "Super Admin", "superadmin", "Admin", "admin", "Monitor", "monitor"]),
      userFields(),
      Query.limit(500)
    ]
  });
  cachedStaffUsers = mappedUsers(result.documents);
  cachedStaffUsersAt = now;
  return cachedStaffUsers;
}

async function loadAdminUsers(databases) {
  const now = Date.now();
  if (cachedAdminUsers.length > 0 && now - cachedAdminUsersAt < USER_CACHE_MS) return cachedAdminUsers;
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [Query.equal("role", ["Admin", "admin"]), userFields(), Query.limit(200)]
  });
  cachedAdminUsers = mappedUsers(result.documents);
  cachedAdminUsersAt = now;
  return cachedAdminUsers;
}

async function loadDirectUsers(databases, { phones = [], userIds = [] } = {}) {
  const normalizedPhones = [...new Set(phones.map(text).map(v=>v.trim()).filter(Boolean))];
  const normalizedIds = [...new Set(userIds.map(text).map(v=>v.trim()).filter(Boolean))];
  const result = [];
  const collect = async (collectionId) => {
    if (normalizedPhones.length > 0) {
      const response = await databases.listDocuments({
        databaseId: DATABASE_ID, collectionId,
        queries: [Query.equal("phone", normalizedPhones), userFields(), Query.limit(Math.max(1, normalizedPhones.length))]
      });
      result.push(...mappedUsers(response.documents));
    }
    if (normalizedIds.length > 0) {
      const response = await databases.listDocuments({
        databaseId: DATABASE_ID, collectionId,
        queries: [Query.equal("userId", normalizedIds), userFields(), Query.limit(Math.max(1, normalizedIds.length))]
      });
      result.push(...mappedUsers(response.documents));
    }
  };
  await collect(USERS);
  try { await collect(CUSTOMERS); } catch (e) {
    if (Number(e?.code || e?.response?.code || 0) !== 404) throw e;
  }
  return uniqueTargets(result);
}

async function mergeUsers(...sources) {
  const all = [];
  for (const source of sources) all.push(...await source);
  return uniqueTargets(all);
}


async function loadOrderParticipants(databases, orderId) {
  const now = Date.now();
  const cached = orderParticipantCache.get(orderId);
  if (cached && now - cached.loadedAt < ORDER_PARTICIPANT_CACHE_MS) return cached;
  const order = await databases.getDocument({
    databaseId: DATABASE_ID,
    collectionId: "RideOrder",
    documentId: orderId
  });
  const participants = {
    creatorId: text(order.creatorId),
    creatorPhone: text(order.createdBy),
    driverId: text(order.acceptedById),
    driverPhone: text(order.acceptedBy),
    loadedAt: now
  };
  if (orderParticipantCache.size >= 500) {
    const oldestKey = orderParticipantCache.keys().next().value;
    if (oldestKey) orderParticipantCache.delete(oldestKey);
  }
  orderParticipantCache.set(orderId, participants);
  return participants;
}

function stateDocumentId(resourceType, resourceId) {
  return crypto
    .createHash("sha256")
    .update(`${resourceType}:${resourceId}`)
    .digest("hex")
    .slice(0, 36);
}

async function claimState(databases, resourceType, resourceId, fingerprint) {
  const documentId = stateDocumentId(resourceType, resourceId);
  try {
    const current = await databases.getDocument({
      databaseId: DATABASE_ID,
      collectionId: PUSH_STATE,
      documentId
    });
    if (text(current.fingerprint) === fingerprint) return false;
    await databases.updateDocument({
      databaseId: DATABASE_ID,
      collectionId: PUSH_STATE,
      documentId,
      data: { fingerprint, resourceType, resourceId, updatedAt: Date.now() }
    });
    return true;
  } catch (exception) {
    if (exception?.code !== 404) throw exception;
    try {
      await databases.createDocument({
        databaseId: DATABASE_ID,
        collectionId: PUSH_STATE,
        documentId,
        data: { fingerprint, resourceType, resourceId, updatedAt: Date.now() }
      });
      return true;
    } catch (createException) {
      if (createException?.code !== 409) throw createException;
      return false;
    }
  }
}

// CALLMETAXI_FINAL_FREEZE_RESOLVED_DISPATCH_V1
async function finalFreezeCleanupResolvedDispatch(databases, orderId, log) {
  const normalizedOrderId = text(orderId).trim();
  if (!normalizedOrderId) return;
  try {
    const offers = await databases.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: DISPATCH_OFFERS,
      queries: [Query.equal("orderId", normalizedOrderId), Query.limit(100)]
    });
    for (const offer of offers.documents || []) {
      try {
        await databases.deleteDocument({
          databaseId: DATABASE_ID,
          collectionId: DISPATCH_OFFERS,
          documentId: offer.$id
        });
      } catch (exception) {
        log(`DispatchOffer cleanup failed ${offer.$id}: ${text(exception?.message || exception)}`);
      }
    }
    const claim = await sd1MaybeGet(databases, DISPATCH_CLAIMS, sd1ClaimId(normalizedOrderId));
    // Keep the published claim if a full bounded offer page was returned because
    // more offers may remain. V39 hourly maintenance continues the cleanup later.
    if (claim?.published === true && (offers.documents || []).length < 100) {
      try {
        await databases.deleteDocument({
          databaseId: DATABASE_ID,
          collectionId: DISPATCH_CLAIMS,
          documentId: claim.$id
        });
      } catch (exception) {
        log(`DispatchClaim cleanup failed ${claim.$id}: ${text(exception?.message || exception)}`);
      }
    }
  } catch (exception) {
    log(`Resolved dispatch cleanup skipped ${normalizedOrderId}: ${text(exception?.message || exception)}`);
  }
}

function uniqueTargets(users) {
  // An offline logout can leave an old account mapped to the same device token.
  // Keep distinct recipient identities: the client rejects the stale identity,
  // while the currently logged-in account must still receive its own envelope.
  const byRecipient = new Map();
  for (const user of users) {
    byRecipient.set(JSON.stringify([user.token, user.phone || "", user.userId || ""]), user);
  }
  return [...byRecipient.values()];
}

async function clearInvalidTokens(databases, users, responses, log) {
  const invalidCodes = new Set([
    "messaging/registration-token-not-registered",
    "messaging/invalid-registration-token"
  ]);
  const invalidUsers = users.filter((_, index) => {
    const response = responses[index];
    return !response?.success && invalidCodes.has(response?.error?.code);
  });
  if (invalidUsers.length > 0) {
    const invalidTokens = new Set(invalidUsers.map((user) => user.token));
    cachedUsers = cachedUsers.filter((user) => !invalidTokens.has(user.token));
    cachedOrderReceivers = cachedOrderReceivers.filter((user) => !invalidTokens.has(user.token));
    cachedStaffUsers = cachedStaffUsers.filter((user) => !invalidTokens.has(user.token));
    cachedAdminUsers = cachedAdminUsers.filter((user) => !invalidTokens.has(user.token));
    // CALLME_PUSH_TOKEN_SAFETY_V1: a dead push token must not take the driver out of dispatch. The DispatchOffer
    // (what the app shows) is still created; only the push to that dead token is skipped until a new token arrives.
    cachedSmartDispatchCandidates = cachedSmartDispatchCandidates
      .map((user) => invalidTokens.has(user.token) ? { ...user, token: "" } : user);
  }
  for (const user of invalidUsers) {
    if (!user.documentId) continue;
    try {
      // CALLME_PUSH_TOKEN_SAFETY_V1: clear the token only if it is still the dead one. The cached copy can be
      // older than the database: a phone that just signed in again already stored its NEW token, and wiping
      // that left the phone without any order notification until the app registered it again.
      const current = await databases.getDocument({ databaseId: DATABASE_ID, collectionId: USERS, documentId: user.documentId });
      if (text(current.fcmToken).trim() !== user.token) continue;
      await databases.updateDocument({
        databaseId: DATABASE_ID,
        collectionId: USERS,
        documentId: user.documentId,
        data: { fcmToken: "" }
      });
    } catch (exception) {
      log(`Could not clear invalid FCM token for ${user.documentId}: ${exception.message}`);
    }
  }
}

// CALLME_PUSH_RECIPIENT_SESSION_FENCE_V1
function sessionPushMessages(targets, base) {
  return targets.map((target) => ({
    ...base,
    token: String(target.token || ""),
    data: {
      ...base.data,
      recipientPhone: String(target.phone || ""),
      recipientUserId: String(target.userId || "")
    }
  }));
}

async function sendPush(databases, users, alert, eventId, log) {
  const targets = uniqueTargets(users);
  if (targets.length === 0) {
    log(`No FCM target for ${alert.action}`);
    return { success: 0, failed: 0 };
  }

  let success = 0;
  let failed = 0;
  for (let offset = 0; offset < targets.length; offset += 500) {
    const batch = targets.slice(offset, offset + 500);
    const result = await getMessaging().sendEach(sessionPushMessages(batch, {
      // CALLMETAXI_DATA_ONLY_PUSH_V9 — Android service owns sound/banner/overlay.
      data: {
        action: alert.action,
        eventId,
        eventType: alert.eventType || "EVENT",
        ...(alert.distanceSequential?{dispatchRevision:alert.dispatchRevision,dispatchType:alert.dispatchType,dispatchWave:alert.dispatchWave,
          offerAcceptNotBefore:alert.offerAcceptNotBefore,offerRevealNotBefore:alert.offerRevealNotBefore,
          offerExpiresAt:alert.offerExpiresAt,offerVip:alert.offerVip,orderAlertExpiresAt:alert.orderAlertExpiresAt}:{}),
        orderId: alert.orderId || "",
        requestId: alert.requestId || "",
        userId: alert.userId || "",
        creatorPhone: alert.creatorPhone || "",
        creatorId: alert.creatorId || "",
        acceptedPhone: alert.acceptedPhone || "",
        acceptedId: alert.acceptedId || "",
        displayOrderId: alert.displayOrderId || "",
        orderSnapshot: alert.orderSnapshot || "",
        orderCreatorId: alert.orderCreatorId || "",
        orderIsDong: alert.orderIsDong || "",
        orderDongPrice: alert.orderDongPrice || "",
        orderCustomerPortal: alert.orderCustomerPortal || "0",
        orderCustomerName: alert.orderCustomerName || "",
        orderAdminCommission: alert.orderAdminCommission || "0",
        orderAudioUrl: alert.orderAudioUrl || "",
        orderStatus: alert.orderStatus || "",
        orderFrozen: alert.orderFrozen || "",
        announcementId: alert.announcementId || "",
        audioFileId: alert.audioFileId || "",
        audioUrl: alert.audioUrl || "",
        audioDurationMs: alert.audioDurationMs || "",
        audioMimeType: alert.audioMimeType || "",
        audioSha256: alert.audioSha256 || "",
        announcementText: alert.announcementText || "",
        createdById: alert.createdById || "",
        createdByName: alert.createdByName || "",
        createdByRole: alert.createdByRole || "",
        createdAt: alert.createdAt || "",
        broadcastRevision: alert.broadcastRevision || "",
        broadcastSequence: alert.broadcastSequence || "",
        lastBroadcastAt: alert.lastBroadcastAt || "",
        repeatCount: alert.repeatCount || "",
        announcementStatus: alert.announcementStatus || "",
        deletedAt: alert.deletedAt || "",
        channelId: alert.channelId,
        chatCategory: alert.chatCategory || "",
        chatChannelId: alert.chatChannelId || "",
        chatDocumentId: alert.chatDocumentId || "",
        chatCustomId: alert.chatCustomId || "",
        chatTimestamp: alert.chatTimestamp || "",
        chatReadReceiptV1: alert.chatDocumentId ? "1" : "",
        title: alert.title,
        body: alert.body
      },
      android: {
        priority: "high",
        ttl: alert.ttlMs || 300000
      }
    }));
    success += result.successCount;
    failed += result.failureCount;
    // CALLME_PUSH_ERROR_SUMMARY_V1: one line per send with the reasons pushes failed (e.g. a token of another
    // Firebase project = mismatched-sender-id, an uninstalled app = registration-token-not-registered).
    if (result.failureCount > 0) {
      const codes = {};
      for (const r of result.responses || []) if (!r?.success) { const c = text(r?.error?.code || "unknown").replace("messaging/", ""); codes[c] = (codes[c] || 0) + 1; }
      log(`push-failures ${alert.action} ${Object.entries(codes).map(([c, n]) => `${c}=${n}`).join(" ")}`);
    }
    await clearInvalidTokens(databases, batch, result.responses, log);
  }
  return { success, failed };
}

// MINGALARPAR_SMART_DISPATCH_SD1
const sd1Sleep=ms=>new Promise(r=>setTimeout(r,ms));
const sd1Norm=v=>text(v).trim();
const sd1OfferId=(orderId,userId)=>"sdo_"+crypto.createHash("sha256").update(`${orderId}:${userId}`).digest("hex").slice(0,30);
const sd1ClaimId=orderId=>"sdc_"+crypto.createHash("sha256").update(orderId).digest("hex").slice(0,30);

function sd1DistanceMeters(a,b,c,d){
  const R=6371000,rad=x=>x*Math.PI/180;
  const p1=rad(a),p2=rad(c),dp=rad(c-a),dl=rad(d-b);
  const x=Math.sin(dp/2)**2+Math.cos(p1)*Math.cos(p2)*Math.sin(dl/2)**2;
  return 2*R*Math.atan2(Math.sqrt(x),Math.sqrt(1-x));
}
async function sd1MaybeGet(db,col,id){
  try{return await db.getDocument({databaseId:DATABASE_ID,collectionId:col,documentId:id});}
  catch(e){if(Number(e?.code)===404)return null;throw e;}
}
async function sd1VipIds(db){
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_VIPS,
    queries:[Query.equal("enabled",true),Query.limit(500)]});
  return new Set((p.documents||[]).map(x=>sd1Norm(x.userId)).filter(Boolean));
}
async function sd1AcceptedAppIds(db){
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ORDERS,
    queries:[Query.equal("status",["accepted","in_progress"]),Query.equal("isManualTrip",false),
      Query.select(["acceptedById"]),Query.limit(5000)]});
  return new Set((p.documents||[]).map(x=>sd1Norm(x.acceptedById)).filter(Boolean));
}
async function sd1FreshLocations(db){
  const now=Date.now(),cutoff=now-120000;
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ACTIVE_LOCATIONS,
    queries:[Query.greaterThan("lastUpdated",cutoff),
      Query.select(["phone","lat","lng","lastUpdated","role"]),Query.limit(5000)]});
  const m=new Map();
  for(const r of p.documents||[]){
    const ph=sd1Norm(r.phone),lat=Number(r.lat),lng=Number(r.lng),fix=Number(r.lastUpdated||0);
    const role=text(r.role).trim().toLowerCase();
    if(ph&&role!=="offline"&&role!=="superadmin"&&Number.isFinite(lat)&&Number.isFinite(lng)&&Math.abs(lat)<=90&&Math.abs(lng)<=180&&!(lat===0&&lng===0)&&fix>=cutoff&&fix<=now+30000){
      m.set(ph,{lat,lng,lastUpdated:fix});
    }
  }
  return m;
}
async function sd1CreateOffer(db,order,user,wave,distanceMeters,isVip,waveOfferedAt){
  const orderId=sd1Norm(order.$id),userId=sd1Norm(user.userId);
  if(!orderId||!userId)return null;
  const id=sd1OfferId(orderId,userId);
  const offeredAt=Math.max(0,Number(waveOfferedAt||Date.now()));
  const audio=Math.max(0,Number(order.audioDurationMs||0));
  // CALLMETAXI_SMART_ACCEPT_3S_SERVER_V1
  // CALLME_ACCEPT_AFTER_AUDIO_V1: VIP accepts at once; everyone else only after the voice note + 3 s
  // (no voice note: 3 s). Was 3 s for everyone, so a non-VIP could accept while the voice note still played.
  const acceptNotBefore=offeredAt+(isVip?0:audio+3000);
  const revealNotBefore=offeredAt+audio+3000;
  try{
    return await db.createDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:id,
      data:{orderId,userId,phone:sd1Norm(user.phone),wave,
        distanceMeters:Math.max(0,Math.round(Number(distanceMeters||0))),
        isVip:Boolean(isVip),offeredAt,audioDurationMs:audio,
        acceptNotBefore,revealNotBefore,status:"OFFERED"}});
  }catch(e){
    if(Number(e?.code)!==409)throw e;
    const existing=await sd1MaybeGet(db,DISPATCH_OFFERS,id);
    if(order.customerPortalOrder===true&&wave==="GLOBAL"&&['STAFF','GLOBAL'].includes(text(existing?.wave).toUpperCase())){
      const tx=await db.createTransaction({ttl:120});let closed=false;
      try{
        // Offer guard fences a concurrent acceptance without creating more RideOrder update events.
        await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:id,transactionId:tx.$id,data:{orderId}});
        const fresh=await db.getDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:id,transactionId:tx.$id});
        const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,transactionId:tx.$id});
        if(live.dispatchHasClaim===true||text(live.acceptedBy).trim()||!['pending','available','active','new'].includes(text(live.status).toLowerCase())||
           !['OFFERED','DECLINED','EXPIRED'].includes(text(fresh.status).toUpperCase())){
          await db.updateTransaction({transactionId:tx.$id,rollback:true});closed=true;return fresh;
        }
        const updated=await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:id,transactionId:tx.$id,
          data:{wave,offeredAt,audioDurationMs:audio,acceptNotBefore,revealNotBefore,status:"OFFERED",isVip:Boolean(isVip)}});
        await db.updateTransaction({transactionId:tx.$id,commit:true});closed=true;return updated;
      }finally{if(!closed)try{await db.updateTransaction({transactionId:tx.$id,rollback:true})}catch{}}
    }
    return existing;
  }
}
const SD1_FANOUT_CONCURRENCY=48;
async function sd1SendWave(db,order,candidates,wave,distances,vips,eventId,log,committedOffers=null){
  const excluded=new Set(Array.isArray(order.excludedDriverIds)?order.excludedDriverIds.map(sd1Norm):[]);
  const creatorPhone=sd1Norm(order.createdBy),creatorId=sd1Norm(order.creatorId);
  const eligible=candidates.filter(user=>
    canReceiveOrder(user.role)&&user.phone!==creatorPhone&&user.userId!==creatorId&&
    !excluded.has(user.userId)&&!excluded.has(user.phone)
  );
  const waveOfferedAt=Date.now();
  const materialized=[];
  // CALLME_BULK_OFFERS_V1: every new offer of the wave in one database statement (was one per driver: with
  // ~1000 drivers the last ones saw the order ~4 s late, and the push went out only after the last one).
  // Drivers that already have an offer for this order go through the original per-driver path below.
  let pending=eligible;
  if(!committedOffers&&typeof db.createDocumentsSkipExisting==="function"&&eligible.length>0){
    const orderId=sd1Norm(order.$id),audio=Math.max(0,Number(order.audioDurationMs||0));
    const docs=eligible.filter(user=>orderId&&sd1Norm(user.userId)).map(user=>{
      const isVip=vips.has(user.userId);
      return {$id:sd1OfferId(orderId,sd1Norm(user.userId)),orderId,userId:sd1Norm(user.userId),phone:sd1Norm(user.phone),wave,
        distanceMeters:Math.max(0,Math.round(Number(distances?.get(user.userId)||0))),isVip,offeredAt:waveOfferedAt,audioDurationMs:audio,
        acceptNotBefore:waveOfferedAt+(isVip?0:audio+3000),revealNotBefore:waveOfferedAt+audio+3000,status:"OFFERED"};
    });
    const made=new Map(((await db.createDocumentsSkipExisting({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documents:docs})).documents||[])
      .map(offer=>[sd1Norm(offer.userId),offer]));
    for(const user of eligible){const offer=made.get(sd1Norm(user.userId));if(offer)materialized.push({user,offer});}
    pending=eligible.filter(user=>sd1Norm(user.userId)&&!made.has(sd1Norm(user.userId)));
  }
  for(let offset=0;offset<pending.length;offset+=SD1_FANOUT_CONCURRENCY){
    const batch=pending.slice(offset,offset+SD1_FANOUT_CONCURRENCY);
    const rows=await Promise.all(batch.map(async user=>{
      const vip=vips.has(user.userId);
      const offer=committedOffers ? committedOffers.get(user.userId) : await sd1CreateOffer(
        db,order,user,wave,distances?.get(user.userId)||0,vip,waveOfferedAt
      );
      return offer?{user,offer}:null;
    }));
    materialized.push(...rows.filter(Boolean));
  }

  // DispatchOffer documents are authoritative. FCM is transport only.
  if(!committedOffers&&order.customerPortalOrder!==true)await db.updateDocument({
    databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id,data:{dispatchWave:wave}
  });

  if(order.customerPortalOrder===true){
    const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id});
    if(live.dispatchHasClaim===true||text(live.acceptedBy).trim()||!['pending','available','active','new'].includes(text(live.status).toLowerCase())||
       (wave==='STAFF'&&text(live.dispatchWave).toUpperCase()!=='STAFF'))return {success:0,failed:0,offers:materialized.length,stopped:true};
  }
  let success=0,failed=0;
  for(const vip of [true,false]){
    const group=materialized.filter(row=>row.offer.isVip===vip&&row.user.token);
    if(group.length===0)continue;
    const sample=group[0].offer;
    const alert={
      action:"SYNC_ORDER",eventType:"CREATE",orderId:sd1Norm(order.$id),
      displayOrderId:canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId),
      orderSnapshot:"1",orderAlertExpiresAt:text((committedOffers||order.customerPortalOrder===true)?sample.offeredAt+(/^D[1-4]S$/.test(wave)?sd1OfferMs(order):120000):(order.alertExpiresAt||Date.now()+120000)),
      orderAlertRevision:text(order.alertRevision||1),
      orderIsScheduled:order.isScheduled===true?"1":"0",orderScheduledAt:text(order.scheduledAt||0),
      orderIsLocked:order.isLocked===true?"1":"0",orderCreatorId:creatorId,
      orderIsDong:order.isDongOrder===true?"1":"0",orderDongPrice:text(order.dongPrice||0),
      orderCustomerPortal:order.customerPortalOrder===true?"1":"0",orderCustomerName:text(order.customerName),orderAdminCommission:text(order.adminOrderCommission||0),
      orderAudioUrl:text(order.audioBase64),orderStatus:text(order.status||"pending"),orderFrozen:"0",
      dispatchRevision:"1",dispatchType:text(order.dispatchType),dispatchWave:wave,
      offerAcceptNotBefore:text(sample.acceptNotBefore),offerRevealNotBefore:text(sample.revealNotBefore),
      offerVip:vip?"1":"0",
      distanceSequential:committedOffers!==null||order.customerPortalOrder===true,
      offerExpiresAt:/^D[1-4]S$/.test(wave)?text(sample.offeredAt+sd1OfferMs(order)):"",
      title:"Call Me Taxi Order အသစ်",
      body:`${canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId)} • ${text(order.pickupAddress)} → ${text(order.dropoffAddress)}`,
      channelId:"new_order_alerts_v2",sound:"noti_sound",tag:`order:${order.$id}`,ttlMs:/^D[1-4]S$/.test(wave)?Math.max(1,sample.offeredAt+sd1OfferMs(order)-Date.now()):300000
    };
    const r=await sendPush(db,group.map(row=>row.user),alert,eventId,log);
    success+=r.success;failed+=r.failed;
  }
  return {success,failed,offers:materialized.length};
}

// CALLMETAXI_ACCEPTANCE_LOCATION_SERVER_AUTHORITY_V1
const sd1AcceptedNoticeId=orderId=>"accepted_"+crypto.createHash("sha256").update(text(orderId)).digest("hex").slice(0,24);
function sd1ClaimAcceptanceLocation(claim){
  const lat=Number(claim?.acceptanceLat||0),lng=Number(claim?.acceptanceLng||0),at=Number(claim?.acceptanceLocationAt||0);
  if(!Number.isFinite(lat)||!Number.isFinite(lng)||lat < -90||lat > 90||lng < -180||lng > 180)return null;
  if((lat===0&&lng===0)||!Number.isFinite(at)||at<=0)return null;
  return {lat,lng,at};
}
async function sd1UpsertAcceptanceNotice(db,order,claim,log){
  const orderId=text(order?.$id).trim(),winnerUserId=text(claim?.winnerUserId).trim();
  const winnerPhone=text(claim?.winnerPhone).trim(),creatorPhone=text(order?.createdBy).trim();
  if(!orderId||!winnerUserId)return false;
  const displayId=canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId||orderId);
  const loc=sd1ClaimAcceptanceLocation(claim),suffix=loc?`|${loc.lat}|${loc.lng}`:"";
  const message=`ACCEPT_NOTI_V4|${displayId}|${winnerUserId}|${winnerPhone}|${orderId}|${creatorPhone}${suffix}`;
  const documentId=sd1AcceptedNoticeId(orderId);
  const data={customId:documentId,chatCategory:"system_notifications",channelId:"global",
    senderId:"system",senderName:"System",senderPhone:"Admin",senderRole:"System",
    text:message,message,imageBase64:"",audioBase64:"",
    timestamp:Number(claim?.claimedAt||Date.now()),isRead:false,type:"silent"};
  const old=await sd1MaybeGet(db,"ChatMessage",documentId);
  try{
    if(old)await db.updateDocument({databaseId:DATABASE_ID,collectionId:"ChatMessage",documentId,data});
    else await db.createDocument({databaseId:DATABASE_ID,collectionId:"ChatMessage",documentId,data});
    return true;
  }catch(e){
    if(Number(e?.code)===409){
      await db.updateDocument({databaseId:DATABASE_ID,collectionId:"ChatMessage",documentId,data});
      return true;
    }
    log(`Acceptance notice failed ${orderId}: ${text(e?.message||e)}`);
    return false;
  }
}

async function sd1PublishClaim(db,orderId,log){
  const claim=await sd1MaybeGet(db,DISPATCH_CLAIMS,sd1ClaimId(orderId));
  if(!claim||claim.published===true)return false;

  // CALLMETAXI_FUTURE_ACCEPT_LOCATION_REQUIRED_V1
  if(!sd1ClaimAcceptanceLocation(claim)){
    log(`Smart claim blocked: acceptance location missing order=${orderId}`);
    return false;
  }

  const wait=Math.max(0,Number(claim.revealAt||0)-Date.now());
  if(wait>0)await sd1Sleep(Math.min(wait,30000));

  const order=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
  const status=text(order.status).toLowerCase();
  const winnerPhone=text(claim.winnerPhone);
  const winnerUserId=text(claim.winnerUserId);
  const pendingLike=["","pending","available","active","new"].includes(status);
  const sameWinnerAccepted=["accepted","assigned"].includes(status) &&
    text(order.acceptedBy)===winnerPhone &&
    text(order.acceptedById)===winnerUserId;

  if(!pendingLike&&!sameWinnerAccepted)return false;

  if(pendingLike){
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,data:{
      status:"accepted",acceptedBy:winnerPhone,acceptedById:winnerUserId,
      acceptedByName:text(claim.winnerName),carNo:text(claim.carNo)}});
  }

  // CALLMETAXI_ACCEPT_NOTICE_AUTHORITY_RELIABILITY_V1
  // DispatchClaim.published is not finalized until the immutable-location notice
  // itself is durably created/updated.
  let noticePublished=false;
  for(let attempt=1;attempt<=4&&!noticePublished;attempt++){
    try{noticePublished=await sd1UpsertAcceptanceNotice(db,order,claim,log);}catch{}
    if(!noticePublished&&attempt<4)await sd1Sleep(150*attempt);
  }

  if(!noticePublished){
    log(`Smart claim accepted but acceptance notice retry remains pending ${orderId}`);
    // Stop the current dispatch wave, but intentionally leave published=false.
    return true;
  }

  await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_CLAIMS,documentId:claim.$id,data:{published:true}});
  log(`Smart claim published ${orderId} acceptanceNotice=true`);
  return true;
}
// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
const MP_RELAY_COUNTERS="SystemCounters";
const MP_DISTANCE_RELAY_DOC="mp-order-relay-distance-v1";
const MP_GLOBAL_RELAY_DOC="mp-order-relay-global-v1";
async function mpOrderRelayRuntimeSettings(db){
  let distanceRelaySeconds=15,globalRelaySeconds=30;
  try{const r=await db.getDocument({databaseId:DATABASE_ID,collectionId:MP_RELAY_COUNTERS,documentId:MP_DISTANCE_RELAY_DOC});const v=Math.trunc(Number(r?.count));if(Number.isFinite(v))distanceRelaySeconds=Math.max(1,Math.min(30,v));}catch{}
  try{const r=await db.getDocument({databaseId:DATABASE_ID,collectionId:MP_RELAY_COUNTERS,documentId:MP_GLOBAL_RELAY_DOC});const v=Math.trunc(Number(r?.count));if(Number.isFinite(v))globalRelaySeconds=Math.max(1,Math.min(120,v));}catch{}
  return {distanceRelaySeconds,globalRelaySeconds};
}
function customerVehicleEligible(order,user){
  const req=text(order?.requestedVehicleClass||"OTHERS").toUpperCase();
  if(isStaff(user?.role)||req==="OTHERS")return true;
  const cls=text(user?.vehicleClass).toUpperCase();
  // Existing Call Me drivers predate vehicleClass. Blank remains eligible so the
  // Customer port cannot black-hole orders until those profiles are classified.
  if(!cls)return true;
  return req==="EV"||req==="FIELDER" ? (cls==="EV"||cls==="FIELDER") : true;
}
async function sd1CompleteCustomerGlobal(db,orderId){
  const tx=await db.createTransaction({ttl:120});let closed=false;
  try{
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,transactionId:tx.$id,data:{dispatchRevision:1}});
    const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,transactionId:tx.$id});
    if(live.customerPortalOrder!==true||live.dispatchHasClaim===true||text(live.acceptedBy).trim()||
       !['pending','available','active','new'].includes(text(live.status).toLowerCase())||
       !['GLOBAL_READY',...(live.isDongOrder===true?['STAFF']:[])].includes(text(live.dispatchWave).toUpperCase())){
      await db.updateTransaction({transactionId:tx.$id,rollback:true});closed=true;return;
    }
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,transactionId:tx.$id,data:{dispatchWave:'GLOBAL'}});
    await db.updateTransaction({transactionId:tx.$id,commit:true});closed=true;
  }finally{if(!closed)try{await db.updateTransaction({transactionId:tx.$id,rollback:true})}catch{}}
}

async function sd1RunCreate(db,order,users,eventId,log,skipCustomerStaffGate=false){
  const type=text(order.dispatchType).toUpperCase();
  if(Number(order.dispatchRevision||0)!==1||!["GLOBAL","DISTANCE"].includes(type))return null;
  if(type==="DISTANCE")return sd1DistanceStep(db,order,eventId,log);
  const vips=type==="GLOBAL"?await sd1VipIds(db):new Set();
  const accepted=type==="GLOBAL"?await sd1AcceptedAppIds(db):new Set();
  const all=users.filter(u=>canReceiveOrder(u.role)&&customerVehicleEligible(order,u)),sent=new Set(),total={success:0,failed:0,offers:0};
  const send=async(list,wave,dist=new Map())=>{
    const state=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id});
    if(state.iceOrder===true||text(state.acceptedBy).trim()||state.dispatchHasClaim===true||
      ["cancelled","canceled","completed","rejected","deleted","frozen","ice"].includes(text(state.status).toLowerCase()))
      return {success:0,failed:0,offers:0,stopped:true};
    const fresh=list.filter(u=>!sent.has(u.userId)); fresh.forEach(u=>sent.add(u.userId));
    const r=await sd1SendWave(db,state,fresh,wave,dist,vips,order.customerPortalOrder===true?`customer:${order.$id}:${wave}:${order.alertRevision||1}`:eventId,log);
    total.success+=r.success;total.failed+=r.failed;total.offers+=Number(r.offers||0); return r;
  };
  if(type==="GLOBAL"&&order.customerPortalOrder===true){
    // Meter review has no automatic timeout. Dong and explicit releases broadcast immediately.
    const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id});
    if(live.isDongOrder!==true&&!skipCustomerStaffGate&&text(live.dispatchWave).toUpperCase()==="STAFF"){
      await send(all.filter(u=>isStaff(u.role)),"STAFF",new Map());
      return {...total,customerStaffFirst:true,awaitingExplicitRelease:true};
    }
    if(live.isDongOrder===true||skipCustomerStaffGate||["GLOBAL_READY","GLOBAL"].includes(text(live.dispatchWave).toUpperCase())){
      await send(all,"GLOBAL");await sd1CompleteCustomerGlobal(db,order.$id);return {...total,customerGlobalReleased:true};
    }
    return {...total,customerStaffFirst:true,awaitingExplicitRelease:true};
  }
  if(type==="GLOBAL"){
    const g2At=Math.max(Date.now(),Number(order.dispatchStartedAt||Date.now())+5000);
    await send(all.filter(u=>vips.has(u.userId)||!accepted.has(u.userId)),"G1");
    const g2Wait=Math.max(0,g2At-Date.now()); if(g2Wait>0)await sd1Sleep(g2Wait);
    if(await sd1PublishClaim(db,order.$id,log))return total;
    await send(all,"G2"); return total;
  }
  return total;
}


// CALLMETAXI_DISTANCE_SEQUENTIAL_V1_28
// RideOrder.update is the durable continuation: one exclusive offer per execution.
// No in-memory cursor or permanent worker ownership can strand a restarted search.
const SD1_DISTANCE_OFFER_MS=5000;
// CALLME_STAFF_DISTANCE_BANDS_V1: Driver/Staff distance orders go to EVERY driver of a band at once
// (D1 = within 1 km, then 2, 3, 4 km, then Global; no VIP preference in distance bands). Each band waits
// the "distance relay" seconds (SystemCounters mp-order-relay-distance-v1, default 15 s, 1-30).
// Customer orders stay one driver at a time, nearest first.
let sd1BandMsCache={ms:15000,at:0};
async function sd1RefreshBandMs(db){
 if(Date.now()-sd1BandMsCache.at<60000)return;
 const {distanceRelaySeconds}=await mpOrderRelayRuntimeSettings(db);
 sd1BandMsCache={ms:distanceRelaySeconds*1000,at:Date.now()};
}
function sd1OfferMs(order){
 if(order?.customerPortalOrder!==true)return sd1BandMsCache.ms||SD1_DISTANCE_OFFER_MS;
 const seconds=order.customerOfferTimeoutSeconds??10;
 if(!Number.isInteger(seconds)||seconds<1||seconds>60)throw new Error("Customer offer timeout is invalid");
 return seconds*1000;
}
async function sd1DistanceRows(db,collectionId,queries=[]){
  const rows=[];let cursor="";
  while(true){
    const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId,
      queries:[...queries,Query.orderAsc("$id"),Query.limit(100),...(cursor?[Query.cursorAfter(cursor)]:[])]});
    const page=p.documents||[];
    if(!page.length)break;
    rows.push(...page);
    const next=text(page[page.length-1].$id);
    if(!next||next===cursor)throw new Error(`Distance pagination stalled: ${collectionId}`);
    cursor=next;
  }
  return rows;
}
function sd1DistanceStopped(order){
  return order.iceOrder===true||order.dispatchHasClaim===true||sd1Norm(order.acceptedBy)||sd1Norm(order.acceptedById)||
    !["","pending","available","active","new"].includes(text(order.status).toLowerCase());
}
function sd1DistanceStamp(order){
  return JSON.stringify([order.$updatedAt,order.dispatchWave,order.dispatchStartedAt,order.status,order.iceOrder,
    order.dispatchHasClaim,order.acceptedBy,order.acceptedById,order.excludedDriverIds]);
}
async function sd1DistanceStep(db,eventOrder,eventId,log){
  const orderId=sd1Norm(eventOrder.$id);
  await sd1RefreshBandMs(db).catch(()=>{});
  let order=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
  const stopped=async value=>sd1DistanceStopped(value)||Boolean(await sd1MaybeGet(db,DISPATCH_CLAIMS,sd1ClaimId(orderId)));
  if(Number(order.dispatchRevision)!==1||text(order.dispatchType).toUpperCase()!=="DISTANCE"||await stopped(order))
    return {distanceStopped:true,success:0,failed:0,offers:0};
  const resumingGlobal=text(order.dispatchWave)==="GLOBAL";
  const initialStamp=sd1DistanceStamp(order);
  if(/^D[1-4]S$/.test(text(order.dispatchWave))){
    const remaining=Math.max(0,Number(order.dispatchStartedAt)+sd1OfferMs(order)-Date.now());
    if(remaining>0)await sd1Sleep(Math.min(remaining,sd1OfferMs(order)));
    order=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
    if(await stopped(order))return {distanceStopped:true,success:0,failed:0,offers:0};
    if(sd1DistanceStamp(order)!==initialStamp)return {distanceDuplicateSuppressed:true,success:0,failed:0,offers:0};
  }
  // Fetch current account eligibility and GPS every step, bypassing the minute cache.
  const [accounts,locations,offers,busyOrders]=await Promise.all([
    sd1DistanceRows(db,USERS,[Query.select(["userId","phone","role","fcmToken","bannedUntil","vehicleClass"])]),
    sd1DistanceRows(db,ACTIVE_LOCATIONS,[Query.greaterThan("lastUpdated",Date.now()-120000),Query.select(["phone","lat","lng","lastUpdated","role"])]),
    sd1DistanceRows(db,DISPATCH_OFFERS,[Query.equal("orderId",orderId)]),
    order.customerPortalOrder===true?sd1DistanceRows(db,ORDERS,[Query.equal("status",["accepted","in_progress"]),Query.select(["acceptedById","acceptedBy"])]):Promise.resolve([])
  ]);
  const busyIdentities=new Set(busyOrders.flatMap(row=>[row.acceptedById,row.acceptedByPublicId,row.acceptedBy]).map(sd1Norm).filter(Boolean));
  const now=Date.now(),excluded=new Set((Array.isArray(order.excludedDriverIds)?order.excludedDriverIds:[]).map(sd1Norm));
  const unique=new Map();
  for(const row of accounts){
    const user={documentId:row.$id,userId:sd1Norm(row.userId),phone:sd1Norm(row.phone),role:text(row.role),
      token:sd1Norm(row.fcmToken),vehicleClass:text(row.vehicleClass).toUpperCase()};
    const banned=Number(row.bannedUntil||0);
    if(!user.userId||!canReceiveOrder(user.role)||banned>now||user.userId===sd1Norm(order.creatorId)||
       user.phone===sd1Norm(order.createdBy)||excluded.has(user.userId)||excluded.has(user.phone)||!customerVehicleEligible(order,user)||busyIdentities.has(user.userId)||busyIdentities.has(user.phone)||busyIdentities.has(sd1Norm(user.documentId)))continue;
    if(!unique.has(user.userId))unique.set(user.userId,user);
  }
  const gps=new Map();
  for(const row of locations){
    const phone=sd1Norm(row.phone),lat=Number(row.lat),lng=Number(row.lng),fix=Number(row.lastUpdated),role=normalizedRole(row.role);
    if(!phone||role==="offline"||role==="superadmin"||!Number.isFinite(lat)||!Number.isFinite(lng)||
       Math.abs(lat)>90||Math.abs(lng)>180||(lat===0&&lng===0)||!Number.isFinite(fix)||fix<now-120000||fix>now+30000)continue;
    if(!gps.has(phone)||fix>gps.get(phone).fix)gps.set(phone,{lat,lng,fix});
  }
  // Staff-review offers (a released start-only Customer order) do not count as distance offers.
  const offered=new Set(offers.filter(o=>!["STAFF","GLOBAL_READY"].includes(text(o.wave).toUpperCase())).map(o=>sd1Norm(o.userId))),distances=new Map();
  const centerLat=Number(order.dispatchCenterLat),centerLng=Number(order.dispatchCenterLng);
  if(Number.isFinite(centerLat)&&Number.isFinite(centerLng)&&Math.abs(centerLat)<=90&&Math.abs(centerLng)<=180){
    for(const user of unique.values()){const fix=gps.get(user.phone);if(fix)distances.set(user.userId,sd1DistanceMeters(centerLat,centerLng,fix.lat,fix.lng));}
  }
  let band=Number(/^D([1-4])S$/.exec(text(order.dispatchWave))?.[1]||1),chosen=null,bandTargets=[];
  for(;!resumingGlobal&&band<=4;band++){
    const eligible=[...unique.values()].filter(u=>!offered.has(u.userId)&&(distances.get(u.userId)??Infinity)<=band*1000);
    eligible.sort((a,b)=>distances.get(a.userId)-distances.get(b.userId)||(a.userId<b.userId?-1:a.userId>b.userId?1:0));
    if(eligible.length){chosen=eligible[0];bandTargets=order.customerPortalOrder===true?[eligible[0]]:eligible.slice(0,76);break;}
  }
  const wave=chosen?`D${band}S`:"GLOBAL";
  // Global resumes from authoritative offer rows and stays below Free's 100-op
  // transaction limit. Already renewed rows never receive duplicate transport.
  const renewed=new Set(offers.filter(o=>o.wave==="GLOBAL"&&Number(o.offeredAt)>=Number(order.dispatchStartedAt)).map(o=>sd1Norm(o.userId)));
  const pendingGlobal=[...unique.values()].filter(u=>!resumingGlobal||!renewed.has(u.userId));
  pendingGlobal.sort((a,b)=>a.userId<b.userId?-1:a.userId>b.userId?1:0);
  const targets=chosen?bandTargets:pendingGlobal.slice(0,76);
  if(resumingGlobal&&!targets.length)return {distanceTerminalWave:"GLOBAL",distanceGlobalFallback:true,success:0,failed:0,offers:0};
  const transaction=await db.createTransaction({ttl:60}),transactionId=transaction.$id;
  const committed=new Map();
  try{
    // First stage an immutable guard to capture RideOrder's version. Re-read live
    // state AFTER staging; commit also rejects any later cancel/claim/worker write.
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,
      data:{dispatchRevision:1},transactionId});
    const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
    if(sd1DistanceStamp(live)!==sd1DistanceStamp(order)||await stopped(live)){
      await db.updateTransaction({transactionId,rollback:true});
      return {distanceDuplicateSuppressed:true,distanceStopped:Boolean(sd1DistanceStopped(live)),success:0,failed:0,offers:0};
    }
    const offeredAt=Date.now(),globalEpoch=resumingGlobal?Number(order.dispatchStartedAt):offeredAt,audio=Math.max(0,Number(order.audioDurationMs||0));
    const old=new Map(offers.map(o=>[sd1Norm(o.userId),o]));
    for(const offer of offers){
      if(offer.status==="OFFERED"&&/^D[1-4]S$/.test(text(offer.wave)))await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
        documentId:offer.$id,data:{status:"EXPIRED"},transactionId});
    }
    for(const user of targets){
      const data={orderId,userId:user.userId,phone:user.phone,wave,distanceMeters:Math.max(0,Math.round(distances.get(user.userId)||0)),
        isVip:false,offeredAt,audioDurationMs:audio,acceptNotBefore:offeredAt+(chosen?0:3000),revealNotBefore:offeredAt+audio+3000,status:"OFFERED"};
      if(order.customerPortalOrder===true||chosen)data.expiresAt=chosen?offeredAt+sd1OfferMs(order):0;
      const previous=old.get(user.userId);
      const row=previous?await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:previous.$id,data,transactionId}):
        await db.createDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:sd1OfferId(orderId,user.userId),data,transactionId});
      committed.set(user.userId,row);
    }
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,
      data:{dispatchWave:wave,dispatchStartedAt:chosen?offeredAt:globalEpoch},transactionId});
    await db.updateTransaction({transactionId,commit:true});
    order={...order,dispatchWave:wave,dispatchStartedAt:chosen?offeredAt:globalEpoch};
  }catch(e){
    try{await db.updateTransaction({transactionId,rollback:true});}catch{}
    if(Number(e?.code)===409)return {distanceDuplicateSuppressed:true,success:0,failed:0,offers:0};
    throw e; // Retriable event failure; never mark a failed transition as delivered.
  }
  // FCM is best effort; committed offer metadata is the realtime source of truth.
  // Stale pushes are bounded by the exclusive deadline and never create offers.
  const live=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
  if(await stopped(live)||sd1DistanceStamp({...live,$updatedAt:undefined})!==sd1DistanceStamp({...order,$updatedAt:undefined})||
     (chosen&&Date.now()>=order.dispatchStartedAt+sd1OfferMs(order)))
    return {distanceStopped:true,success:0,failed:0,offers:targets.length};
  const result=await sd1SendWave(db,order,targets,wave,distances,new Set(),`${eventId}:${wave}:${order.dispatchStartedAt}`,log,committed);
  return {...result,distanceSequential:true,distanceGlobalFallback:wave==="GLOBAL",...(wave==="GLOBAL"&&pendingGlobal.length<=targets.length?{distanceTerminalWave:"GLOBAL"}:{distanceContinuation:true})};
}

// CALLMETAXI_ANNOUNCEMENT_PUSH_V1
function announcementAlert(document, users) {
  const status = text(document.status || "ACTIVE").toUpperCase();
  const id = text(document.$id);
  const revision = text(document.broadcastRevision || 1);
  const sequence = text(document.broadcastSequence || document.lastBroadcastAt || Date.now());
  return {
    resourceId: id,
    fingerprint: [status, revision, sequence].join("|"),
    targets: users.filter(user => canReceiveOrder(user.role)),
    alert: {
      action: "ANNOUNCEMENT",
      eventType: "ANNOUNCEMENT",
      announcementId: id,
      audioFileId: text(document.audioFileId),
      audioUrl: text(document.audioUrl),
      audioDurationMs: text(document.audioDurationMs),
      audioMimeType: text(document.audioMimeType),
      audioSha256: text(document.audioSha256),
      announcementText: text(document.text).slice(0, 1000),
      createdById: text(document.createdById),
      createdByName: text(document.createdByName),
      createdByRole: text(document.createdByRole),
      createdAt: text(document.createdAt),
      broadcastRevision: revision,
      broadcastSequence: sequence,
      lastBroadcastAt: text(document.lastBroadcastAt),
      repeatCount: text(document.repeatCount),
      announcementStatus: status,
      deletedAt: text(document.deletedAt),
      title: "အသိပေးချက် ကြေညာခြင်း",
      body: text(document.text),
      channelId: "callme_general_v2",
      ttlMs: 24 * 60 * 60 * 1000
    }
  };
}

function orderAlert(document, eventName, users) {
  const resourceId = text(document.$id);
  const displayId = canonicalOrderDisplay(
    document,
    document.orderDisplayIdV2 || document.visibleOrderId || document.customId || resourceId.slice(-8)
  );
  const status = text(document.status).toLowerCase();
  // CALLMETAXI_CANCELLED_ICE_NORMAL_PRESENTATION_V1
  // Cancellation is terminal and wins over a stale legacy iceOrder flag.
  const cancelled = ["cancelled", "canceled", "deleted"].includes(status);
  const frozen = !cancelled &&
    (document.iceOrder === true || ["frozen", "ice", "iced"].includes(status));
  const creatorPhone = text(document.createdBy);
  const creatorId = text(document.creatorId);
  const acceptedPhone = text(document.acceptedBy);
  const acceptedId = text(document.acceptedById);
  const excluded = new Set(Array.isArray(document.excludedDriverIds) ? document.excludedDriverIds.map(text) : []);
  const fingerprint = [status, frozen, acceptedPhone, acceptedId].join("|");

  if (frozen) {
    return {
      resourceId,
      fingerprint,
      targets: users.filter((user) => isStaff(user.role) || user.phone === creatorPhone || user.userId === creatorId),
      alert: {
        action: "ORDER_FROZEN",
        eventType: "FREEZE",
        orderId: resourceId,
        title: "Order ရေခဲသွားပါပြီ",
        body: `${displayId} ရေခဲသွားပါပြီ။`,
        channelId: "new_order_alerts_v2",
        sound: "noti_sound",
        tag: `order:${resourceId}`,
        ttlMs: 120000
      }
    };
  }

  if (["accepted", "assigned"].includes(status)) {
    const driverName = text(document.acceptedByName || acceptedId || "Driver");
    const accepterUserId = acceptedId || acceptedPhone || driverName;
    return {
      resourceId,
      fingerprint,
      // CALLMETAXI_ACCEPTED_PUSH_ALL_EXCEPT_TAKER_V22
      targets: users.filter((user) => user.phone !== acceptedPhone && user.userId !== acceptedId),
      alert: {
        action: "ORDER_ACCEPTED",
        eventType: "ACCEPT",
        orderId: resourceId,
        title: "Order ကောက်ယူပြီးပါပြီ",
        body: `OrderID${displayId} ကို userID ${accepterUserId} မှ ကောက်ယူသွားပါပြီ။`,
        creatorPhone,
        creatorId,
        acceptedPhone,
        acceptedId: accepterUserId,
        displayOrderId: displayId,
        dispatchType: Number(document.dispatchRevision || 0) === 1 ? text(document.dispatchType) : "LEGACY",
        channelId: "new_order_alerts_v2",
        sound: "noti_sound",
        tag: `order:${resourceId}`,
        ttlMs: 300000
      }
    };
  }

  if (cancelled) {
    return {
      resourceId,
      fingerprint,
      targets: users.filter((user) =>
        isStaff(user.role) || user.phone === creatorPhone || user.userId === creatorId ||
        user.phone === acceptedPhone || user.userId === acceptedId),
      alert: {
        action: "ORDER_CANCELLED",
        eventType: "CANCEL",
        orderId: resourceId,
        title: "Order ဖျက်သိမ်းလိုက်ပါပြီ",
        body: `${displayId} ကို ဖျက်သိမ်းလိုက်ပါပြီ။`,
        channelId: "new_order_alerts_v2",
        sound: "noti_sound",
        tag: `order:${resourceId}`,
        ttlMs: 300000
      }
    };
  }

  const isCreate = eventName.endsWith(".create");
  const isOpen = !status || ["pending", "available", "active", "new"].includes(status);
  if (!isCreate || !isOpen) return null;
  return {
    resourceId,
    fingerprint: `created|${fingerprint}`,
    targets: users.filter((user) =>
      canReceiveOrder(user.role) &&
      user.phone !== creatorPhone &&
      user.userId !== creatorId &&
      !excluded.has(user.userId) &&
      !excluded.has(user.phone)),
    alert: {
      action: "SYNC_ORDER",
      eventType: "CREATE",
      orderId: resourceId,
      displayOrderId: displayId,
      orderSnapshot: "1",
      orderAlertExpiresAt: text(document.alertExpiresAt || (Number(document.timestamp || Date.now()) + 120000)),
      orderAlertRevision: text(document.alertRevision || 1),
      orderIsScheduled: document.isScheduled === true ? "1" : "0",
      orderScheduledAt: text(document.scheduledAt || 0),
      orderIsLocked: document.isLocked === true ? "1" : "0",
      orderCreatorId: creatorId,
      orderIsDong: document.isDongOrder === true ? "1" : "0",
      orderDongPrice: text(document.dongPrice || 0),
      orderCustomerPortal: document.customerPortalOrder === true ? "1" : "0",
      orderCustomerName: text(document.customerName),
      orderAdminCommission: text(document.adminOrderCommission || 0),
      orderAudioUrl: text(document.audioBase64),
      orderStatus: status || "pending",
      orderFrozen: frozen ? "1" : "0",
      title: "Call Me Taxi Order အသစ်",
      body: `${displayId} • ${text(document.pickupAddress || "တက်မည့်နေရာ မဖော်ပြထားပါ")} → ${text(document.dropoffAddress || "ဆင်းမည့်နေရာ မဖော်ပြထားပါ")} • ${Number(document.cost || 0).toLocaleString()} Ks`,
      channelId: "new_order_alerts_v2",
      sound: "noti_sound",
      tag: `order:${resourceId}`,
      ttlMs: 300000
    }
  };
}

function canonicalOrderDisplay(document, rawValue) {
  const raw = text(rawValue).trim();
  const customerId = raw.match(/^CS-([MD])(\d{3,})$/i);
  if (customerId) return `CS-${customerId[1].toUpperCase()}${customerId[2]}`;
  const existing = raw.match(/^(App|Man|Dis)-([MD])(\d{3})$/i);
  if (existing) {
    const source = existing[1].toLowerCase() === "man" ? "Man" :
      (existing[1].toLowerCase() === "dis" || existing[1].toLowerCase() === "d") ? "Dis" : "App";
    return `${source}-${existing[2].toUpperCase()}${existing[3]}`;
  }
  const numeric = raw.match(/(\d{1,3})$/);
  if (!numeric) return raw || text(document.$id).slice(-8);
  const number = Number(numeric[1]);
  if (!Number.isInteger(number) || number < 1 || number > 999) return raw;
  const manual = document.isManualTrip === true || text(document.orderSource).toLowerCase() === "manual";
  const dong = document.isDongOrder === true || Number(document.dongPrice || 0) > 0 || text(document.pricingMode).toLowerCase() === "dong";
  return `${manual ? "Man" : "App"}-${dong ? "D" : "M"}${String(number).padStart(3, "0")}`;
}

// CALLMETAXI_CUSTOMER_GRAB_UX_V1
function registrationAlert(document, users) {
  const status = text(document.status).toLowerCase();
  const resourceId = text(document.$id);
  const name = text(document.name || "User");
  const phone = text(document.phone);
  if (status === "pending") {
    return {
      resourceId,
      fingerprint: `pending|${text(document.requestedAt)}`,
      targets: users.filter((user) => isStaff(user.role)),
      alert: {
        action: "REGISTRATION_PENDING",
        eventType: "CREATE",
        requestId: resourceId,
        title: "Register request အသစ်",
        body: `${name} (${phone}) — Manage Users pending တွင် စစ်ဆေးပါ။`,
        channelId: "registration_alerts_v3",
        sound: "noti_sound",
        tag: `registration:${resourceId}`,
        ttlMs: 86400000
      }
    };
  }
  // CALLMETAXI_STRICT_IDS_CUSTOMER_AUTO_V1
  if (status === "customer_created") {
    const userId = text(document.userId);
    const exactStaffRoles = new Set(["superadmin", "admin", "monitor"]);
    const targets = users.filter((user) => exactStaffRoles.has(text(user.role).replace(/\s+/g, "").toLowerCase()));
    return {
      resourceId,
      fingerprint: `customer_created|${text(document.reviewedAt)}|${userId}`,
      targets,
      alert: {
        action: "CUSTOMER_ACCOUNT_CREATED",
        eventType: "CUSTOMER_CREATED",
        requestId: resourceId,
        userId,
        title: "CallMeTaxi Customer Account",
        body: `Customer Account အသစ် ဖွင့်ထားပါသည် (${userId})`,
        channelId: "registration_alerts_v3",
        sound: "noti_sound",
        tag: `customer-created:${resourceId}`,
        ttlMs: 604800000
      }
    };
  }
  if (status === "approved") {
    const userId = text(document.userId);
    const requestToken = text(document.fcmToken).trim();
    const targets = users.filter((user) => user.phone === phone || (userId && user.userId === userId));
    if (requestToken && !targets.some((user) => user.token === requestToken)) {
      targets.push({ documentId: "", userId, phone, role: text(document.selectedRole), token: requestToken });
    }
    return {
      resourceId,
      fingerprint: `approved|${text(document.reviewedAt)}|${userId}`,
      targets,
      alert: {
        action: "REGISTRATION_APPROVED",
        eventType: "APPROVE",
        requestId: resourceId,
        userId,
        title: "CallMeTaxi Account Approved",
        body: `${name} account စတင်အသုံးပြုနိုင်ပါပြီ`,
        channelId: "registration_alerts_v3",
        sound: "noti_sound",
        tag: `registration-approved:${resourceId}`,
        ttlMs: 604800000
      }
    };
  }
  return null;
}

async function usersForChat(document, databases, log) {
  const category = text(document.chatCategory || document.category);
  const channelId = text(document.channelId);
  const senderRole = text(document.senderRole);
  const messageType = text(document.type).trim().toLowerCase();
  const senderId = text(document.senderId);
  if (category === "support_chats") {
    // CALLMETAXI_CHAT_BELL_OPPOSITE_SIDE_ONLY_V1
    if (messageType === "chat_bell") {
      return isStaff(senderRole)
        ? loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] })
        : loadStaffUsers(databases);
    }
    // MINGALARPAR_SUPPORT_SYSTEM_TARGET_ONLY_CUSTOM_AUDIO_V1
    if (senderId === "system") {
      return loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
    }
    // CALLMETAXI_SUPPORT_SHARED_STAFF_FANOUT_V1
    // Human staff reply is one shared Support conversation: target user receives it,
    // and every other staff session receives the same event for realtime/background parity.
    return isStaff(senderRole)
      ? mergeUsers(
          loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] }),
          loadStaffUsers(databases)
        )
      : loadStaffUsers(databases);
  }
  if (category === "admin_group_chat") return loadStaffUsers(databases);
  if (category === "admin_commission_alerts") return loadAdminUsers(databases);
  if (category === "cash_withdrawal_alerts") return loadStaffUsers(databases);
  if (category === "system_notifications") {
    return channelId === "global"
      ? loadStaffUsers(databases)
      : loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
  }
  if (category === "private_messages" && channelId) {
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
      });
    } catch (exception) {
      log(`Private chat participant lookup failed for ${channelId}: ${exception.message}`);
      return [];
    }
  }
  return loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
}

async function chatAlert(document, users, databases, log) {
  // CALLMETAXI_SCHEDULED_REMINDER_DEDICATED_AUDIO_ONLY_V1
  // T30/T20 have their own data-only pushes + bundled audio. Their persisted
  // ChatMessage history rows must never create a second generic CHAT_MESSAGE alert.
  const reminderType = text(document.type).trim().toLowerCase();
  if (["order_scheduled_reminder", "order_scheduled_reminder_t20"].includes(reminderType)) return null;
  const resourceId = text(document.$id);
  const category = text(document.chatCategory || document.category);
  const channelId = text(document.channelId);
  const senderPhone = text(document.senderPhone);
  const senderId = text(document.senderId);
  const senderRole = text(document.senderRole);
  const rawBody = text(document.text || document.message);
  const rawType = text(document.type);
  const isChatBell = rawType.trim().toLowerCase() === "chat_bell";
  const lowBalanceSystem = category === "support_chats" && senderId === "system" &&
    (rawBody.includes("ငွေလက်ကျန်") || rawBody.toLowerCase().includes("wallet balance")) &&
    (rawBody.includes("၂၀၀၀") || rawBody.includes("2000")) &&
    (rawBody.includes("အောက်") || rawBody.includes("နည်းနေ") || rawBody.toLowerCase().includes("low"));
  const chatMessageType = lowBalanceSystem ? "low_balance_2000" : rawType;
  // The Order update already sends ORDER_ACCEPTED. Keep the system ChatMessage for history only.
  if (category === "system_notifications" &&
      (rawBody.startsWith("ACCEPT_NOTI_V4|") || rawBody.startsWith("ACCEPT_NOTI_V3|"))) {
    return null;
  }

  let targets = users;

  targets = targets.filter((user) => user.phone !== senderPhone && user.userId !== senderId);
  const body = isChatBell ? "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ" : (rawBody ||
    (text(document.audioBase64) ? "အသံ Message အသစ်ရောက်ပါသည်။" :
      text(document.imageBase64) ? "ဓာတ်ပုံ Message အသစ်ရောက်ပါသည်။" : "Message အသစ်ရောက်ပါသည်။"));
  const isWallet = text(document.type) === "money_sound";

  // CALLMETAXI_PRIVATE_LIFECYCLE_AUDIO_IDENTITY_V1
  // Recipients are unchanged; Android uses these additive fields only for sound routing.
  let privateParticipants = null;
  if (category === "private_messages" && channelId) {
    try {
      privateParticipants = await loadOrderParticipants(databases, channelId);
    } catch (exception) {
      log(`Private lifecycle identity lookup failed for ${channelId}: ${exception.message}`);
    }
  }
  return {
    resourceId,
    fingerprint: `created|${text(document.timestamp || document.$createdAt)}`,
    targets,
    alert: {
      action: isWallet ? "WALLET_EVENT" : "CHAT_MESSAGE",
      eventType: "CREATE",
      orderId: category === "private_messages" ? channelId : "",
      title: isWallet ? "CallMeTaxi Wallet" : (isChatBell ? "Call Me Taxi" : text(document.senderName || "CallMeTaxi Message")),
      body: body.slice(0, 600),
      channelId: isWallet ? "wallet_alerts_v2" : "chat_alerts_v2",
      chatCategory: category,
      chatChannelId: channelId,
      chatDocumentId: resourceId,
      chatCustomId: text(document.customId) || resourceId,
      chatTimestamp: text(document.timestamp),
      // CALLMETAXI_CHAT_MESSAGE_TYPE_PUSH_PROPAGATION_V1
      chatMessageType: text(document.type).trim().toLowerCase(),
      chatMessageType,
      privateCreatorPhone: text(privateParticipants?.creatorPhone),
      privateCreatorId: text(privateParticipants?.creatorId),
      privateDriverPhone: text(privateParticipants?.driverPhone),
      privateDriverId: text(privateParticipants?.driverId),
      sound: isWallet ? "money_sound" : "message_sound",
      tag: `chat:${resourceId}`,
      ttlMs: isChatBell ? 120000 : 86400000
    }
  };
}

function walletAlert(document, users) {
  const resourceId = text(document.$id);
  const userId = text(document.userId);
  const phone = text(document.phone);
  const amount = Number(document.amount || 0);
  const targets = users.filter((user) => user.userId === userId || (phone && user.phone === phone));
  return {
    resourceId,
    fingerprint: `created|${text(document.timestamp || document.$createdAt)}`,
    targets,
    alert: {
      action: "WALLET_EVENT",
      eventType: text(document.type || "WALLET"),
      userId,
      title: "CallMeTaxi Wallet",
      body: text(document.description) || `Wallet ပြောင်းလဲမှု ${amount.toLocaleString()} Ks`,
      channelId: "wallet_alerts_v2",
      sound: "money_sound",
      tag: `wallet:${resourceId}`,
      ttlMs: 86400000
    }
  };
}

function updateAlert(document, users) {
  if (document.updatesEnabled === false || !text(document.apkUrl)) return null;
  const versionCode = Number(document.latestVersionCode || 0);
  if (versionCode <= 0) return null;
  const resourceId = text(document.$id || "stable");
  const versionName = text(document.latestVersionName).trim() || text(versionCode);
  const updateMessage = `${versionName} အသစ်ထွက်ပါပြီ။ Update လုပ်နိုင်ပါပြီ။`;
  return {
    resourceId,
    fingerprint: `version|${versionCode}|${text(document.apkChecksum)}`,
    targets: users,
    alert: {
      action: "APP_UPDATE_AVAILABLE",
      eventType: "PUBLISH",
      title: "CallMeTaxi Update အသစ်",
      body: updateMessage,
      channelId: "app_update_alerts_v1",
      sound: "default",
      tag: `update:${versionCode}`,
      ttlMs: 604800000
    }
  };
}

// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_BEGIN
// CALLMETAXI_REAL_ORDER_PRESENTATION_V1_3
// CALLMETAXI_FAKE_ORDER_FORM_LOCATION_NORMAL_PRESENTATION_V1_4
// CALLMETAXI_FAKE_ORDER_DIRECT_GOOGLE_MAPS_LINK_V1_2
// CALLMETAXI_FAKE_ORDER_ARBITRARY_ACCEPTED_USER_ID_V1
const CALLME_TEST_COLLECTION = "TestOrderEventV1";
const CALLME_TEST_AUDIO_BUCKET = "TestOrderAudioV1";
const CALLME_TEST_LOCK_ID = "test-order-active-v1";
const CALLME_TEST_DISCLOSURE = "TEST";
const CALLME_TEST_CREATOR_IDS = new Set(["0000", "0001"]);
const CALLME_TEST_MAX_AUDIO_BYTES = 420 * 1024;
const CALLME_TEST_MAX_RECORDED_MS = 25_000;
const CALLME_TEST_EVENT_TTL_MS = 60 * 60_000;
const CALLME_TEST_ACTIVE_LOCK_MS = 90_000;
const CALLME_TEST_POST_ACCEPT_RETENTION_MS = 30_000;
const CALLME_TEST_USERS = "UserAccount";
const CALLME_TEST_PROFILES = "DriverProfile";
const CALLME_TEST_SESSIONS = "LegacySessionV2";

class CallmeTestError extends Error {
  constructor(message, status = 400, code = "TEST_ORDER_INVALID") {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const callmeTestText = (value) => String(value ?? "").trim();
const callmeTestNow = () => Date.now();
const callmeTestHash = (value) =>
  createHash("sha256").update(String(value ?? "")).digest("hex");
const callmeTestDelay = (ms) =>
  new Promise((resolve) => setTimeout(resolve, Math.max(0, Number(ms) || 0)));

function callmeTestBody(req) {
  if (req?.bodyJson && typeof req.bodyJson === "object") return req.bodyJson;
  if (typeof req?.body === "string" && req.body.trim()) {
    try { return JSON.parse(req.body); } catch {}
  }
  return {};
}

function callmeTestRuntime(req) {
  const endpoint =
    process.env.APPWRITE_FUNCTION_API_ENDPOINT ||
    process.env.APPWRITE_ENDPOINT ||
    "https://sgp.cloud.appwrite.io/v1";
  const project =
    process.env.APPWRITE_FUNCTION_PROJECT_ID ||
    process.env.APPWRITE_PROJECT_ID;
  const key =
    req?.headers?.["x-appwrite-key"] ||
    req?.headers?.["X-Appwrite-Key"] ||
    process.env.APPWRITE_FUNCTION_API_KEY ||
    process.env.APPWRITE_API_KEY;
  if (!project || !key) {
    throw new CallmeTestError(
      "Appwrite runtime credentials are missing",
      500,
      "TEST_RUNTIME_CREDENTIALS"
    );
  }
  const client = new Client().setEndpoint(endpoint).setProject(project).setKey(key);
  return { endpoint, project, key, databases: new Databases(client) };
}

async function callmeTestMaybeGet(databases, collectionId, documentId) {
  try {
    return await databases.getDocument({
      databaseId: DATABASE_ID,
      collectionId,
      documentId
    });
  } catch (error) {
    if (Number(error?.code) === 404) return null;
    throw error;
  }
}

async function callmeTestProfileName(databases, account) {
  const direct = callmeTestText(account?.name);
  if (direct) return direct;
  const phone = callmeTestText(account?.phone);
  if (!phone) return callmeTestText(account?.userId);
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: CALLME_TEST_PROFILES,
    queries: [Query.equal("phone", [phone]), Query.limit(2)]
  });
  return callmeTestText(result.documents[0]?.name) ||
    callmeTestText(account?.userId) ||
    "User";
}

function callmeTestNormalizedRole(value) {
  return callmeTestText(value).toLowerCase().replace(/[\s_-]+/g, "");
}

async function callmeTestActor(databases, body) {
  const token = callmeTestText(body.sessionToken);
  if (!token || token.length > 512) {
    throw new CallmeTestError("Session is invalid", 401, "SESSION_INVALID");
  }
  const tokenHash = callmeTestHash(token);
  const sessionResult = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: CALLME_TEST_SESSIONS,
    queries: [Query.equal("tokenHash", [tokenHash]), Query.limit(2)]
  });
  if (sessionResult.documents.length !== 1) {
    throw new CallmeTestError("Session is invalid", 401, "SESSION_INVALID");
  }
  const session = sessionResult.documents[0];
  if (session.revoked === true || Number(session.expiresAt || 0) <= callmeTestNow()) {
    throw new CallmeTestError("Session has expired", 401, "SESSION_EXPIRED");
  }
  const account = await databases.getDocument({
    databaseId: DATABASE_ID,
    collectionId: CALLME_TEST_USERS,
    documentId: callmeTestText(session.accountDocumentId)
  });
  // CALLME_UID_SESSION_COMPAT_V8_IMMUTABLE_ACCOUNT_DOC
  // Trust the immutable account document binding; never trust the stale visible ID alone.
  if (
    callmeTestText(account.$id) !== callmeTestText(session.accountDocumentId) ||
    callmeTestText(account.phone) !== callmeTestText(session.phone)
  ) {
    throw new CallmeTestError(
      "Session identity no longer matches",
      401,
      "SESSION_STALE"
    );
  }
  if (callmeTestNormalizedRole(account.role) !== callmeTestNormalizedRole(session.role)) {
    throw new CallmeTestError(
      "Session role changed; log in again",
      401,
      "SESSION_ROLE_CHANGED"
    );
  }
  if (Number(account.bannedUntil || 0) > callmeTestNow()) {
    throw new CallmeTestError(
      "Account is temporarily suspended",
      403,
      "ACCOUNT_BANNED"
    );
  }
  if (!CALLME_TEST_CREATOR_IDS.has(callmeTestText(account.userId))) {
    throw new CallmeTestError(
      "Fake Order access မရှိပါ။",
      403,
      "TEST_ORDER_CREATOR_NOT_ALLOWED"
    );
  }
  return {
    ...account,
    name: await callmeTestProfileName(databases, account)
  };
}

function callmeTestGoogleMapsLink(value) {
  const link = callmeTestText(value);
  if (link.length < 8 || link.length > 1_000) {
    throw new CallmeTestError("Google Maps link မမှန်ပါ။");
  }
  let url;
  try { url = new URL(link); } catch {
    throw new CallmeTestError("Google Maps link မမှန်ပါ။");
  }
  if (url.protocol !== "https:") {
    throw new CallmeTestError("HTTPS Google Maps link သာ အသုံးပြုပါ။");
  }
  const host = url.hostname.toLowerCase().replace(/\.$/, "");
  const allowed =
    host === "maps.app.goo.gl" ||
    host === "goo.gl" ||
    host === "maps.google.com" ||
    host.endsWith(".google.com") ||
    /(^|\.)google\.[a-z.]{2,}$/.test(host);
  if (!allowed) throw new CallmeTestError("Google Maps link domain မဟုတ်ပါ။");
  return link;
}

function callmeTestNumber(value, name, min, max) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < min || number > max) {
    throw new CallmeTestError(`${name} မမှန်ပါ။`);
  }
  return number;
}

function callmeTestOptionalLocationPoint(body) {
  const latitudePresent =
    body.latitude !== undefined &&
    body.latitude !== null &&
    callmeTestText(body.latitude) !== "";
  const longitudePresent =
    body.longitude !== undefined &&
    body.longitude !== null &&
    callmeTestText(body.longitude) !== "";
  if (latitudePresent !== longitudePresent) {
    throw new CallmeTestError(
      "Location latitude/longitude နှစ်ခုလုံး အတူပါရပါမည်။"
    );
  }
  if (!latitudePresent) {
    return { latitude: null, longitude: null };
  }
  const latitude = callmeTestNumber(body.latitude, "latitude", -90, 90);
  const longitude = callmeTestNumber(body.longitude, "longitude", -180, 180);
  if (latitude === 0 && longitude === 0) {
    throw new CallmeTestError("Location coordinates မမှန်ပါ။");
  }
  return { latitude, longitude };
}

function callmeTestAudio(body) {
  const encoded = callmeTestText(body.audioBase64);
  if (!encoded || encoded.length > 600_000) {
    throw new CallmeTestError("Audio Record size မမှန်ပါ။");
  }
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encoded) || encoded.length % 4 !== 0) {
    throw new CallmeTestError("Audio Record base64 မမှန်ပါ။");
  }
  let buffer;
  try { buffer = Buffer.from(encoded, "base64"); } catch {
    throw new CallmeTestError("Audio Record decode မရပါ။");
  }
  if (!buffer.length || buffer.length > CALLME_TEST_MAX_AUDIO_BYTES) {
    throw new CallmeTestError("Audio Record သည် 420 KiB အောက် ဖြစ်ရပါမည်။");
  }
  // MediaRecorder MPEG_4/AAC output carries an ISO-BMFF `ftyp` box near the start.
  if (buffer.length < 12 || buffer.subarray(4, 8).toString("ascii") !== "ftyp") {
    throw new CallmeTestError("Audio Record file type မမှန်ပါ။");
  }
  return buffer;
}

async function callmeTestUploadAudio(runtime, fileId, buffer) {
  const form = new FormData();
  form.append("fileId", fileId);
  form.append("file", new Blob([buffer], { type: "audio/mp4" }), `${fileId}.m4a`);
  const response = await fetch(
    `${runtime.endpoint}/storage/buckets/${encodeURIComponent(CALLME_TEST_AUDIO_BUCKET)}/files`,
    {
      method: "POST",
      headers: {
        "X-Appwrite-Project": runtime.project,
        "X-Appwrite-Key": runtime.key
      },
      body: form
    }
  );
  const body = await response.text();
  if (!response.ok) {
    throw new CallmeTestError(
      `TEST audio upload failed HTTP ${response.status}: ${body.slice(0, 300)}`,
      500,
      "TEST_AUDIO_UPLOAD_FAILED"
    );
  }
  return `${runtime.endpoint}/storage/buckets/${encodeURIComponent(CALLME_TEST_AUDIO_BUCKET)}/files/${encodeURIComponent(fileId)}/view?project=${encodeURIComponent(runtime.project)}`;
}

async function callmeTestDeleteAudio(runtime, fileId) {
  if (!fileId) return;
  const response = await fetch(
    `${runtime.endpoint}/storage/buckets/${encodeURIComponent(CALLME_TEST_AUDIO_BUCKET)}/files/${encodeURIComponent(fileId)}`,
    {
      method: "DELETE",
      headers: {
        "X-Appwrite-Project": runtime.project,
        "X-Appwrite-Key": runtime.key
      }
    }
  );
  if (!response.ok && response.status !== 404) {
    throw new Error(`TEST audio delete HTTP ${response.status}`);
  }
}

async function callmeTestGlobalUsers(databases) {
  const output = [];
  let offset = 0;
  while (offset < 5_000) {
    const page = await databases.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_USERS,
      queries: [
        Query.limit(100),
        Query.offset(offset),
        Query.orderAsc("$id")
      ]
    });
    output.push(...page.documents);
    if (page.documents.length < 100) break;
    offset += page.documents.length;
  }
  const seen = new Set();
  return output.filter((account) => {
    const token = callmeTestText(account.fcmToken);
    const recipientKey = JSON.stringify([token, callmeTestText(account.phone), callmeTestText(account.userId)]);
    if (!token || seen.has(recipientKey)) return false;
    if (Number(account.bannedUntil || 0) > callmeTestNow()) return false;
    seen.add(recipientKey);
    return true;
  });
}

// CALLMETAXI_FAKE_ACCEPT_RECIPIENT_PARITY_V1
function callmeTestRecipientAudience(users, { excludeUserId = "", excludePhone = "" } = {}) {
  const userId = callmeTestText(excludeUserId);
  const phone = callmeTestText(excludePhone);
  return users.filter((user) =>
    (!userId || callmeTestText(user.userId) !== userId) &&
    (!phone || callmeTestText(user.phone) !== phone)
  );
}

async function callmeTestSendGlobal(databases, payload, exclusions = {}) {
  initializeFirebase();
  const users = callmeTestRecipientAudience(
    await callmeTestGlobalUsers(databases),
    exclusions
  );
  const tokens = users.map((user) => callmeTestText(user.fcmToken)).filter(Boolean);
  if (!tokens.length) {
    throw new CallmeTestError(
      "Global FCM token မရှိပါ။",
      409,
      "TEST_ORDER_NO_RECIPIENTS"
    );
  }

  let successCount = 0;
  let failureCount = 0;
  for (let index = 0; index < tokens.length; index += 500) {
    const chunk = users.slice(index, index + 500).map((user) => ({
      token: callmeTestText(user.fcmToken), phone: callmeTestText(user.phone),
      userId: callmeTestText(user.userId)
    }));
    const response = await getMessaging().sendEach(sessionPushMessages(chunk, {
      data: Object.fromEntries(
        Object.entries(payload).map(([key, value]) => [key, String(value ?? "")])
      ),
      android: {
        priority: "high",
        ttl: 120_000
      }
    }));
    successCount += Number(response.successCount || 0);
    failureCount += Number(response.failureCount || 0);
  }
  if (!successCount) {
    throw new CallmeTestError(
      "Global TEST Order FCM တစ်လုံးမှ မပို့နိုင်ပါ။",
      502,
      "TEST_ORDER_FCM_FAILED"
    );
  }
  return { successCount, failureCount, tokenCount: tokens.length };
}

async function callmeTestCleanup(runtime) {
  const cutoff = callmeTestNow();
  let deleted = 0;
  try {
    const result = await runtime.databases.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      queries: [Query.lessThan("expiresAt", cutoff), Query.limit(100)]
    });
    for (const document of result.documents) {
      try { await callmeTestDeleteAudio(runtime, callmeTestText(document.audioFileId)); } catch {}
      try {
        await runtime.databases.deleteDocument({
          databaseId: DATABASE_ID,
          collectionId: CALLME_TEST_COLLECTION,
          documentId: document.$id
        });
        deleted += 1;
      } catch {}
    }
  } catch {}
  return deleted;
}

async function callmeTestAcquireLock(databases, eventId) {
  const current = await callmeTestMaybeGet(
    databases,
    CALLME_TEST_COLLECTION,
    CALLME_TEST_LOCK_ID
  );
  if (current) {
    if (Number(current.expiresAt || 0) > callmeTestNow()) {
      throw new CallmeTestError(
        "လက်ရှိ Global TEST Order တစ်ခု run နေပါသည်။",
        409,
        "TEST_ORDER_ALREADY_ACTIVE"
      );
    }
    await databases.deleteDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: CALLME_TEST_LOCK_ID
    });
  }
  try {
    await databases.createDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: CALLME_TEST_LOCK_ID,
      data: {
        kind: "LOCK",
        eventId,
        status: "ACTIVE",
        createdAt: callmeTestNow(),
        expiresAt: callmeTestNow() + CALLME_TEST_ACTIVE_LOCK_MS
      }
    });
  } catch (error) {
    if (Number(error?.code) === 409) {
      throw new CallmeTestError(
        "လက်ရှိ Global TEST Order တစ်ခု run နေပါသည်။",
        409,
        "TEST_ORDER_ALREADY_ACTIVE"
      );
    }
    throw error;
  }
}

async function callmeTestReleaseLock(databases, eventId) {
  const lock = await callmeTestMaybeGet(
    databases,
    CALLME_TEST_COLLECTION,
    CALLME_TEST_LOCK_ID
  );
  if (lock && callmeTestText(lock.eventId) === eventId) {
    await databases.deleteDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: CALLME_TEST_LOCK_ID
    });
  }
}

function callmeTestPushPayload(event, action) {
  const acceptedText =
    `OrderID${callmeTestText(event.displayId)} ကို userID ${callmeTestText(event.acceptedUserId)} မှ ကောက်ယူသွားပါပြီ။`;
  const accepted = action === "TEST_ORDER_ACCEPTED_V1";
  const latitudeNumber = Number(event.latitude);
  const longitudeNumber = Number(event.longitude);
  const coordinatesPresent =
    Number.isFinite(latitudeNumber) &&
    Number.isFinite(longitudeNumber) &&
    (latitudeNumber !== 0 || longitudeNumber !== 0);
  return {
    action,
    testDisclosure: CALLME_TEST_DISCLOSURE,
    eventId: callmeTestText(event.eventId),
    displayId: callmeTestText(event.displayId),
    creatorUserId: callmeTestText(event.creatorUserId),
    // CALLME_FAKE_EXACT_DETAIL_PAYLOAD_V1
    creatorName: callmeTestText(event.creatorName),
    creatorPhone: callmeTestText(event.creatorPhone),
    acceptedUserId: callmeTestText(event.acceptedUserId),
    acceptedName: callmeTestText(event.acceptedName),
    acceptedPhone: callmeTestText(event.acceptedPhone),
    locationLink: callmeTestText(event.locationLink),
    latitude: accepted && coordinatesPresent ? String(latitudeNumber) : "",
    longitude: accepted && coordinatesPresent ? String(longitudeNumber) : "",
    audioUrl: action === "TEST_ORDER_NEW_V1" ? callmeTestText(event.audioUrl) : "",
    acceptAt: String(event.acceptAt || 0),
    expiresAt: String(event.expiresAt || 0),
    title: action === "TEST_ORDER_NEW_V1"
      ? "Call Me Taxi Order အသစ်"
      : "Order ကောက်ယူပြီးပါပြီ",
    body: action === "TEST_ORDER_NEW_V1"
      ? `${callmeTestText(event.displayId)} • တက်မည့်နေရာ မဖော်ပြထားပါ → ဆင်းမည့်နေရာ မဖော်ပြထားပါ • 0 Ks`
      : acceptedText
  };
}

async function callmeTestSpawnWorker(runtime, eventId, workerToken) {
  const request = {
    body: JSON.stringify({
      action: "AUTO_ACCEPT_TEST_ORDER_V1",
      eventId,
      workerToken,
      testDisclosure: CALLME_TEST_DISCLOSURE
    }),
    async: true,
    path: "/",
    method: "POST",
    headers: { "content-type": "application/json" }
  };
  const response = await fetch(
    `${runtime.endpoint}/functions/callmetaxi-push-events-v2/executions`,
    {
      method: "POST",
      headers: {
        "X-Appwrite-Project": runtime.project,
        "X-Appwrite-Key": runtime.key,
        "Content-Type": "application/json"
      },
      body: JSON.stringify(request)
    }
  );
  const raw = await response.text();
  if (!response.ok) {
    throw new CallmeTestError(
      `TEST auto-accept worker create failed HTTP ${response.status}: ${raw.slice(0, 300)}`,
      500,
      "TEST_WORKER_CREATE_FAILED"
    );
  }
  const parsed = JSON.parse(raw);
  return callmeTestText(parsed.$id || parsed.id);
}

async function callmeTestCreate(runtime, body) {
  if (body.testDisclosure !== CALLME_TEST_DISCLOSURE) {
    throw new CallmeTestError(
      "TEST disclosure is required",
      400,
      "TEST_DISCLOSURE_REQUIRED"
    );
  }
  const actor = await callmeTestActor(runtime.databases, body);
  await callmeTestCleanup(runtime);
  const suffix = callmeTestText(body.orderSuffix);
  const acceptedId = callmeTestText(body.acceptedUserId);
  if (!/^\d{3}$/.test(suffix)) {
    throw new CallmeTestError("Order ID နောက်ဆုံး ဂဏန်း ၃ လုံး ပြည့်ရပါမည်။");
  }
  if (!/^\d{4}$/.test(acceptedId)) {
    throw new CallmeTestError("Accept User ID ဂဏန်း ၄ လုံး ပြည့်ရပါမည်။");
  }

  const link = callmeTestGoogleMapsLink(body.locationLink);
  const { latitude, longitude } = callmeTestOptionalLocationPoint(body);
  const recordedAudioDurationMs = Math.trunc(
    callmeTestNumber(
      body.recordedAudioDurationMs,
      "recordedAudioDurationMs",
      250,
      CALLME_TEST_MAX_RECORDED_MS
    )
  );
  const introAudioDurationMs = Math.trunc(
    callmeTestNumber(body.introAudioDurationMs, "introAudioDurationMs", 0, 15_000)
  );
  const audio = callmeTestAudio(body);
  const operationKey = callmeTestText(body.operationKey);
  if (!operationKey || operationKey.length > 256) {
    throw new CallmeTestError("operationKey မမှန်ပါ။");
  }

  // The creator-entered four-digit accepter is presentation-only. It deliberately
  // has no UserAccount, DriverProfile, wallet, session or real-driver dependency.
  // The server-only worker remains the actual winner of every Fake Order.
  const acceptedName = "";
  const operationHash = callmeTestHash(
    `${callmeTestText(actor.$id)}:CREATE_TEST_ORDER_V1:${operationKey}`
  );
  const eventId = `test-order-${operationHash.slice(0, 24)}`;
  const existing = await callmeTestMaybeGet(
    runtime.databases,
    CALLME_TEST_COLLECTION,
    eventId
  );
  if (existing) {
    return {
      eventId,
      displayId: callmeTestText(existing.displayId),
      acceptedUserId: callmeTestText(existing.acceptedUserId),
      acceptedName: callmeTestText(existing.acceptedName),
      recipientCount: Number(existing.recipientCount || 0),
      acceptAt: Number(existing.acceptAt || 0),
      status: callmeTestText(existing.status || "QUEUED"),
      duplicate: true
    };
  }

  await callmeTestAcquireLock(runtime.databases, eventId);
  const audioFileId = eventId;
  const workerToken = randomBytes(32).toString("base64url");
  const workerTokenHash = callmeTestHash(workerToken);
  const createdAt = callmeTestNow();
  // CALLMETAXI_FAKE_ACCEPT_AFTER_3S_PLUS_1MS_V1
  // Acceptance truth is independent from playback duration. Slower recipients keep
  // hearing their already-started local snapshot after this server truth update.
  const acceptAt = createdAt + 3_001;
  const expiresAt = createdAt + CALLME_TEST_EVENT_TTL_MS;
  let audioUrl = "";
  let eventCreated = false;

  try {
    audioUrl = await callmeTestUploadAudio(runtime, audioFileId, audio);
    const event = {
      kind: "EVENT",
      eventId,
      status: "PREPARING",
      operationHash,
      workerTokenHash,
      creatorAccountId: callmeTestText(actor.$id),
      creatorUserId: callmeTestText(actor.userId),
      creatorName: callmeTestText(actor.name),
      creatorPhone: callmeTestText(actor.phone),
      acceptedAccountId: "",
      acceptedUserId: acceptedId,
      acceptedName,
      acceptedPhone: "",
      displayId: `App-M${suffix}`,
      locationLink: link,
      ...(latitude !== null ? { latitude, longitude } : {}),
      audioFileId,
      audioUrl,
      createdAt,
      acceptAt,
      expiresAt,
      recipientCount: 0,
      recordedAudioDurationMs,
      introAudioDurationMs,
      acceptedAt: 0
    };
    await runtime.databases.createDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: eventId,
      data: event
    });
    eventCreated = true;

    const workerExecutionId = await callmeTestSpawnWorker(
      runtime,
      eventId,
      workerToken
    );
    const delivery = await callmeTestSendGlobal(
      runtime.databases,
      callmeTestPushPayload(event, "TEST_ORDER_NEW_V1")
    );
    await runtime.databases.updateDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: eventId,
      data: {
        status: "PENDING",
        recipientCount: delivery.successCount,
        workerExecutionId
      }
    });
    return {
      eventId,
      displayId: event.displayId,
      acceptedUserId: event.acceptedUserId,
      acceptedName: event.acceptedName,
      recipientCount: delivery.successCount,
      failureCount: delivery.failureCount,
      acceptAt,
      status: "QUEUED",
      duplicate: false
    };
  } catch (error) {
    if (eventCreated) {
      try {
        await runtime.databases.updateDocument({
          databaseId: DATABASE_ID,
          collectionId: CALLME_TEST_COLLECTION,
          documentId: eventId,
          data: {
            status: "FAILED",
            expiresAt: callmeTestNow() + 10 * 60_000
          }
        });
      } catch {}
    }
    try { await callmeTestDeleteAudio(runtime, audioFileId); } catch {}
    try { await callmeTestReleaseLock(runtime.databases, eventId); } catch {}
    throw error;
  }
}

async function callmeTestWorker(runtime, body) {
  if (body.testDisclosure !== CALLME_TEST_DISCLOSURE) {
    throw new CallmeTestError("TEST worker disclosure missing", 403, "TEST_WORKER_DENIED");
  }
  const eventId = callmeTestText(body.eventId);
  const workerToken = callmeTestText(body.workerToken);
  if (!eventId.startsWith("test-order-") || !workerToken) {
    throw new CallmeTestError("TEST worker payload invalid", 403, "TEST_WORKER_DENIED");
  }

  let event = null;
  for (let attempt = 0; attempt < 300; attempt += 1) {
    event = await callmeTestMaybeGet(
      runtime.databases,
      CALLME_TEST_COLLECTION,
      eventId
    );
    if (!event) return { ignored: "event missing" };
    if (callmeTestHash(workerToken) !== callmeTestText(event.workerTokenHash)) {
      throw new CallmeTestError("TEST worker token invalid", 403, "TEST_WORKER_DENIED");
    }
    const status = callmeTestText(event.status);
    if (status === "PENDING") break;
    if (status === "FAILED" || status === "ACCEPTED") {
      return { ignored: status };
    }
    await callmeTestDelay(100);
  }
  if (!event || callmeTestText(event.status) !== "PENDING") {
    throw new CallmeTestError(
      "TEST event did not arm",
      500,
      "TEST_EVENT_NOT_ARMED"
    );
  }

  try {
    await callmeTestDelay(Number(event.acceptAt || 0) - callmeTestNow());
    event = await callmeTestMaybeGet(
      runtime.databases,
      CALLME_TEST_COLLECTION,
      eventId
    );
    if (!event || callmeTestText(event.status) !== "PENDING") {
      return { ignored: "not pending" };
    }
    const delivery = await callmeTestSendGlobal(
      runtime.databases,
      callmeTestPushPayload(event, "TEST_ORDER_ACCEPTED_V1"),
      {
        // Real ORDER_ACCEPTED fanout excludes the taker. The entered four-digit
        // Fake accepter remains presentation-only: if that ID exists, exclude it;
        // if it does not, there is no account dependency or failure.
        excludeUserId: callmeTestText(event.acceptedUserId),
        excludePhone: callmeTestText(event.acceptedPhone)
      }
    );
    const acceptedAt = callmeTestNow();
    await runtime.databases.updateDocument({
      databaseId: DATABASE_ID,
      collectionId: CALLME_TEST_COLLECTION,
      documentId: eventId,
      data: {
        status: "ACCEPTED",
        acceptedAt,
        recipientCount: delivery.successCount,
        expiresAt: acceptedAt + CALLME_TEST_POST_ACCEPT_RETENTION_MS
      }
    });
    await callmeTestReleaseLock(runtime.databases, eventId);

    await callmeTestDelay(CALLME_TEST_POST_ACCEPT_RETENTION_MS);
    try { await callmeTestDeleteAudio(runtime, callmeTestText(event.audioFileId)); } catch {}
    try {
      await runtime.databases.deleteDocument({
        databaseId: DATABASE_ID,
        collectionId: CALLME_TEST_COLLECTION,
        documentId: eventId
      });
    } catch {}
    return {
      eventId,
      status: "ACCEPTED",
      recipientCount: delivery.successCount,
      acceptedAt
    };
  } catch (error) {
    try {
      await runtime.databases.updateDocument({
        databaseId: DATABASE_ID,
        collectionId: CALLME_TEST_COLLECTION,
        documentId: eventId,
        data: {
          status: "FAILED",
          expiresAt: callmeTestNow() + 10 * 60_000
        }
      });
    } catch {}
    try { await callmeTestDeleteAudio(runtime, callmeTestText(event?.audioFileId)); } catch {}
    try { await callmeTestReleaseLock(runtime.databases, eventId); } catch {}
    throw error;
  }
}

async function callmeTestDispatch(runtime) {
  const { req, res, error } = runtime;
  const body = callmeTestBody(req);
  const action = callmeTestText(body.action);
  if (!action.startsWith("CREATE_TEST_ORDER") &&
      !action.startsWith("AUTO_ACCEPT_TEST_ORDER") &&
      !action.startsWith("CLEANUP_TEST_ORDER") &&
      !action.startsWith("HEALTH_TEST_ORDER")) {
    return null;
  }

  try {
    const appwrite = callmeTestRuntime(req);
    if (action === "HEALTH_TEST_ORDER_V1") {
      return res.json({
        ok: true,
        service: "callmetaxi-push-events-v2",
        globalTestOrderV1: true,
        realOrderPresentationV13: true,
        formLocationNormalPresentationV14: true,
        directGoogleMapsLinkV12: true,
        arbitraryAcceptedUserIdV1: true,
        acceptedUserIdMode: "creator-entered-four-digit-presentation-only",
        acceptedUserAccountLookup: false,
        acceptedIdentityBusinessWrites: 0,
        coordinatesOptionalWhenLinkValid: true,
        creatorAllowlist: [...CALLME_TEST_CREATOR_IDS],
        testDisclosure: "internal-routing-only-recipient-presentation-normal",
        acceptedLocationSource: "creator-form-google-maps-link",
        notificationCenterRetentionDays: 7,
        notificationCenterMaxRecords: 50,
        realRideOrderWrites: 0,
        asyncAutoAcceptWorker: true,
        synchronousCreateWaitsForAccept: false,
        fakeAcceptAfterThreeSecondsV1: true,
        fakeRecordedAudioCompletionIndependentV1: true
      }, 200);
    }
    if (action === "CREATE_TEST_ORDER_V1") {
      const result = await callmeTestCreate(appwrite, body);
      return res.json({ ok: true, result }, 200);
    }
    if (action === "AUTO_ACCEPT_TEST_ORDER_V1") {
      const result = await callmeTestWorker(appwrite, body);
      return res.json({ ok: true, result }, 200);
    }
    if (action === "CLEANUP_TEST_ORDER_V1") {
      const actor = await callmeTestActor(appwrite.databases, body);
      return res.json({
        ok: true,
        result: {
          deleted: await callmeTestCleanup(appwrite),
          actorUserId: callmeTestText(actor.userId)
        }
      }, 200);
    }
    throw new CallmeTestError("Unknown TEST action", 404, "TEST_ACTION_UNKNOWN");
  } catch (exception) {
    error?.(exception?.stack || exception?.message || String(exception));
    const status = Number(exception?.status || exception?.code) || 500;
    return res.json({
      ok: false,
      message: exception?.message || "TEST Order failed",
      code: exception?.code || "TEST_ORDER_ERROR"
    }, status >= 400 && status <= 599 ? status : 500);
  }
}
// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_END

const callmeOriginalPushHandler = async ({ req, res, log, error }) => {
  try {
    initializeFirebase();
    await callmeRefreshUserCaches();
    if (req.bodyJson?.healthCheck === true) {
      return res.json({ ok: true, service: "callmetaxi-push-events-v2", version: "V42_PHASE5_PAYLOAD", financeAlerts: true, orderSnapshotPayload: true, targetedRecipientReads: true, supportSystemTargetOnly: true, customChatSoundTypePayload: true, orderLifecycleV1: true, smartDispatchSd1: true, dispatchLocationFreshnessV1: true, smartDispatchOfferVisibilityV2: true, smartDispatchConcurrentFanoutV1: true, smartDispatchDbTruthNoTokenV1: true, smartDispatchSuperAdminEligibleV1: true, customerRoleMingalarParityV1: true, customerGlobalStaffFirst30sV1: true, customerDistanceSequentialD1D4GlobalV1: true, driverDistanceSequentialD1D4GlobalV1: true, distanceExclusiveOfferMs: SD1_DISTANCE_OFFER_MS, lowBalanceOrderAudioFanoutV1: true, smartDispatchBalanceFilter: false, fakeOrderBalanceFilter: false, recipientSessionFenceV1: true, supportReadReceiptV1: true, supportSharedStaffReplyV1: true, scheduledReminderDedicatedOnlyV1: true, fakeNotificationParityV1: true, fakeExactSampleDetailV1: true, fakeAcceptAfterThreeSecondsV1: true, fakeRecordedAudioCompletionIndependentV1: true, cancelledIceNormalV1: true, customerContactingCreatorOnlyV1: true, finalFreezeConsumptionV1: true, smartCandidateCacheMs: USER_CACHE_MS, pushStateRetentionOwnedByV39ScheduleV1: true, resolvedDispatchCleanupV1: true, distanceIdPrefixV2: "Dis" });
    }

    const eventName = text(req.headers["x-appwrite-event"]);
    if (!eventName) return res.json({ ok: true, ignored: "not an event" });
    const document = typeof req.bodyJson === "object" && req.bodyJson ? req.bodyJson : {};
    const databases = appwrite(req);
    let delivery = null;
    let resourceType = "";
    let cleanupResolvedDispatch = false;

    if (
      eventName.includes(".collections.AnnouncementV1.documents.") ||
      eventName.includes(".tables.AnnouncementV1.rows.")
    ) {
      resourceType = "AnnouncementV1";
      delivery = announcementAlert(document, await loadUsers(databases));
    } else if (
      eventName.includes(".collections.RideOrder.documents.") ||
      eventName.includes(".tables.RideOrder.rows.")
    ) {
      resourceType = "RideOrder";
      const status = text(document.status).toLowerCase();
      const frozen = document.iceOrder === true || ["frozen", "ice", "iced"].includes(status);
      const isCreate = eventName.endsWith(".create");

      if(Number(document.dispatchRevision||0)===1 && document.customerPortalOrder===true &&
         text(document.dispatchType).toUpperCase()==="GLOBAL" && text(document.dispatchWave).toUpperCase()==="GLOBAL_READY" &&
         document.dispatchHasClaim!==true && (!status || ["pending","available","active","new"].includes(status))){
        const users=await loadSmartDispatchCandidates(databases);
        const eventId=text(req.headers["x-appwrite-execution-id"]||ID.unique());
        // Offers are durable; GLOBAL marks completed fanout only after success.
        // A failed execution can resume GLOBAL_READY without a permanent claim lock.
        const latest=await databases.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:text(document.$id)});
        if(text(latest.dispatchWave).toUpperCase()==="GLOBAL")return res.json({ok:true,customerGlobalReady:true,duplicateReleaseSuppressed:true});
        const result=await sd1RunCreate(databases,latest,users,eventId,log,true);
        return res.json({ok:true,customerGlobalReady:true,...(result||{})});
      }
      if(Number(document.dispatchRevision||0)===1 && document.dispatchHasClaim===true &&
         (!status || ["pending","available","active","new"].includes(status))){
        await sd1PublishClaim(databases,text(document.$id),log);
        return res.json({ok:true,smartDispatchClaimPublish:true});
      }
      if(Number(document.dispatchRevision||0)===1 && text(document.dispatchType).toUpperCase()==="DISTANCE" &&
         (isCreate||eventName.endsWith(".update")) && (!status||["pending","available","active","new"].includes(status))){
        const eventId=text(req.headers["x-appwrite-execution-id"]||ID.unique());
        const result=await sd1DistanceStep(databases,document,eventId,log);
        return res.json({ok:true,smartDispatch:true,...result});
      }
      if(isCreate && Number(document.dispatchRevision||0)===1 &&
         (!status || ["pending","available","active","new"].includes(status))){
        const users=await loadSmartDispatchCandidates(databases);
        const eventId=text(req.headers["x-appwrite-execution-id"]||ID.unique());
        const result=await sd1RunCreate(databases,document,users,eventId,log);
        return res.json({ok:true,smartDispatch:true,...(result||{})});
      }

      let users;
      if (isCreate && (!status || ["pending", "available", "active", "new"].includes(status))) {
        users = await loadOrderReceivers(databases);
      } else if (["accepted", "assigned"].includes(status)) {
        cleanupResolvedDispatch = Number(document.dispatchRevision || 0) === 1;
        // CALLMETAXI_ACCEPT_NOTICE_AUTHORITY_RELIABILITY_V1
        // RideOrder accepted event gives an unpublished frozen claim one extra
        // repair attempt; existing normal accepted push fanout continues below.
        if(Number(document.dispatchRevision||0)===1 && document.dispatchHasClaim===true){
          await sd1PublishClaim(databases,text(document.$id),log);
        }
        if(Number(document.dispatchRevision||0)===1 &&
           text(document.dispatchType).toUpperCase()==="DISTANCE"){
          const p=await databases.listDocuments({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,
            queries:[Query.equal("orderId",text(document.$id)),Query.limit(500)]});
          const ids=new Set((p.documents||[]).map(x=>text(x.userId)));
          users=(await loadUsers(databases)).filter(u=>ids.has(u.userId));
        } else {
          users = await loadUsers(databases);
        }
      } else if (frozen || ["cancelled", "canceled", "deleted"].includes(status)) {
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
      delivery = orderAlert(document, eventName, users);
    } else if (
      eventName.includes(".collections.RegistrationRequest.documents.") ||
      eventName.includes(".tables.RegistrationRequest.rows.")
    ) {
      resourceType = "RegistrationRequest";
      const status = text(document.status).toLowerCase();
      const users = ["pending", "customer_created"].includes(status)
        ? await loadStaffUsers(databases)
        : await loadDirectUsers(databases, { phones: [text(document.phone)], userIds: [text(document.userId)] });
      delivery = registrationAlert(document, users);
    } else if (
      eventName.includes(".collections.ChatMessage.documents.") ||
      eventName.includes(".tables.ChatMessage.rows.")
    ) {
      resourceType = "ChatMessage";
      const users = await usersForChat(document, databases, log);
      delivery = await chatAlert(document, users, databases, log);
    } else if (
      eventName.includes(".collections.WalletHistory.documents.") ||
      eventName.includes(".tables.WalletHistory.rows.")
    ) {
      resourceType = "WalletHistory";
      const users = await loadDirectUsers(databases, {
        phones: [text(document.phone)],
        userIds: [text(document.userId)]
      });
      delivery = walletAlert(document, users);
    } else if (
      eventName.includes(".collections.AppUpdateSettings.documents.") ||
      eventName.includes(".tables.AppUpdateSettings.rows.")
    ) {
      resourceType = "AppUpdateSettings";
      delivery = updateAlert(document, await loadUsers(databases));
    }

    if (!delivery) return res.json({ ok: true, ignored: eventName });
    const claimed = await claimState(
      databases,
      resourceType,
      delivery.resourceId,
      delivery.fingerprint
    );
    if (!claimed) {
      if (cleanupResolvedDispatch) {
        await finalFreezeCleanupResolvedDispatch(databases, text(document.$id), log);
      }
      return res.json({ ok: true, duplicate: true });
    }

    const eventId = text(req.headers["x-appwrite-execution-id"] || ID.unique());
    const result = await sendPush(databases, delivery.targets, delivery.alert, eventId, log);
    if (cleanupResolvedDispatch) {
      // Offer membership is consumed first for the accepted/cancelled fanout;
      // only then are resolved dispatch rows pruned.
      await finalFreezeCleanupResolvedDispatch(databases, text(document.$id), log);
    }
    log(`${delivery.alert.action}: ${result.success} sent, ${result.failed} failed`);
    return res.json({ ok: true, ...result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    return res.json({ ok: false, message: "Push event failed" }, 500);
  }
};


// CALLMETAXI_GLOBAL_TEST_ORDER_PUSH_WRAPPER_V1_BEGIN
export const notificationParityTestHooks = Object.freeze({
  orderAlert,
  callmeTestPushPayload,
  callmeTestRecipientAudience
});

export default async (runtime) => {
  const handled = await callmeTestDispatch(runtime);
  if (handled !== null) return handled;
  return callmeOriginalPushHandler(runtime);
};
// CALLMETAXI_GLOBAL_TEST_ORDER_PUSH_WRAPPER_V1_END
