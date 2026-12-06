/* MINGALARPAR_F1A_SCHEDULED_T30_V1 */
/* MINGALARPAR_T30_END_TO_END_RECOVERY_V5 */
import crypto from "crypto";
import { Client, Databases, Query } from "node-appwrite";
import admin from "firebase-admin";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "mingalarpartaxi";
const ORDERS="RideOrder", USERS="UserAccount", CHATS="ChatMessage", DELIVERY="PushDeliveryState";
const T30=30*60*1000, T20=20*60*1000;
const text=(v,d="")=>v===undefined||v===null?d:String(v);
const num=(v)=>Number(v||0);
const norm=(v)=>text(v).trim().toLowerCase();
const sha=(s)=>crypto.createHash("sha256").update(s).digest("hex");
function initFirebase(){ if(admin.apps.length)return; const raw=process.env.FIREBASE_SERVICE_ACCOUNT_B64; if(!raw)throw new Error("FIREBASE_SERVICE_ACCOUNT_B64 missing"); admin.initializeApp({credential:admin.credential.cert(JSON.parse(Buffer.from(raw,"base64").toString("utf8")))}); }
function dbFor(req){ const ep=process.env.APPWRITE_FUNCTION_API_ENDPOINT||"https://sgp.cloud.appwrite.io/v1"; const project=process.env.APPWRITE_FUNCTION_PROJECT_ID||process.env.APPWRITE_PROJECT_ID; const key=req.headers?.["x-appwrite-key"]||process.env.APPWRITE_FUNCTION_API_KEY||process.env.APPWRITE_API_KEY; if(!project||!key)throw new Error("Appwrite runtime credentials missing"); return new Databases(new Client().setEndpoint(ep).setProject(project).setKey(key)); }
function claimDocumentId(fingerprint){ return "oa_"+sha(fingerprint).slice(0,32); }
async function hasClaim(db,fingerprint){ const id=claimDocumentId(fingerprint); try{ await db.getDocument({databaseId:DATABASE_ID,collectionId:DELIVERY,documentId:id}); return true; }catch(e){ if(Number(e?.code)===404)return false; throw e; } }
async function claim(db,fingerprint,resourceId){ const id=claimDocumentId(fingerprint); try{ await db.createDocument({databaseId:DATABASE_ID,collectionId:DELIVERY,documentId:id,data:{fingerprint,resourceType:"RideOrderAlert",resourceId,updatedAt:Date.now()}}); return id; }catch(e){ if(Number(e?.code)===409)return ""; throw e; } }
async function unclaim(db,id){ if(!id)return; try{await db.deleteDocument({databaseId:DATABASE_ID,collectionId:DELIVERY,documentId:id});}catch{} }
const shape=(d)=>({id:d.$id,userId:text(d.userId),publicUserId:text(d.publicUserId),phone:text(d.phone),role:norm(d.role),token:text(d.fcmToken),vehicleClass:text(d.vehicleClass).trim().toUpperCase()});
async function usersBy(db,ids,phones){ const out=new Map(); for(const id of [...new Set(ids.map(text).filter(Boolean))]){ for(const field of ["userId","publicUserId"]){try{const r=await db.listDocuments({databaseId:DATABASE_ID,collectionId:USERS,queries:[Query.equal(field,[id]),Query.limit(10)]});for(const d of r.documents)out.set(d.$id,shape(d));}catch{}} try{const d=await db.getDocument({databaseId:DATABASE_ID,collectionId:USERS,documentId:id});out.set(d.$id,shape(d));}catch{} } for(const phone of [...new Set(phones.map(text).filter(Boolean))]){try{const r=await db.listDocuments({databaseId:DATABASE_ID,collectionId:USERS,queries:[Query.equal("phone",[phone]),Query.limit(10)]});for(const d of r.documents)out.set(d.$id,shape(d));}catch{}} return [...out.values()]; }
// MINGALARPAR_CUSTOMER_EV_FIELDER_COMBINED_V2
function customerVehicleRequirement(value) {
  const raw = text(value || "EV_FIELDER").trim().toUpperCase().replace(/[\s/+-]+/g, "_");
  if (["EV", "FIELDER", "EV_FIELDER", "EVFIELDER"].includes(raw)) return "EV_FIELDER";
  if (raw === "OTHERS") return "OTHERS";
  return raw;
}
function vehicleEligible(order, vehicleClass) {
  const rawRequired = text(order.requestedVehicleClass || "FIELDER").trim().toUpperCase();
  const actual = text(vehicleClass).trim().toUpperCase();
  if (order.customerPortalOrder === true) {
    const required = customerVehicleRequirement(rawRequired);
    if (required === "EV_FIELDER") return ["EV", "FIELDER"].includes(actual);
    if (required === "OTHERS") return ["EV", "FIELDER", "OTHERS"].includes(actual);
    return false;
  }
  return rawRequired !== "EV" || actual === "EV";
}

