import crypto from "node:crypto";
import { getApps, initializeApp, cert } from "firebase-admin/app";
import { getMessaging } from "firebase-admin/messaging";
import { Client, Databases, ID, Query } from "node-appwrite";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "mingalarpartaxi";
const USERS = "UserAccount";
const PUSH_STATE = "PushDeliveryState";
const ORDERS = "RideOrder";
const ACTIVE_LOCATIONS = "ActiveDriverLocation";
const DISPATCH_OFFERS = "DispatchOffer";
const DISPATCH_CLAIMS = "DispatchClaim";
const USER_CACHE_MS = 60_000;
const ORDER_PARTICIPANT_CACHE_MS = 5 * 60_000;
const ROLE_CREATOR_STAFF_EXCLUSIVE_MS = 30_000;
let cachedUsers = [];
let cachedUsersAt = 0;
let cachedOrderReceivers = [];
let cachedOrderReceiversAt = 0;
let cachedStaffUsers = [];
let cachedStaffUsersAt = 0;
let cachedAdminUsers = [];
let cachedAdminUsersAt = 0;
const orderParticipantCache = new Map();

function initializeFirebase() {
  if (getApps().length > 0) return;
  const encoded = process.env.FIREBASE_SERVICE_ACCOUNT_B64 || "";
  if (!encoded) throw new Error("FIREBASE_SERVICE_ACCOUNT_B64 is missing");
  const serviceAccount = JSON.parse(Buffer.from(encoded, "base64").toString("utf8"));
  initializeApp({ credential: cert(serviceAccount) });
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
const normalizedRole = (value) => {
  let role=text(value).trim().toLowerCase().replace(/[\s_-]/g,"");
  if(role.endsWith("role"))role=role.slice(0,-4);
  return role;
};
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
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    queries: [
      // Read the bounded account directory and normalize roles in-process so
      // production spellings such as DriverRole/AdminRole/MonitorRole are not
      // silently excluded by an exact database equality list.
      // Wallet is intentionally not selected or filtered here. Low-balance
      // accounts must still receive the incoming-order notification/audio;
      // V39 enforces the fresh 3,000 Ks minimum when Create/Accept/Start runs.
      Query.select(["userId", "phone", "role", "fcmToken", "bannedUntil", "vehicleClass"]),
      Query.limit(5000)
    ]
  });
  return (result.documents || [])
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
}

// MINGALARPAR_ROLE_CREATOR_STAFF_FIRST_GLOBAL_V2
async function loadRolePriorityStaffCandidates(databases) {
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    // Read all accounts and normalize role in-process. Do not bind priority to
    // a case/spelling list, online presence, wallet state, or FCM token state.
    queries: [
      Query.select(["userId", "phone", "role", "fcmToken", "vehicleClass"]),
      Query.limit(5000)
    ]
  });
  return (result.documents || [])
    .map((document) => ({
      documentId: document.$id,
      userId: text(document.userId).trim(),
      phone: text(document.phone).trim(),
      role: text(document.role),
      token: text(document.fcmToken).trim(),
      vehicleClass: text(document.vehicleClass).trim().toUpperCase()
    }))
    .filter((user) => user.userId.length > 0 && isStaff(user.role));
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
  const normalizedPhones = [...new Set(phones.map(text).map((value) => value.trim()).filter(Boolean))];
  const normalizedIds = [...new Set(userIds.map(text).map((value) => value.trim()).filter(Boolean))];
  const result = [];
  if (normalizedPhones.length > 0) {
    const response = await databases.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: USERS,
      queries: [
        Query.equal("phone", normalizedPhones),
        userFields(),
        Query.limit(Math.max(1, normalizedPhones.length))
      ]
    });
    result.push(...mappedUsers(response.documents));
  }
  if (normalizedIds.length > 0) {
    const response = await databases.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: USERS,
      queries: [
        Query.equal("userId", normalizedIds),
        userFields(),
        Query.limit(Math.max(1, normalizedIds.length))
      ]
    });
    result.push(...mappedUsers(response.documents));
  }
  return uniqueTargets(result);
}

async function mergeUsers(...sources) {
  const all = [];
  for (const source of sources) all.push(...await source);
  return uniqueTargets(all);
}