// Customer review never has a timer-based release, including scheduled re-alerts.
function customerStillInStaffReview(order) {
  return order.customerPortalOrder === true && ["", "STAFF"].includes(text(order.dispatchWave).toUpperCase());
}
export const customerJourneyTestHooks = { customerStillInStaffReview, customerVehicleRequirement, vehicleEligible, receivers };

async function receivers(db, order) {
  const r = await db.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: USERS,
    // MINGALARPAR_REPEAT_ALL_ACCOUNTS_V1: there are more than 500 accounts; the old
    // limit(500) silently left the rest of the drivers out of every Repeat push.
    queries: [Query.limit(5000)]
  });
  const creator = new Set(
    [order.creatorId, order.createdBy, order.creatorPublicUserId].map(norm).filter(Boolean)
  );
  const excluded = new Set(
    (Array.isArray(order.excludedDriverIds) ? order.excludedDriverIds : []).map(norm)
  );
  // Preserve Mingalarpar Customer Portal staff-first review exactly.
  if (customerStillInStaffReview(order)) {
    return r.documents.map(shape).filter((u) => {
      const role = u.role.replace(/[\s_-]/g, "").replace(/role$/, "");
      return u.token &&
        ["admin", "superadmin", "superadministrator", "monitor"].includes(role) &&
        ![u.id, u.userId, u.publicUserId, u.phone]
          .map(norm)
          .some((x) => creator.has(x) || excluded.has(x));
    });
  }

  // Preserve existing normal Driver/Admin/Monitor and EV class filtering.
  const base = r.documents.map(shape).filter((u) => {
    if (!u.token || !["driver", "admin", "monitor", "moderator"].includes(u.role)) return false;
    if (!vehicleEligible(order, u.vehicleClass)) return false;
    const ids = [u.id, u.userId, u.publicUserId, u.phone].map(norm);
    return !ids.some((x) => creator.has(x) || excluded.has(x));
  });

  // MINGALARPAR_REPEAT_SMART_OFFER_AUDIENCE_V1
  // Repeat is transport only: never reveal/create a new Smart Dispatch audience.
  if (num(order.dispatchRevision) !== 1) return base;

  const offers = await db.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: "DispatchOffer",
    queries: [
      Query.equal("orderId", [text(order.$id)]),
      Query.limit(500)
    ]
  });
  const offeredUserIds = new Set(
    (offers.documents || [])
      .filter((offer) => ["OFFERED", "CLAIMED"].includes(text(offer.status).toUpperCase()))
      .map((offer) => norm(offer.userId))
      .filter(Boolean)
  );
  return base.filter((u) =>
    [u.userId, u.id].map(norm).some((identity) => offeredUserIds.has(identity))
  );
}
async function send(users,data){ const tokens=[...new Set(users.map(u=>u.token).filter(Boolean))]; if(!tokens.length)return 0; initFirebase(); let sent=0; for(let i=0;i<tokens.length;i+=500){const batch=tokens.slice(i,i+500);const r=await admin.messaging().sendEachForMulticast({tokens:batch,data:Object.fromEntries(Object.entries(data).map(([k,v])=>[k,text(v)])),android:{priority:"high"}});sent+=r.successCount;} return sent; }