async function loadOrderParticipants(databases, orderId, fresh = false) {
  const now = Date.now();
  const cached = orderParticipantCache.get(orderId);
  if (!fresh && cached && now - cached.loadedAt < ORDER_PARTICIPANT_CACHE_MS) return cached;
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
    status: text(order.status).trim().toLowerCase(),
    frozen: order.iceOrder === true,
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

function uniqueTargets(users) {
  const byToken = new Map();
  for (const user of users) byToken.set(user.token, user);
  return [...byToken.values()];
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
  }
  for (const user of invalidUsers) {
    if (!user.documentId) continue;
    try {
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
  return invalidUsers;
}

// MINGALARPAR_V140_TRIP_SOUND_ASSIGNED_DRIVER_ONLY
function mp140TripSoundType(alert, recipient) {
  const type = text(alert.chatMessageType).trim().toLowerCase();
  if (type !== "trip_departed" && type !== "trip_completed") return text(alert.chatMessageType);
  const id = text(recipient?.userId).trim(), assigned = text(alert.acceptedId).trim();
  const phone = text(recipient?.phone).trim(), assignedPhone = text(alert.acceptedPhone).trim();
  const isDriver = id && assigned ? id === assigned : Boolean(phone && assignedPhone && phone === assignedPhone);
  return isDriver ? type : `${type}_notice_v140`;
}
async function sendPush(databases, users, alert, eventId, log) {
  const targets = uniqueTargets(users);
  if (targets.length === 0) {
    log(`No FCM target for ${alert.action}`);
    return { success: 0, failed: 0, invalidUserIds: [] };
  }

  let success = 0;
  let failed = 0;
  const invalidUserIds = [];
  const failures = [];
  // Only these two trip statuses require recipient-specific sound metadata.
  // All other alert payloads and 500-token batching remain exactly as deployed.
  const tripLifecycle = ["trip_departed", "trip_completed"]
    .includes(text(alert.chatMessageType).trim().toLowerCase());
  const isAnnouncement = alert.action === "ANNOUNCEMENT";
  const batchSize = tripLifecycle || isAnnouncement ? 1 : 500;
  for (let offset = 0; offset < targets.length; offset += batchSize) {
    const batch = targets.slice(offset, offset + batchSize);
    const result = await getMessaging().sendEachForMulticast({
      tokens: batch.map((target) => target.token),
      // CALLMETAXI_DATA_ONLY_PUSH_V9 — Android service owns sound/banner/overlay.
      data: {
        action: alert.action,
        eventId,
        eventType: alert.eventType || "EVENT",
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
        orderAudioUrl: alert.orderAudioUrl || "",
        orderStatus: alert.orderStatus || "",
        orderFrozen: alert.orderFrozen || "",
        // MINGALARPAR_FCM_DISPATCH_FIELDS_V1
        ...(alert.action === "SYNC_ORDER" && text(alert.dispatchRevision) === "1" ? Object.fromEntries(["dispatchRevision", "dispatchType", "dispatchWave", "requestedVehicleClass", "offerAcceptNotBefore", "offerRevealNotBefore", "offerVip", "orderAlertExpiresAt", "orderAlertRevision", "orderIsScheduled", "orderScheduledAt", "orderIsLocked"].filter(k => alert[k] != null).map(k => [k,text(alert[k])])) : {}),
        channelId: alert.channelId,
        chatCategory: alert.chatCategory || "",
        chatChannelId: alert.chatChannelId || "",
        ...(tripLifecycle ? {
          chatMessageType: mp140TripSoundType(alert, batch[0]),
          chatMessageId: text(alert.chatMessageId),
          chatRecipientPhone: text(batch[0].phone)
        } : {}),
        ...(isAnnouncement ? {
          recipientPhone: text(batch[0].phone), recipientUserId: text(batch[0].userId),
          ...Object.fromEntries(["announcementId","broadcastRevision","broadcastSequence","announcementStatus","deletedAt"].map(key => [key, text(alert[key])]))
        } : {}),
        title: alert.title,
        body: alert.body
      },
      android: {
        priority: "high",
        ttl: alert.ttlMs || 300000
      }
    });
    success += result.successCount;
    failed += result.failureCount;
    // MINGALARPAR_PUSH_TRACE_V1: remember who did not get it and why (for the dispatch log line).
    result.responses.forEach((response, index) => {
      if (!response?.success) failures.push(`${text(batch[index]?.userId) || "?"}:${text(response?.error?.code).replace("messaging/", "") || "error"}`);
    });
    const invalidUsers = await clearInvalidTokens(databases, batch, result.responses, log);
    for (const user of invalidUsers) {
      const userId = text(user.userId).trim();
      if (userId) invalidUserIds.push(userId);
    }
  }
  return { success, failed, invalidUserIds: [...new Set(invalidUserIds)], failures };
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
async function sd1AcceptedAppIds(db){
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ORDERS,
    queries:[Query.equal("status",["accepted","in_progress"]),Query.equal("isManualTrip",false),
      Query.select(["acceptedById"]),Query.limit(5000)]});
  return new Set((p.documents||[]).map(x=>sd1Norm(x.acceptedById)).filter(Boolean));
}
// MINGALARPAR_PRESENCE_SERVER_CLOCK_V1
// Freshness uses Appwrite's own $updatedAt (server clock), never the phone's
// lastUpdated: phones that are minutes ahead/behind were silently skipped.
const SD1_PRESENCE_FRESH_MS=150000;
async function sd1FreshLocations(db){
  const now=Date.now(),cutoff=now-SD1_PRESENCE_FRESH_MS;
  const p=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ACTIVE_LOCATIONS,
    queries:[Query.greaterThan("$updatedAt",new Date(cutoff).toISOString()),Query.limit(5000)]});
  const m=new Map();
  for(const r of p.documents||[]){
    const ph=sd1Norm(r.phone),lat=Number(r.lat),lng=Number(r.lng),seen=Date.parse(text(r.$updatedAt));
    const role=text(r.role).trim().toLowerCase();
    if(ph&&role!=="offline"&&Number.isFinite(lat)&&Number.isFinite(lng)&&
       Number.isFinite(seen)&&seen>=cutoff){
      const prev=m.get(ph);
      if(!prev||seen>prev.lastUpdated)m.set(ph,{lat,lng,lastUpdated:seen});
    }
  }
  return m;
}
async function sd1CreateOffer(db,order,user,wave,distanceMeters,waveOfferedAt){
  const orderId=sd1Norm(order.$id),userId=sd1Norm(user.userId);
  if(!orderId||!userId)return null;
  const id=sd1OfferId(orderId,userId);
  const offeredAt=Math.max(0,Number(waveOfferedAt||Date.now()));
  const audio=Math.max(0,Number(order.audioDurationMs||0));
  // MINGALARPAR_CALLME_GLOBAL_ACCEPT_GATE_V1_1
  // Every recipient follows the same full-audio + 3-second gate. VIP bypasses
  // are intentionally absent, so the server deadline is globally consistent.
  const acceptNotBefore=offeredAt+audio+3000;
  const revealNotBefore=acceptNotBefore;
  try{
    return await db.createDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_OFFERS,documentId:id,
      data:{orderId,userId,phone:sd1Norm(user.phone),wave,
        distanceMeters:Math.max(0,Math.round(Number(distanceMeters||0))),
        isVip:false,offeredAt,audioDurationMs:audio,
        acceptNotBefore,revealNotBefore,status:"OFFERED"}});
  }catch(e){if(Number(e?.code)===409)return sd1MaybeGet(db,DISPATCH_OFFERS,id);throw e;}
}
// MINGALARPAR_CUSTOMER_EV_FIELDER_COMBINED_V2
function sd1CustomerVehicleRequirement(value){
  const raw=text(value||"EV_FIELDER").trim().toUpperCase().replace(/[\s/+-]+/g,"_");
  if(["EV","FIELDER","EV_FIELDER","EVFIELDER"].includes(raw))return "EV_FIELDER";
  if(raw==="OTHERS")return "OTHERS";
  return raw;
}
function sd1VehicleEligible(order, vehicleClass) {
  const rawRequired=text(order.requestedVehicleClass||"FIELDER").trim().toUpperCase();
  const actual=text(vehicleClass).trim().toUpperCase();
  if(order.customerPortalOrder===true){
    const required=sd1CustomerVehicleRequirement(rawRequired);
    if(required==="EV_FIELDER")return ["EV","FIELDER"].includes(actual);
    if(required==="OTHERS")return ["EV","FIELDER","OTHERS"].includes(actual);
    return false;
  }
  return rawRequired!=="EV"||actual==="EV";
}
const SD1_FANOUT_CONCURRENCY=48;
async function sd1SendWave(db,order,candidates,wave,distances,eventId,log,bypassVehicleClass=false){
  const excluded=new Set(Array.isArray(order.excludedDriverIds)?order.excludedDriverIds.map(sd1Norm):[]);
  const creatorPhone=sd1Norm(order.createdBy),creatorId=sd1Norm(order.creatorId);
  // MINGALARPAR_VEHICLE_CLASS_DISPATCH_V1
  const eligible=candidates.filter(user=>
    canReceiveOrder(user.role)&&user.phone!==creatorPhone&&user.userId!==creatorId&&
    !excluded.has(user.userId)&&!excluded.has(user.phone)&&
    (bypassVehicleClass||sd1VehicleEligible(order,user.vehicleClass))
  );
  const waveOfferedAt=Date.now();
  const materialized=[];
  for(let offset=0;offset<eligible.length;offset+=SD1_FANOUT_CONCURRENCY){
    const batch=eligible.slice(offset,offset+SD1_FANOUT_CONCURRENCY);
    const rows=await Promise.all(batch.map(async user=>{
      const offer=await sd1CreateOffer(
        db,order,user,wave,distances?.get(user.userId)||0,waveOfferedAt
      );
      return offer?{user,offer}:null;
    }));
    materialized.push(...rows.filter(Boolean));
  }

  const offeredTimes=materialized
    .map(row=>Number(row.offer?.offeredAt||0))
    .filter(value=>Number.isFinite(value)&&value>0);
  const effectiveOfferedAt=offeredTimes.length>0?Math.min(...offeredTimes):waveOfferedAt;

  // DispatchOffer documents are authoritative. FCM is transport only. Set the
  // STAFF-window start before any device can press Decline, preventing an early
  // GLOBAL_READY update from being overwritten by this create execution.
  const dispatchState={dispatchWave:wave};
  if(wave==="STAFF")dispatchState.dispatchStartedAt=effectiveOfferedAt;
  // MINGALARPAR_RELEASE_ALERT_WINDOW_V1: drivers reached after the STAFF window (or a
  // later distance wave) get the full 120 s foreground popup/sound window from now.
  else if(materialized.length>0)dispatchState.alertExpiresAt=Math.max(Number(order.alertExpiresAt||0),Date.now()+120000);
  if (!(order.customerPortalOrder === true && wave === "STAFF")) {
    await db.updateDocument({
      databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id,data:dispatchState
    });
  }

  let success=0,failed=0,pushTrace=[];
  // MINGALARPAR_DISPATCH_VIP_USERS_DISABLED_V1
  // One ordinary notification group only. No database VIP lookup, priority,
  // timing bypass, payload marker, or separate fanout remains.
  const group=materialized.filter(row=>row.user.token);
  if(group.length>0){
    const sample=group[0].offer;
    const alert={
      action:"SYNC_ORDER",eventType:"CREATE",orderId:sd1Norm(order.$id),
      displayOrderId:canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId),
      orderSnapshot:"1",
      // MINGALARPAR_PUSH_ALERT_WINDOW_PER_SEND_V1: every receiver gets a full 120 s from the moment
      // its push is sent (later waves used to arrive with little time left; skewed phones dropped them).
      orderAlertExpiresAt:text(Math.max(Number(order.alertExpiresAt||0),Date.now()+120000)),
      orderAlertRevision:text(order.alertRevision||1),
      orderIsScheduled:order.isScheduled===true?"1":"0",orderScheduledAt:text(order.scheduledAt||0),
      orderIsLocked:"0",orderCreatorId:creatorId,
      orderIsDong:order.isDongOrder===true?"1":"0",orderDongPrice:text(order.dongPrice||0),
      orderAudioUrl:text(order.audioBase64),orderStatus:text(order.status||"pending"),orderFrozen:"0",
      dispatchRevision:"1",dispatchType:text(order.dispatchType),dispatchWave:wave,requestedVehicleClass:text(order.requestedVehicleClass||"FIELDER"),
      offerAcceptNotBefore:text(sample.acceptNotBefore),offerRevealNotBefore:text(sample.revealNotBefore),
      offerVip:"0",
      title:"Mingalar Par Taxi Order အသစ်",
      body:`${canonicalOrderDisplay(order,order.orderDisplayIdV2||order.visibleOrderId)} • ${text(order.pickupAddress)} → ${text(order.dropoffAddress)}`,
      channelId:"new_order_alerts_v2",sound:"noti_sound",tag:`order:${order.$id}`,ttlMs:300000
    };
    const r=await sendPush(db,group.map(row=>row.user),alert,eventId,log);
    success+=r.success;failed+=r.failed;
    pushTrace=r.failures||[];
  }

  // MINGALARPAR_PUSH_TRACE_V1: one line per wave, readable in the execution log.
  try{
    const noToken=materialized.filter(row=>!text(row.user.token).trim()).map(row=>sd1Norm(row.user.userId));
    log(`DISPATCH_TRACE order=${sd1Norm(order.$id)} display=${text(order.orderDisplayIdV2||order.visibleOrderId)} wave=${wave} offers=${materialized.length} pushed=${success} failed=${failed} offeredTo=${materialized.map(row=>sd1Norm(row.user.userId)).join(",")} noToken=${noToken.join(",")} failedUsers=${pushTrace.join(",")}`);
  }catch(_){}

  // Role-priority STAFF membership is independent of online presence and FCM
  // token state. Invalid/missing token is transport-only and never removes the
  // durable offer from the configured role window (30 seconds by default).
  return {
    success,
    failed,
    offers:materialized.length,
    offeredAt:effectiveOfferedAt,
    noTokenOffers:materialized.filter(row=>!text(row.user.token).trim()).length
  };
}
async function sd1PublishClaim(db,orderId,log){
  const claim=await sd1MaybeGet(db,DISPATCH_CLAIMS,sd1ClaimId(orderId));
  if(!claim||claim.published===true)return false;
  const wait=Math.max(0,Number(claim.revealAt||0)-Date.now());
  if(wait>0)await sd1Sleep(Math.min(wait,30000));
  const order=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId});
  if(!["","pending","available","active","new"].includes(text(order.status).toLowerCase()))return false;
  await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,data:{
    status:"accepted",acceptedBy:text(claim.winnerPhone),acceptedById:text(claim.winnerUserId),
    acceptedByName:text(claim.winnerName),carNo:text(claim.carNo)}});
  await db.updateDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_CLAIMS,documentId:claim.$id,data:{published:true}});
  log(`Smart claim published ${orderId}`);return true;
}
// MINGALARPAR_ROLE_CREATOR_STAFF_FIRST_GLOBAL_V2
async function sd1RolePriorityStaffOfferIds(db,orderId){
  const page=await db.listDocuments({
    databaseId:DATABASE_ID,
    collectionId:DISPATCH_OFFERS,
    queries:[Query.equal("orderId",[sd1Norm(orderId)]),Query.limit(500)]
  });
  return new Set((page.documents||[])
    .filter(row=>text(row.wave).trim().toUpperCase()==="STAFF")
    .map(row=>sd1Norm(row.userId))
    .filter(Boolean));
}

// One durable synthetic offer arbitrates any-decline and timeout release paths.
async function sd1ClaimRolePriorityGlobalRelease(db,orderId){
  const id="sdr_"+crypto.createHash("sha256").update(`role-global-release:${orderId}`).digest("hex").slice(0,30);
  try{
    await db.createDocument({
      databaseId:DATABASE_ID,
      collectionId:DISPATCH_OFFERS,
      documentId:id,
      data:{
        orderId:sd1Norm(orderId),userId:"__GLOBAL_RELEASE__",phone:"",
        wave:"RELEASE",distanceMeters:0,isVip:false,offeredAt:Date.now(),
        audioDurationMs:0,acceptNotBefore:0,revealNotBefore:0,status:"CLAIMED"
      }
    });
    return true;
  }catch(e){
    if(Number(e?.code)===409)return false;
    throw e;
  }
}

// MINGALARPAR_ORDER_RELAY_SETTINGS_RUNTIME_V1
const MP_RELAY_COUNTERS="SystemCounters";
const MP_DISTANCE_RELAY_DOC="mp-order-relay-distance-v1";
const MP_GLOBAL_RELAY_DOC="mp-order-relay-global-v1";
async function mpOrderRelayRuntimeSettings(db){
  let distanceRelaySeconds=15,globalRelaySeconds=30;
  try{
    const row=await db.getDocument({databaseId:DATABASE_ID,collectionId:MP_RELAY_COUNTERS,documentId:MP_DISTANCE_RELAY_DOC});
    const v=Math.trunc(Number(row?.count));if(Number.isFinite(v))distanceRelaySeconds=Math.max(1,Math.min(30,v));
  }catch(_){distanceRelaySeconds=15;}
  try{
    const row=await db.getDocument({databaseId:DATABASE_ID,collectionId:MP_RELAY_COUNTERS,documentId:MP_GLOBAL_RELAY_DOC});
    const v=Math.trunc(Number(row?.count));if(Number.isFinite(v))globalRelaySeconds=Math.max(1,Math.min(120,v));
  }catch(_){globalRelaySeconds=30;}
  return {distanceRelaySeconds,globalRelaySeconds};
}
async function mpDistanceWaveDelayMs(db){
  const relaySettings=await mpOrderRelayRuntimeSettings(db);
  return relaySettings.distanceRelaySeconds*1000;
}
async function mpGlobalStaffWaitMs(db){
  const relaySettings=await mpOrderRelayRuntimeSettings(db);
  return relaySettings.globalRelaySeconds*1000;
}