async function sendDetailed(users, data) {
  const tokens = [...new Set(users.map((u) => text(u.token).trim()).filter(Boolean))];
  if (!tokens.length) return { sent: 0, tokenCount: 0, failures: [] };

  initFirebase();
  let sent = 0;
  const failures = [];
  const payload = Object.fromEntries(
    Object.entries(data).map(([key, value]) => [key, text(value)])
  );

  for (let i = 0; i < tokens.length; i += 500) {
    const batch = tokens.slice(i, i + 500);
    const result = await admin.messaging().sendEachForMulticast({
      tokens: batch,
      data: payload,
      android: { priority: "high" }
    });
    sent += result.successCount;

    result.responses.forEach((response, index) => {
      if (!response.success && failures.length < 20) {
        failures.push({
          tokenIndex: i + index,
          code: text(response?.error?.code),
          message: text(response?.error?.message).slice(0, 300)
        });
      }
    });
  }

  return { sent, tokenCount: tokens.length, failures };
}
function snapshot(o){return{orderSnapshot:"1",displayOrderId:text(o.orderDisplayIdV2||o.visibleOrderId||o.$id),orderCreatorId:text(o.creatorPublicUserId||o.creatorId),orderIsDong:o.isDongOrder===true?"1":"0",orderDongPrice:text(o.dongPrice||0),orderAudioUrl:text(o.audioBase64||o.audioFileId),orderStatus:text(o.status,"pending"),orderFrozen:o.iceOrder===true?"1":"0",orderAlertExpiresAt:text(o.alertExpiresAt),orderAlertRevision:text(o.alertRevision),orderIsScheduled:o.isScheduled===true?"1":"0",orderScheduledAt:text(o.scheduledAt),orderIsLocked:o.isLocked===true?"1":"0",requestedVehicleClass:text(o.requestedVehicleClass||"FIELDER")};}
async function handleUpdate(db,o){ if(norm(o.status)!=="pending"||o.iceOrder===true||o.isLocked===true||num(o.alertRevision)<2||num(o.alertExpiresAt)<=Date.now())return; const cid=await claim(db,`REALERT:${o.$id}:${num(o.alertRevision)}`,o.$id); if(!cid)return; try{await send(await receivers(db,o),{action:"NEW_ORDER",orderId:o.$id,title:"Mingalar Par Taxi",body:"Order ကို Repeat ပြန်လုပ်ထားပါသည်။",...snapshot(o)});}catch(e){await unclaim(db,cid);throw e;} }
async function createChat(db,id,data){try{await db.createDocument({databaseId:DATABASE_ID,collectionId:CHATS,documentId:id,data});}catch(e){if(Number(e?.code)!==409)throw e;}}
function baseChat(id,category,channel,textBody,type){return{customId:id,chatCategory:category,channelId:channel,senderId:"system",senderName:"Mingalar Par Taxi System",senderPhone:"System",senderRole:"System",text:textBody,message:textBody,imageBase64:"",audioBase64:"",timestamp:Date.now(),type,isRead:false};}
// MINGALARPAR_T30_APPWRITE_SAFE_CHAT_IDS_V5
function reminderChatIds(orderId) {
  const root = sha(text(orderId)).slice(0, 24);
  return {
    privateId: `t30p_${root}`,
    creatorId: `t30c_${root}`,
    driverId: `t30d_${root}`
  };
}

async function reminderChats(db, o) {
  const ids = reminderChatIds(o.$id);
  const shared = "ကြိုတင် Order သတိပေးချက်\nကြိုတင် Order စတင်ရန် မိနစ်၃၀ သာလိုတော့ပါသည်။";
  const creatorBody = "ကြိုတင် Order သတိပေးချက် - သင်တင်ထားသော ကြိုတင် Order စတင်ရန် မိနစ်၃၀ သာလိုတော့ပါသည်။";
  const driverBody = "ကြိုတင် Order သတိပေးချက် - သင်လက်ခံထားသော ကြိုတင် order စတင်ရန် မိနစ်၃၀ သာလိုတော့ပါသည်";

  await createChat(
    db,
    ids.privateId,
    baseChat(ids.privateId, "private_messages", o.$id, shared, "system")
  );

  if (text(o.createdBy)) {
    await createChat(
      db,
      ids.creatorId,
      baseChat(
        ids.creatorId,
        "system_notifications",
        text(o.createdBy),
        creatorBody,
        "order_scheduled_reminder"
      )
    );
  }

  if (text(o.acceptedBy)) {
    await createChat(
      db,
      ids.driverId,
      baseChat(
        ids.driverId,
        "system_notifications",
        text(o.acceptedBy),
        driverBody,
        "order_scheduled_reminder"
      )
    );
  }

  return ids;
}

// MINGALARPAR_SCHEDULED_T20_V1
function reminderChatIds20(orderId) {
  const root = sha(text(orderId)).slice(0, 24);
  return { privateId: `t20p_${root}`, creatorId: `t20c_${root}`, driverId: `t20d_${root}` };
}
async function reminderChats20(db, o) {
  const ids = reminderChatIds20(o.$id);
  const body = "ကြိုတင်အော်ဒါစတင်ရန် မိနစ် ၂၀ ခန့်သာ လိုပါတော့သည်။";
  await createChat(db, ids.privateId, baseChat(ids.privateId, "private_messages", o.$id, body, "order_scheduled_reminder_t20"));
  if (text(o.createdBy)) await createChat(db, ids.creatorId, baseChat(ids.creatorId, "system_notifications", text(o.createdBy), body, "order_scheduled_reminder_t20"));
  if (text(o.acceptedBy)) await createChat(db, ids.driverId, baseChat(ids.driverId, "system_notifications", text(o.acceptedBy), body, "order_scheduled_reminder_t20"));
  return ids;
}

// MINGALARPAR_SCHEDULED_T30_DELIVERY_RECOVERY_V2
async function sendClaimedSide(db, fingerprint, resourceId, users, data) {
  const targets = users.filter((u) => text(u.token).trim());
  if (!targets.length) {
    return {
      delivered: false,
      sent: 0,
      targetCount: users.length,
      tokenCount: 0,
      reason: "NO_FCM_TOKEN"
    };
  }

  const claimId = await claim(db, fingerprint, resourceId);
  if (!claimId) {
    return {
      delivered: true,
      sent: 0,
      targetCount: users.length,
      tokenCount: targets.length,
      duplicate: true,
      reason: "ALREADY_CLAIMED"
    };
  }

  try {
    const delivery = await sendDetailed(targets, data);
    if (delivery.sent <= 0) {
      await unclaim(db, claimId);
      return {
        delivered: false,
        sent: 0,
        targetCount: users.length,
        tokenCount: delivery.tokenCount,
        failures: delivery.failures,
        reason: "FCM_ZERO_SUCCESS"
      };
    }

    return {
      delivered: true,
      sent: delivery.sent,
      targetCount: users.length,
      tokenCount: delivery.tokenCount,
      failures: delivery.failures,
      reason: "FCM_SUCCESS"
    };
  } catch (exception) {
    await unclaim(db, claimId);
    throw exception;
  }
}

function t30Due(o, at = Date.now()) {
  const scheduledAt = num(o.scheduledAt);
  return (
    new Set(["accepted", "assigned", "active"]).has(norm(o.status)) &&
    o.isScheduled === true &&
    scheduledAt > at &&
    scheduledAt <= at + T30 &&
    num(o.scheduledReminderSentAt) === 0
  );
}

async function t30(db, o, logFn = null) {
  if (!t30Due(o)) {
    return { due: false, creatorDelivered: false, driverDelivered: false };
  }

  // The chat/system reminder is optional. It must NEVER prevent the critical
  // FCM notification/audio path from running.
  let chatReminderOk = true;
  let chatReminderError = "";
  try {
    await reminderChats(db, o);
  } catch (exception) {
    chatReminderOk = false;
    chatReminderError = text(exception?.message).slice(0, 500);
    logFn?.(JSON.stringify({
      tag: "T30_OPTIONAL_CHAT_FAILED",
      orderId: text(o.$id),
      message: chatReminderError
    }));
  }

  const creatorUsers = await usersBy(
    db,
    [o.creatorId, o.creatorPublicUserId],
    [o.createdBy]
  );
  const driverUsers = await usersBy(
    db,
    [o.acceptedById, o.acceptedByPublicId],
    [o.acceptedBy]
  );

  const creatorResult = await sendClaimedSide(
    db,
    `SCHEDULED_T30_CREATOR:${o.$id}`,
    o.$id,
    creatorUsers,
    {
      action: "SCHEDULED_ORDER_T30",
      eventId: `scheduled-t30-creator:${o.$id}`,
      orderId: o.$id,
      title: "ကြိုတင် Order သတိပေးချက်",
      body: "သင်တင်ထားသော ကြိုတင် Order စတင်ရန် မိနစ်၃၀ သာလိုတော့ပါသည်။"
    }
  );

  const driverResult = await sendClaimedSide(
    db,
    `SCHEDULED_T30_DRIVER:${o.$id}`,
    o.$id,
    driverUsers,
    {
      action: "SCHEDULED_ORDER_T30",
      eventId: `scheduled-t30-driver:${o.$id}`,
      orderId: o.$id,
      title: "ကြိုတင် Order သတိပေးချက်",
      body: "သင်လက်ခံထားသော ကြိုတင် order စတင်ရန် မိနစ်၃၀ သာလိုတော့ပါသည်"
    }
  );

  // Do not mark the order complete if either required side had zero successful
  // FCM delivery. The successful side is protected by its own durable claim, so
  // the cron can retry only the missing side without replaying the other side.
  if (creatorResult.delivered && driverResult.delivered) {
    await db.updateDocument({
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      documentId: o.$id,
      data: { scheduledReminderSentAt: Date.now() }
    });
  }

  return {
    due: true,
    chatReminderOk,
    chatReminderError,
    creatorDelivered: creatorResult.delivered,
    creatorSent: creatorResult.sent || 0,
    creatorTargetCount: creatorResult.targetCount || 0,
    creatorTokenCount: creatorResult.tokenCount || 0,
    creatorReason: creatorResult.reason || "",
    creatorFailures: creatorResult.failures || [],
    driverDelivered: driverResult.delivered,
    driverSent: driverResult.sent || 0,
    driverTargetCount: driverResult.targetCount || 0,
    driverTokenCount: driverResult.tokenCount || 0,
    driverReason: driverResult.reason || "",
    driverFailures: driverResult.failures || []
  };
}