// Customer continuation always reads current database truth. Acceptance, a
// pending claim, freezing and cancellation all close dispatch immediately.
function sd1CustomerOrderOpen(order){
  return !!order && ["","pending","available","active","new"].includes(text(order.status).toLowerCase()) &&
    order.iceOrder!==true && order.dispatchHasClaim!==true &&
    !text(order.acceptedById).trim() && !text(order.acceptedBy).trim() && !text(order.acceptedByPublicId).trim() && !text(order.acceptedByName).trim();
}
async function sd1CustomerContinuationOpen(db,order){
  const latest=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id});
  return sd1CustomerOrderOpen(latest) && !(await sd1MaybeGet(db,DISPATCH_CLAIMS,sd1ClaimId(order.$id)));
}
// Same order write/read conflict boundary as V39 acceptance and staff decline.
// No release can commit against a simultaneously accepted/cancelled order.
async function sd1ReleaseCustomerTimeout(db,orderId){
  const tx=await db.createTransaction({ttl:30});
  const transactionId=text(tx?.$id);
  if(!transactionId)throw new Error("Customer dispatch transaction unavailable");
  let committed=false;
  try{
    const latest=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,transactionId});
    let claim=null;
    try{claim=await db.getDocument({databaseId:DATABASE_ID,collectionId:DISPATCH_CLAIMS,documentId:sd1ClaimId(orderId),transactionId});}
    catch(e){if(Number(e?.code)!==404)throw e;}
    if(!sd1CustomerOrderOpen(latest) || claim || latest.customerPortalOrder!==true || text(latest.dispatchWave).toUpperCase()!=="STAFF")return null;
    const releasedAt=Date.now();
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:orderId,
      data:{dispatchWave:"GLOBAL_READY",dispatchStartedAt:releasedAt},transactionId});
    const result=await db.updateTransaction({transactionId,commit:true});
    if(text(result?.status).toLowerCase()!=="committed")throw new Error("Customer dispatch commit not confirmed");
    committed=true;
    return {...latest,dispatchWave:"GLOBAL_READY",dispatchStartedAt:releasedAt};
  }finally{if(!committed)await db.updateTransaction({transactionId,rollback:true});}
}


function sd1GlobalActiveCandidates(users, freshLocations, acceptedAppIds=new Set()){
  return users.filter(user=>canReceiveOrder(user.role)&&
    freshLocations.has(sd1Norm(user.phone))&&!acceptedAppIds.has(sd1Norm(user.userId)));
}

// MINGALARPAR_GLOBAL_STAFF_CREATED_ONLY_V1
async function sd1RunCreate(db,order,users,eventId,log,skipRoleStaffGate=false,preExcludedUserIds=new Set()){
  const type=text(order.dispatchType).toUpperCase();
  if(Number(order.dispatchRevision||0)!==1||!["GLOBAL","DISTANCE"].includes(type))return null;
  if(order.customerPortalOrder===true && !(await sd1CustomerContinuationOpen(db,order)))return {success:0,failed:0,offers:0,dispatchClosed:true};
  const acceptedAppIds=await sd1AcceptedAppIds(db);
  const all=users.filter(u=>canReceiveOrder(u.role)&&!preExcludedUserIds.has(sd1Norm(u.userId))&&!acceptedAppIds.has(sd1Norm(u.userId)));
  // GLOBAL driver delivery is restricted to fresh active presence. STAFF review
  // keeps its separate role-priority audience and is intentionally unchanged.
  const freshGlobalLocations=type==="GLOBAL"?await sd1FreshLocations(db):new Map();
  const globalActive=type==="GLOBAL"?sd1GlobalActiveCandidates(all,freshGlobalLocations,acceptedAppIds):all;
  const sent=new Set(),total={success:0,failed:0,offers:0};
  const send=async(list,wave,dist=new Map(),bypassVehicleClass=false)=>{
    if(order.customerPortalOrder===true && !(await sd1CustomerContinuationOpen(db,order)))return {success:0,failed:0,offers:0,dispatchClosed:true};
    const fresh=list.filter(u=>!sent.has(u.userId));
    fresh.forEach(u=>sent.add(u.userId));
    // VIP users are disabled. Wave timing alone controls who receives it.
    const result=await sd1SendWave(db,order,fresh,wave,dist,eventId,log,bypassVehicleClass);
    total.success+=result.success;total.failed+=result.failed;total.offers+=Number(result.offers||0);
    return result;
  };

  // MINGALARPAR_CUSTOMER_ALL_DISPATCH_STAFFFIRST_30S_V1
  // Every Customer booking starts with the same fixed Staff-exclusive window.
  // Release retains the original dispatch type: GLOBAL fans out once and
  // DISTANCE continues through the existing center-based D1->D7 relay below.
  if (order.customerPortalOrder===true && type==="GLOBAL" && !skipRoleStaffGate) {
    const freshOrder=await db.getDocument({
      databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id
    });
    if(
      !["","pending","available","active","new"].includes(text(freshOrder.status).toLowerCase()) ||
      freshOrder.dispatchHasClaim===true ||
      !["","STAFF"].includes(text(freshOrder.dispatchWave).trim().toUpperCase())
    ) return total;

    // loadRolePriorityStaffCandidates() is the canonical SuperAdmin/Admin/Monitor
    // audience and includes database-truth accounts even when FCM is unavailable.
    const staff=await loadRolePriorityStaffCandidates(db);
    const staffResult=await send(staff,"STAFF",new Map(),true);
    const gateStartedAt=Math.max(0,Number(freshOrder.dispatchStartedAt||staffResult.offeredAt||Date.now()));
    const globalRelayDelayMs=ROLE_CREATOR_STAFF_EXCLUSIVE_MS;
    const wait=Math.max(0,gateStartedAt+globalRelayDelayMs-Date.now());
    if(wait>0)await sd1Sleep(wait);

    const released=await sd1ReleaseCustomerTimeout(db,order.$id);
    const timeoutReleased=!!released;
    let timeoutFanout=null;
    if(released && await sd1ClaimRolePriorityGlobalRelease(db,order.$id)){
      const staffOfferIds=await sd1RolePriorityStaffOfferIds(db,order.$id);
      const releaseUsers=await loadSmartDispatchCandidates(db);
      timeoutFanout=await sd1RunCreate(db,released,releaseUsers,`${eventId}:customer-timeout`,log,true,staffOfferIds);
    }

    return {
      ...total,
      customerStaffFirst:true,
      rejectOnly:false,
      automaticGlobal:true,
      staffRequired:Number(staffResult.offers||0),
      staffExclusiveMs:globalRelayDelayMs,
      includesOfflineNoToken:true,
      timeoutReleased,
      timeoutFanout
    };
  }

  if(type==="GLOBAL"){
    // ONLY staff-created orders (immutable isAdminOrder) receive role priority.
    if(order.isAdminOrder===true && !skipRoleStaffGate){
      const creatorPhone=sd1Norm(order.createdBy),creatorId=sd1Norm(order.creatorId);
      const staff=(await loadRolePriorityStaffCandidates(db)).filter(user=>
        user.phone!==creatorPhone&&user.userId!==creatorId
      );
      // MINGALARPAR_STAFF_GLOBAL_NEVER_EARLY_FALLBACK_V1
      // Always enter the STAFF window, even when role data is temporarily
      // missing or this creator is the only Staff account. This removes the old
      // direct-Global fallback that could expose the order after the ordinary
      // three-second Call Me accept timer. A Staff decline still releases it
      // immediately; otherwise the configured Global Relay timeout (30 seconds by default) is the fallback.
      const staffResult=await send(staff,"STAFF",new Map(),true);
      const gateStartedAt=Math.max(0,Number(staffResult.offeredAt||Date.now()));
      const relaySettings=await mpOrderRelayRuntimeSettings(db);
      const globalRelayDelayMs=relaySettings.globalRelaySeconds*1000;
      const wait=Math.max(0,gateStartedAt+globalRelayDelayMs-Date.now());
      if(wait>0)await sd1Sleep(wait);

      const freshOrder=await db.getDocument({
        databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id
      });
      const activeClaim=await sd1MaybeGet(db,DISPATCH_CLAIMS,sd1ClaimId(order.$id));
      let timeoutReleased=false,timeoutFanout=null;
      if(
        ["","pending","available","active","new"].includes(text(freshOrder.status).toLowerCase())&&
        freshOrder.isAdminOrder===true&&freshOrder.dispatchHasClaim!==true&&!activeClaim&&
        text(freshOrder.dispatchWave).trim().toUpperCase()==="STAFF"
      ){
        const releasedAt=Date.now();
        await db.updateDocument({
          databaseId:DATABASE_ID,collectionId:ORDERS,documentId:order.$id,
          data:{dispatchWave:"GLOBAL_READY",dispatchStartedAt:releasedAt}
        });
        timeoutReleased=true;

        // Direct timeout fanout plus synthetic claim avoids dependency on the
        // function receiving its own update event, while remaining idempotent.
        if(await sd1ClaimRolePriorityGlobalRelease(db,order.$id)){
          const staffOfferIds=await sd1RolePriorityStaffOfferIds(db,order.$id);
          const releaseUsers=await loadSmartDispatchCandidates(db);
          timeoutFanout=await sd1RunCreate(
            db,{...freshOrder,dispatchWave:"GLOBAL_READY",dispatchStartedAt:releasedAt},
            releaseUsers,`${eventId}:timeout`,log,true,staffOfferIds
          );
        }
      }
      return {
        ...total,roleStaffFirst:true,staffRequired:Number(staffResult.offers||0),
        staffExclusiveMs:globalRelayDelayMs,
        includesOfflineNoToken:true,neverEarlyGlobalFallback:true,
        timeoutReleased,timeoutFanout
      };
    }

    // Driver-created Global: one unrestricted eligible fanout.
    await send(globalActive,"GLOBAL");
    return {...total,directGlobalAll:true,userIdVipPriority:false};
  }

  // MINGALARPAR_DISTANCE_D1_D7_CONFIGURABLE_NO_GLOBAL_V1
  // The persisted center point is authoritative. Every radius remains open for
  // the configured Mingalar duration before expansion. D7 is terminal;
  // customer orders never use the Call Me nearest-driver or Global fallback.
  const locations=await sd1FreshLocations(db),dist=new Map();
  for(const user of all){
    const point=locations.get(user.phone);
    if(point)dist.set(user.userId,sd1DistanceMeters(Number(order.dispatchCenterLat),Number(order.dispatchCenterLng),point.lat,point.lng));
  }
    const relaySettings=await mpOrderRelayRuntimeSettings(db);
  const distanceWaveDelayMs=relaySettings.distanceRelaySeconds*1000;
  const distanceWaves=[[1000,"D1"],[2000,"D2"],[3000,"D3"],[4000,"D4"],[5000,"D5"],[6000,"D6"],[7000,"D7"]];
  for(let i=0;i<distanceWaves.length;i++){
    const [radius,wave]=distanceWaves[i];
    if(order.customerPortalOrder===true && !(await sd1CustomerContinuationOpen(db,order)))return {...total,dispatchClosed:true};
    const nearby=all.filter(u=>(dist.get(u.userId)??Infinity)<=radius &&
      (order.customerPortalOrder!==true || !isStaff(u.role)));
    if(order.customerPortalOrder===true && i===0){
      // MINGALAR_CUSTOMER_DISTANCE_STAFF_AND_D1_V1
      // Staff have a durable offer without GPS or vehicle filtering, concurrent
      // with D1. STAFF does not own an exclusive window for Distance bookings.
      const staff=await loadRolePriorityStaffCandidates(db);
      await Promise.all([send(staff,"STAFF",new Map(),true),send(nearby,wave,dist)]);
    }else await send(nearby,wave,dist);
    if(i<distanceWaves.length-1){
      await sd1Sleep(distanceWaveDelayMs);
      if(await sd1PublishClaim(db,order.$id,log))return {...total,distanceWaveDelayMs,distanceTerminalWave:wave,distanceGlobalFallback:false};
    }
  }
  
  return total;
}