function t20Due(o, at = Date.now()) {
  const scheduledAt = num(o.scheduledAt);
  return new Set(["accepted", "assigned", "active"]).has(norm(o.status)) &&
    o.isScheduled === true && scheduledAt > at && scheduledAt <= at + T20;
}
async function t20(db, o, logFn = null) {
  if (!t20Due(o)) return { due: false, complete: false, creatorDelivered: false, driverDelivered: false };
  const completionFingerprint = `SCHEDULED_T20_COMPLETE:${o.$id}`;
  if (await hasClaim(db, completionFingerprint)) {
    return { due: false, complete: false, alreadyComplete: true, creatorDelivered: true, driverDelivered: true };
  }
  let chatReminderOk = true;
  let chatReminderError = "";
  try { await reminderChats20(db, o); } catch (exception) {
    chatReminderOk = false;
    chatReminderError = text(exception?.message).slice(0, 500);
    logFn?.(JSON.stringify({ tag: "T20_OPTIONAL_CHAT_FAILED", orderId: text(o.$id), message: chatReminderError }));
  }
  const creatorUsers = await usersBy(db, [o.creatorId, o.creatorPublicUserId], [o.createdBy]);
  const driverUsers = await usersBy(db, [o.acceptedById, o.acceptedByPublicId], [o.acceptedBy]);
  const payload = { action: "SCHEDULED_ORDER_T20", orderId: o.$id, title: "ကြိုတင် Order သတိပေးချက်", body: "ကြိုတင်အော်ဒါစတင်ရန် မိနစ် ၂၀ ခန့်သာ လိုပါတော့သည်။" };
  const creatorResult = await sendClaimedSide(db, `SCHEDULED_T20_CREATOR:${o.$id}`, o.$id, creatorUsers, { ...payload, eventId: `scheduled-t20-creator:${o.$id}` });
  const driverResult = await sendClaimedSide(db, `SCHEDULED_T20_DRIVER:${o.$id}`, o.$id, driverUsers, { ...payload, eventId: `scheduled-t20-driver:${o.$id}` });
  const complete = creatorResult.delivered && driverResult.delivered;
  if (complete) await claim(db, completionFingerprint, o.$id);
  return {
    due: true, complete, chatReminderOk, chatReminderError,
    creatorDelivered: creatorResult.delivered, creatorSent: creatorResult.sent || 0,
    creatorTargetCount: creatorResult.targetCount || 0, creatorTokenCount: creatorResult.tokenCount || 0,
    creatorReason: creatorResult.reason || "", creatorFailures: creatorResult.failures || [],
    driverDelivered: driverResult.delivered, driverSent: driverResult.sent || 0,
    driverTargetCount: driverResult.targetCount || 0, driverTokenCount: driverResult.tokenCount || 0,
    driverReason: driverResult.reason || "", driverFailures: driverResult.failures || []
  };
}