// MINGALARPAR_TAKEN_STAFF_CREATOR_ONLY_V1
function mpTakenAudience(user, creatorPhone, creatorId) {
  const role = text(user.role).trim().toLowerCase().replace(/ /g, "");
  return ["admin", "superadmin", "monitor"].includes(role) ||
    (text(creatorPhone).trim() !== "" && text(user.phone).trim() === text(creatorPhone).trim()) ||
    (text(creatorId).trim() !== "" && text(user.userId).trim() === text(creatorId).trim());
}
function orderAlert(document, eventName, users) {
  const resourceId = text(document.$id);
  const displayId = canonicalOrderDisplay(
    document,
    document.orderDisplayIdV2 || document.visibleOrderId || document.customId || resourceId.slice(-8)
  );
  const status = text(document.status).toLowerCase();
  const frozen = document.iceOrder === true || ["frozen", "ice", "iced"].includes(status);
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
      targets: users.filter((user) => mpTakenAudience(user, creatorPhone, creatorId)),
      availability: {
        targets: users.filter((user) => !mpTakenAudience(user, creatorPhone, creatorId)),
        alert: { action: "ORDER_UNAVAILABLE", eventType: "AVAILABILITY", orderId: resourceId,
          channelId: "new_order_alerts_v2", title: "", body: "", ttlMs: 300000 }
      },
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

  if (["cancelled", "canceled", "deleted"].includes(status)) {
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
        title: "Order ပယ်ဖျက်လိုက်ပါပြီ",
        body: `${displayId} ကို ပယ်ဖျက်လိုက်ပါသည်။`,
        channelId: "new_order_alerts_v2",
        sound: "noti_sound",
        tag: `order:${resourceId}`,
        ttlMs: 300000
      }
    };
  }

  const isCreate = eventName.endsWith(".create");
  const isOpen = !status || ["pending", "available", "active", "new"].includes(status);
  if (!isOpen) return null;
  if (!isCreate && Number(document.alertRevision || 0) < 1) return null;
  return {
    resourceId,
    fingerprint: [fingerprint, document.alertRevision || 0].join("|"),
    targets: users.filter((user) => {
      if (excluded.has(user.phone) || excluded.has(user.userId)) return false;
      return true;
    }),
    alert: {
      action: "NEW_ORDER",
      eventType: "NEW_ORDER",
      orderId: resourceId,
      title: "Order အသစ်ရောက်ရှိပါသည်",
      body: `${displayId}`,
      channelId: "new_order_alerts_v2",
      sound: "noti_sound",
      tag: `order:${resourceId}`,
      ttlMs: 120000
    }
  };
}

function canonicalOrderDisplay(document, rawValue) {
  const raw = text(rawValue).trim();
  const customer=raw.match(/^CS-([MD])(\d{3})$/i);
  if(customer)return `CS-${customer[1].toUpperCase()}${customer[2]}`;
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
        title: "Mingalar Par Taxi Account Approved",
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
    // MINGALARPAR_SOS_PUSH_ALL_STAFF_V1_4
    if (messageType === "sos") return loadStaffUsers(databases);
    // MINGALARPAR_SUPPORT_SYSTEM_TARGET_ONLY_CUSTOM_AUDIO_V1
    if (senderId === "system") {
      return loadDirectUsers(databases, { phones: [channelId], userIds: [channelId] });
    }
    return isStaff(senderRole)
      ? loadDirectUsers(databases, { phones: [channelId] })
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
      const participants = await loadOrderParticipants(databases, channelId, true);
      // MINGALAR_CANCEL_PRIVATE_NOTIFICATION_V1: current order state wins over queued chat events.
      if (participants.frozen || ["cancelled","canceled","deleted","expired","rejected","frozen","archived"].includes(participants.status)) return [];
      if (messageType === "customer_contact_required_warning") {
        if (!["accepted","assigned","active","arrived","waiting","driver_arrived"].includes(participants.status)) return [];
        const assigned = await loadDirectUsers(databases, {phones:[participants.driverPhone],userIds:[participants.driverId]});
        return assigned.filter(u => u.phone !== participants.creatorPhone && u.userId !== participants.creatorId);
      }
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
  if (text(document.type) === "order_scheduled_reminder") return null;
  const resourceId = text(document.$id);
  const category = text(document.chatCategory || document.category);
  const mpSosAlertV13 = category === "support_chats" && text(document.type).trim().toLowerCase() === "sos";
  const channelId = text(document.channelId);
  const senderPhone = text(document.senderPhone);
  const senderId = text(document.senderId);
  const senderRole = text(document.senderRole);
  const rawBody = text(document.text || document.message);
  const rawType = text(document.type);
  const normalizedType = rawType.trim().toLowerCase();
  const lowBalanceSystem = category === "support_chats" && senderId === "system" &&
    (rawBody.includes("ငွေလက်ကျန်") || rawBody.toLowerCase().includes("wallet balance")) &&
    (rawBody.includes("၃၀၀၀") || rawBody.includes("3000") || rawBody.includes("၂၀၀၀") || rawBody.includes("2000")) &&
    (rawBody.includes("အောက်") || rawBody.includes("နည်းနေ") || rawBody.toLowerCase().includes("low"));
  // MINGALARPAR_LIFECYCLE_STANDARD_NOTIFICATION_V1
  // Keep the lifecycle message type in the database for routing/history, but
  // prevent installed clients from selecting customer.mp3 or youkshi.mp3 for
  // the background FCM notification.
  const standardLifecycleNotification =
    normalizedType === "customer_contacting" || normalizedType === "driver_arrived";
  const chatMessageType = lowBalanceSystem
    ? "low_balance_3000"
    : standardLifecycleNotification ? "standard_notification" : rawType;
  // The Order update already sends ORDER_ACCEPTED. Keep the system ChatMessage for history only.
  if (category === "system_notifications" &&
      (rawBody.startsWith("ACCEPT_NOTI_V4|") || rawBody.startsWith("ACCEPT_NOTI_V3|"))) {
    return null;
  }

  const tripSoundEvent = ["trip_departed", "trip_completed"].includes(normalizedType);
  let tripAudience = null;
  if (category === "private_messages" && tripSoundEvent) {
    // Fresh assigned-trip identity. On a failed read, do not guess a driver.
    try { tripAudience = await loadOrderParticipants(databases, channelId, true); }
    catch (error) { log(`Trip audio audience unavailable; ordinary notification only: ${channelId}`); }
  }
  let targets = users;

  targets = targets.filter((user) => user.phone !== senderPhone && user.userId !== senderId);
  const body = rawBody ||
    (text(document.audioBase64) ? "အသံ Message အသစ်ရောက်ပါသည်။" :
      text(document.imageBase64) ? "ဓာတ်ပုံ Message အသစ်ရောက်ပါသည်။" : "Message အသစ်ရောက်ပါသည်။");
  const isWallet = text(document.type) === "money_sound";
  return {
    resourceId,
    fingerprint: `created|${text(document.timestamp || document.$createdAt)}`,
    targets,
    alert: {
      action: mpSosAlertV13 ? "SOS_ALERT" : (isWallet ? "WALLET_EVENT" : "CHAT_MESSAGE"),
      eventType: "CREATE",
      orderId: category === "private_messages" ? channelId : "",
      title: mpSosAlertV13 ? "🆘 Mingalar Par SOS" : (isWallet ? "Mingalar Par Taxi Wallet" : text(document.senderName || "Mingalar Par Taxi Message")),
      body: body.slice(0, 600),
      channelId: mpSosAlertV13 ? "sos_alerts_v1" : (isWallet ? "wallet_alerts_v2" : "chat_alerts_v2"),
      chatCategory: category,
      chatChannelId: channelId,
      ...(tripSoundEvent ? {
        acceptedId: text(tripAudience?.driverId),
        acceptedPhone: text(tripAudience?.driverPhone),
        chatMessageId: resourceId
      } : {}),
      chatMessageType,
      sound: mpSosAlertV13 ? "default" : (isWallet ? "money_sound" : "message_sound"),
      tag: `chat:${resourceId}`,
      ttlMs: 86400000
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
      title: "Mingalar Par Taxi Wallet",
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
      title: "Mingalar Par Taxi Update အသစ်",
      body: updateMessage,
      channelId: "app_update_alerts_v1",
      sound: "default",
      tag: `update:${versionCode}`,
      ttlMs: 604800000
    }
  };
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
    targets: users,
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
      body: text(document.text).slice(0, 80),
      channelId: "callme_general_v2",
      ttlMs: 24 * 60 * 60 * 1000
    }
  };
}