async function runScheduled(db, logFn = null) {
  const at = Date.now();
  const until = at + T30;
  let rows = [];
  let queryMode = "RANGE";

  try {
    const r = await db.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      queries: [
        Query.equal("status", ["accepted", "assigned", "active"]),
        Query.equal("isScheduled", [true]),
        Query.greaterThan("scheduledAt", at),
        Query.lessThanEqual("scheduledAt", until),
        Query.limit(100)
      ]
    });
    rows = r.documents;
  } catch (exception) {
    queryMode = "BOUNDED_FALLBACK";
    const r = await db.listDocuments({
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      queries: [
        Query.equal("isScheduled", [true]),
        Query.limit(100)
      ]
    });
    rows = r.documents.filter((order) => t30Due(order, at) || t20Due(order, at));
    logFn?.(JSON.stringify({
      tag: "T30_QUERY_FALLBACK",
      message: text(exception?.message).slice(0, 500),
      rows: rows.length
    }));
  }

  let due = 0;
  let complete = 0;
  const details = [];
  const t30AttemptedOrderIds = new Set();

  for (const order of rows) {
    if (!t30Due(order, at)) continue;
    due += 1;
    t30AttemptedOrderIds.add(text(order.$id));

    const result = await t30(db, order, logFn);
    if (result.creatorDelivered && result.driverDelivered) complete += 1;

    const detail = {
      orderId: order.$id,
      displayOrderId: text(order.orderDisplayIdV2 || order.visibleOrderId),
      status: text(order.status),
      scheduledAt: num(order.scheduledAt),
      creatorId: text(order.creatorId),
      creatorPhone: text(order.createdBy),
      acceptedById: text(order.acceptedById),
      acceptedByPhone: text(order.acceptedBy),
      ...result
    };

    details.push(detail);
    logFn?.(JSON.stringify({ tag: "T30_DELIVERY", ...detail }));
  }

  let t20DueCount = 0;
  let t20Complete = 0;
  const t20Details = [];
  for (const order of rows) {
    if (!t20Due(order, at) || t30AttemptedOrderIds.has(text(order.$id))) continue;
    const result = await t20(db, order, logFn);
    if (!result.due && !result.complete) continue;
    if (result.due) t20DueCount += 1;
    if (result.complete) t20Complete += 1;
    const detail = {
      orderId: order.$id, displayOrderId: text(order.orderDisplayIdV2 || order.visibleOrderId),
      status: text(order.status), scheduledAt: num(order.scheduledAt), creatorId: text(order.creatorId),
      creatorPhone: text(order.createdBy), acceptedById: text(order.acceptedById), acceptedByPhone: text(order.acceptedBy),
      ...result
    };
    t20Details.push(detail);
    logFn?.(JSON.stringify({ tag: "T20_DELIVERY", ...detail }));
  }

  const summary = {
    queryMode, scanned: rows.length, due, complete, details: details.slice(0, 20),
    t20Due: t20DueCount, t20Complete, t20Details: t20Details.slice(0, 20)
  };
  logFn?.(JSON.stringify({ tag: "T30_T20_CRON_SUMMARY", ...summary }));
  return summary;
}

// MINGALARPAR_SCHEDULED_TRIGGER_EMPTY_BODY_SAFE_V3
function safeBodyObject(req) {
  try {
    const value = req?.bodyJson;
    if (value && typeof value === "object") return value;
  } catch {}

  try {
    const raw = req?.body;
    if (raw && typeof raw === "object") return raw;
    if (typeof raw === "string" && raw.trim()) {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === "object") return parsed;
    }
  } catch {}

  return {};
}

// MINGALARPAR_AUTO_REPEAT_V1
// One automatic Repeat for an order nobody has taken 70-170 s after it was created
// (the 3-minute auto-freeze comes at 180 s). It uses exactly the staff Repeat path:
// alertRevision 1 -> 2 plus a fresh 120 s alert window; the resulting update event
// makes handleUpdate() push it again to the drivers who already hold an offer.
const AUTO_REPEAT_MIN_AGE_MS=70_000, AUTO_REPEAT_MAX_AGE_MS=170_000;
function autoRepeatEligible(o,at=Date.now()){
  const created=Date.parse(text(o?.$createdAt));
  if(!Number.isFinite(created))return false;
  const age=at-created;
  return age>=AUTO_REPEAT_MIN_AGE_MS && age<=AUTO_REPEAT_MAX_AGE_MS &&
    norm(o.status)==="pending" && o.iceOrder!==true && o.isLocked!==true && o.isManualTrip!==true &&
    o.isScheduled!==true && o.dispatchHasClaim!==true && num(o.alertRevision)<=1 &&
    num(o.dispatchRevision)===1 && !["","STAFF"].includes(text(o.dispatchWave).trim().toUpperCase()) &&
    ![o.acceptedById,o.acceptedBy,o.acceptedByName,o.acceptedByPublicId].some(v=>text(v).trim());
}
async function autoRepeat(db,logFn=null){
  const at=Date.now(),out={checked:0,repeated:0};
  const r=await db.listDocuments({databaseId:DATABASE_ID,collectionId:ORDERS,queries:[
    Query.equal("status",["pending"]),
    Query.greaterThan("$createdAt",new Date(at-AUTO_REPEAT_MAX_AGE_MS).toISOString()),
    Query.lessThan("$createdAt",new Date(at-AUTO_REPEAT_MIN_AGE_MS).toISOString()),
    Query.limit(100)]});
  for(const row of r.documents||[]){
    out.checked++;
    if(!autoRepeatEligible(row,at))continue;
    if(!(await claim(db,`AUTOREPEAT:${row.$id}`,row.$id)))continue;
    const fresh=await db.getDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:row.$id});
    if(!autoRepeatEligible(fresh,Date.now()))continue;
    const now=Date.now();
    await db.updateDocument({databaseId:DATABASE_ID,collectionId:ORDERS,documentId:row.$id,
      data:{alertRevision:2,alertRequestedAt:now,alertExpiresAt:now+120000}});
    out.repeated++;
    logFn?.(`AUTO_REPEAT order=${row.$id}`);
  }
  return out;
}

export const autoRepeatTestHooks = Object.freeze({ autoRepeatEligible, autoRepeat });
export default async ({ req, res, log, error }) => {
  try {
    initFirebase();
    const db = dbFor(req);
    const body = safeBodyObject(req);

    if (body.healthCheck === true) {
      return res.json({
        ok: true,
        service: "callmetaxi-order-alerts-v1",
        customerRealertStaffGateV1: true,
        version: "ORDER_LIFECYCLE_T30_T20_CUSTOM_AUDIO_V6",
        t30Minutes: 30,
        t20Minutes: 20,
        t30PerRecipientClaims: true,
        t20PerRecipientClaims: true,
        t20CompletionClaim: true,
        t20CreatorAssignedDriverOnly: true,
        t30AcceptUpdateCatchup: true,
        retryZeroDelivery: true,
        scheduledEmptyBodySafe: true,
        t30StatusCompatibility: true,
        t30DetailedDeliveryTrace: true,
        t30CurrentTokenRequired: true,
        vehicleClassDispatchV1: true,
        customerEvFielderCombinedV2: true,
        t30ChatDocumentIdsAppwriteSafe: true,
        t30OptionalChatCannotBlockPush: true,
        t30ClaimDocumentIdsAppwriteSafe: true,
        t30AcceptedAssignedActiveCompatible: true,
        alertTtlSeconds: 120
      }, 200);
    }

    const ev = text(req.headers?.["x-appwrite-event"]);
    if (ev && ev.includes("RideOrder") && ev.endsWith(".update")) {
      const order = body;
      await handleUpdate(db, order);

      // If the driver accepts inside the T-30 window, do not wait for the next
      // cron tick. This is independent of customer-contact timing.
      let scheduledReminder = null;
      let scheduledReminderT20 = null;
      if (t30Due(order)) {
        scheduledReminder = await t30(db, order, log);
        log?.(JSON.stringify({
          tag: "T30_ACCEPT_CATCHUP",
          orderId: text(order.$id),
          scheduledAt: num(order.scheduledAt),
          result: scheduledReminder
        }));
      }

      if (!scheduledReminder?.due && t20Due(order)) {
        scheduledReminderT20 = await t20(db, order, log);
        log?.(JSON.stringify({ tag: "T20_ACCEPT_CATCHUP", orderId: text(order.$id), scheduledAt: num(order.scheduledAt), result: scheduledReminderT20 }));
      }

      return res.json({
        ok: true,
        event: "RideOrder.update",
        scheduledReminder,
        scheduledReminderT20
      }, 200);
    }

    return res.json({
      ok: true,
      autoRepeat: await autoRepeat(db, log).catch(e => ({ error: String(e?.message || e).slice(0, 200) })),
      scheduled: await runScheduled(db, log)
    }, 200);
  } catch (e) {
    error?.(e?.stack || e?.message || String(e));
    return res.json({ ok: false, message: e?.message || String(e) }, 500);
  }
};