export default async ({ req, res, log, error }) => {
  try {
    initializeFirebase();
    if (req.bodyJson?.announcementHealthCheck === true) return res.json({ ok: true, announcementRuntimeV1: true });
    if (req.bodyJson?.healthCheck === true) {
      return res.json({ ok: true, service: "callmetaxi-push-events-v2", version: "V43_LIFECYCLE_STANDARD_NOTIFICATION", takenStaffCreatorOnlyV1: true, financeAlerts: true, orderSnapshotPayload: true, targetedRecipientReads: true, supportSystemTargetOnly: true, customChatSoundTypePayload: true, customerContactingCustomAudioV1: false, driverArrivedCustomAudioV1: false, lifecycleStandardNotificationV1: true, orderLifecycleV1: true, smartDispatchSd1: true, dispatchLocationFreshnessV1: true, smartDispatchOfferVisibilityV2: true, smartDispatchConcurrentFanoutV1: true, smartDispatchDbTruthNoTokenV1: true, smartDispatchSuperAdminEligibleV1: true, customerContactingCreatorOnlyV1: true, distanceIdPrefixV2: "Dis", vehicleClassDispatchV1: true, customerEvFielderCombinedV2: true, customerStaffFirstGlobalV1: true, customerDistanceStaffAndD1V1: true, customerStaffRejectOnlyV1: false, customerStaffTimeoutRelease: true, customerGlobalStaffFirst30sV1: true, customerDistanceStaffFirst30sV1: false, customerPortalDestinationMapV1: true, roleCreatorStaffFirstGlobalV2: true, roleCreatorStaffRoles: ["SuperAdmin", "Admin", "Monitor"], roleCreatorStaffExclusiveMs: ROLE_CREATOR_STAFF_EXCLUSIVE_MS, roleCreatorIncludesOfflineNoTokenV1: true, roleCreatorAllDeclineEarlyReleaseV1: false, roleCreatorAnyDeclineImmediateReleaseV1: true, roleCreatorTimeoutReleaseV1: true, roleCreatorNeverEarlyGlobalFallbackV1: true, roleSuffixAliasesV1: true, nonStaffGlobalDirectAllV1: true, globalUserIdVipPriorityRemovedV1: true, dispatchVipUsersEnabled: false, distanceDispatchRulesPreservedV1: true, distanceDispatchRadiiMetersV1: [1000, 2000, 3000, 4000, 5000, 6000, 7000], distanceDispatchWaveDelayMsV1: 15000, distanceDispatchFinalGlobalV1: false, orderAudioIgnoresWalletBalanceV1: true, orderActionMinimumWalletKs: 3000 });
    }

    // MINGALARPAR_PUSH_TEST_V1: {"pushTest":{"userId":"0084"}} sends one visible test notification to that
    // account's current FCM token and returns Firebase's answer. Nothing in the database changes.
    if (req.bodyJson?.pushTest?.userId) {
      const databases = appwrite(req);
      const userId = text(req.bodyJson.pushTest.userId).trim();
      const page = await databases.listDocuments({ databaseId: DATABASE_ID, collectionId: USERS,
        queries: [Query.equal("userId", [userId]), Query.limit(5)] });
      const out = [];
      for (const document of page.documents || []) {
        const token = text(document.fcmToken).trim();
        if (!token) { out.push({ userId, role: text(document.role), token: "NONE" }); continue; }
        try {
          const id = await getMessaging().send({ token, android: { priority: "high", ttl: 300000 },
            data: { action: "REGISTRATION_APPROVED", eventId: `push-test-${Date.now()}`, userId,
              title: "Mingalar Par Taxi - Test", body: "🔔 Notification test: ဒီစာ ပေါ်ရင် push ရောက်ပါတယ်", channelId: "new_order_alerts_v2" } });
          out.push({ userId, role: text(document.role), token: `…${token.slice(-6)}`, firebase: "ACCEPTED", messageId: text(id).slice(-24) });
        } catch (exception) {
          out.push({ userId, role: text(document.role), token: `…${token.slice(-6)}`, firebase: "REJECTED", code: text(exception?.code || exception?.errorInfo?.code), message: text(exception?.message).slice(0, 200) });
        }
      }
      return res.json({ ok: true, pushTest: out.length ? out : [{ userId, error: "NO_ACCOUNT" }] });
    }

    const eventName = text(req.headers["x-appwrite-event"]);
    if (!eventName) return res.json({ ok: true, ignored: "not an event" });
    const document = typeof req.bodyJson === "object" && req.bodyJson ? req.bodyJson : {};
    const databases = appwrite(req);
    let delivery = null;
    let resourceType = "";

    if (eventName.includes(".collections.AnnouncementV1.documents.") || eventName.includes(".tables.AnnouncementV1.rows.")) {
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

      if(Number(document.dispatchRevision||0)===1 && document.dispatchHasClaim===true &&
         (!status || ["pending","available","active","new"].includes(status))){
        await sd1PublishClaim(databases,text(document.$id),log);
        return res.json({ok:true,smartDispatchClaimPublish:true});
      }
      // MINGALARPAR_ROLE_CREATOR_STAFF_FIRST_GLOBAL_V2
      if(!isCreate && (document.isAdminOrder===true || document.customerPortalOrder===true) &&
         Number(document.dispatchRevision||0)===1 &&
         (text(document.dispatchType).toUpperCase()==="GLOBAL" ||
          (document.customerPortalOrder===true && text(document.dispatchType).toUpperCase()==="DISTANCE")) &&
         text(document.dispatchWave).toUpperCase()==="GLOBAL_READY" &&
         (!status || ["pending","available","active","new"].includes(status))){
        const claimed=await sd1ClaimRolePriorityGlobalRelease(databases,text(document.$id));
        if(!claimed)return res.json({ok:true,rolePriorityGlobalReleaseDuplicate:true});
        const users=await loadSmartDispatchCandidates(databases);
        const staffOfferIds=await sd1RolePriorityStaffOfferIds(databases,text(document.$id));
        const eventId=text(req.headers["x-appwrite-execution-id"]||ID.unique());
        const result=await sd1RunCreate(databases,document,users,eventId,log,true,staffOfferIds);
        return res.json({ok:true,rolePriorityGlobalReleased:true,staffOffersNotDuplicated:staffOfferIds.size,...(result||{})});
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
      const users = status === "pending"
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
    if (!claimed) return res.json({ ok: true, duplicate: true });

    const eventId = text(req.headers["x-appwrite-execution-id"] || ID.unique());
    // MINGALARPAR_TAKEN_CLOSE_ONLY_BYSTANDERS_V1
    const closed = delivery.availability
      ? await sendPush(databases, delivery.availability.targets, delivery.availability.alert, `${eventId}:close`, log)
      : { success: 0, failed: 0, invalidUserIds: [] };
    const result = await sendPush(databases, delivery.targets, delivery.alert, eventId, log);
    result.success += closed.success; result.failed += closed.failed;
    result.invalidUserIds = [...new Set([...result.invalidUserIds, ...closed.invalidUserIds])];
    log(`${delivery.alert.action}: ${result.success} sent, ${result.failed} failed`);
    return res.json({ ok: true, ...result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    return res.json({ ok: false, message: "Push event failed" }, 500);
  }
};

export const customerTestHooks = Object.freeze({ sd1RunCreate, sd1SendWave, sd1CreateOffer, sd1RolePriorityStaffOfferIds, sd1CustomerVehicleRequirement, sd1VehicleEligible, sd1GlobalActiveCandidates });

export const privateNotificationTestHooks = Object.freeze({usersForChat, chatAlert});
