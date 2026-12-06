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
const CALLME_TEST_ACTIVE_LOCK_MS = 120_000;
const CALLME_TEST_POST_ACCEPT_RETENTION_MS = 30_000;
const CALLME_TEST_USERS = "UserAccount";
const CALLME_TEST_PROFILES = "DriverProfile";
const CALLME_TEST_SESSIONS = "LegacySessionV2";
// CALLMETAXI_FAKE_ORDER_REALISM_V2: creator-chosen take time and typed pickup text.
// Presentation only. The mode is kept in the otherwise unused acceptedAccountId field and
// the pickup text travels only in the NEW push, so no collection schema change is needed.
const CALLME_TEST_TAKE_MODES = { FAST: [1, 3], MEDIUM: [3, 10], SLOW: [10, 30], NONE: null };
const CALLME_TEST_NO_TAKER = "NO_TAKER";
// Real orders stop alerting after 120 s; an untaken Fake Order simply runs out the same way.
const CALLME_TEST_ALERT_WINDOW_MS = 120_000;
// Long waits are split so one worker execution stays far below the function timeout.
const CALLME_TEST_WORKER_SLICE_MS = 9_000;

function callmeTestPickupText(value) {
  return callmeTestText(value).replace(/[\u0000-\u001f\u007f]/g, " ")
    .replace(/\s+/g, " ").trim().slice(0, 120);
}

function callmeTestNoTaker(event) {
  return callmeTestText(event?.acceptedAccountId) === CALLME_TEST_NO_TAKER;
}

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

// Store the random choice in existing event timestamps; no schema migration and
// idempotent CREATE retries keep the same deadline. Older events use a safe 2s UI gap.
function callmeTestPostUnlockDelay(event) {
  const delay = Number(event.acceptAt) - Number(event.createdAt) -
    Number(event.introAudioDurationMs || 0) - Number(event.recordedAudioDurationMs || 0) - 3_000;
  return Number.isInteger(delay) && delay >= 1_000 && delay <= 30_000 && delay % 1_000 === 0
    ? delay : 2_000;
}

function callmeTestPushPayload(event, action, extra = {}) {
  const acceptedText =
    `OrderID${callmeTestText(event.displayId)} ကို userID ${callmeTestText(event.acceptedUserId)} မှ ကောက်ယူသွားပါပြီ။`;
  const accepted = action === "TEST_ORDER_ACCEPTED_V1";
  const latitudeNumber = Number(event.latitude);
  const longitudeNumber = Number(event.longitude);
  const coordinatesPresent =
    Number.isFinite(latitudeNumber) &&
    Number.isFinite(longitudeNumber) &&
    (latitudeNumber !== 0 || longitudeNumber !== 0);
  const noTaker = callmeTestNoTaker(event);
  const pickupAddress = action === "TEST_ORDER_NEW_V1" ? callmeTestPickupText(extra.pickupText) : "";
  return {
    action,
    testDisclosure: CALLME_TEST_DISCLOSURE,
    acceptMode: noTaker ? "NONE" : "TAKEN",
    pickupAddress,
    alertExpiresAt: String(Number(event.createdAt || 0) + CALLME_TEST_ALERT_WINDOW_MS),
    eventId: callmeTestText(event.eventId),
    displayId: callmeTestText(event.displayId),
    creatorUserId: callmeTestText(event.creatorUserId),
    // CALLME_FAKE_EXACT_DETAIL_PAYLOAD_V1
    creatorName: callmeTestText(event.creatorName),
    creatorPhone: callmeTestText(event.creatorPhone),
    // Older apps require a four-digit winner; a blank one makes them skip an untaken order
    // instead of showing a winner that never comes.
    acceptedUserId: noTaker ? "" : callmeTestText(event.acceptedUserId),
    acceptedName: callmeTestText(event.acceptedName),
    acceptedPhone: callmeTestText(event.acceptedPhone),
    locationLink: callmeTestText(event.locationLink),
    latitude: accepted && coordinatesPresent ? String(latitudeNumber) : "",
    longitude: accepted && coordinatesPresent ? String(longitudeNumber) : "",
    audioUrl: action === "TEST_ORDER_NEW_V1" ? callmeTestText(event.audioUrl) : "",
    acceptAt: String(event.acceptAt || 0),
    postUnlockDelayMs: noTaker ? "0" : String(callmeTestPostUnlockDelay(event)),
    expiresAt: String(event.expiresAt || 0),
    title: action === "TEST_ORDER_NEW_V1"
      ? "Call Me Taxi Order အသစ်"
      : "Order ကောက်ယူပြီးပါပြီ",
    body: action === "TEST_ORDER_NEW_V1"
      // Same shape as a real GLOBAL order: "<id> • <pickup> → <dropoff>" (no fare part).
      ? `${callmeTestText(event.displayId)} • ${pickupAddress} → `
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
  const takeMode = callmeTestText(body.acceptMode || "FAST").toUpperCase();
  if (!Object.prototype.hasOwnProperty.call(CALLME_TEST_TAKE_MODES, takeMode)) {
    throw new CallmeTestError("ယူမည့်အချိန် မမှန်ပါ။");
  }
  const noTaker = takeMode === "NONE";
  const typedAcceptedId = callmeTestText(body.acceptedUserId);
  const acceptedId = noTaker && !/^\d{4}$/.test(typedAcceptedId) ? "0000" : typedAcceptedId;
  const pickupText = callmeTestPickupText(body.pickupText);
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
  let audioUrl = "";
  let eventCreated = false;

  try {
    audioUrl = await callmeTestUploadAudio(runtime, audioFileId, audio);
    // Start after upload, so slow media storage cannot consume the presentation window.
    const createdAt = callmeTestNow();
    const range = CALLME_TEST_TAKE_MODES[takeMode];
    const postUnlockDelayMs = range ? crypto.randomInt(range[0], range[1] + 1) * 1_000 : 0;
    const acceptAt = noTaker
      ? createdAt + CALLME_TEST_ALERT_WINDOW_MS
      : createdAt + introAudioDurationMs + recordedAudioDurationMs + 3_000 + postUnlockDelayMs;
    const expiresAt = createdAt + CALLME_TEST_EVENT_TTL_MS;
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
      acceptedAccountId: noTaker ? CALLME_TEST_NO_TAKER : "",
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
      callmeTestPushPayload(event, "TEST_ORDER_NEW_V1", { pickupText })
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
      acceptMode: takeMode,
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
    const waitMs = Number(event.acceptAt || 0) - callmeTestNow();
    if (waitMs > CALLME_TEST_WORKER_SLICE_MS + 1_000) {
      await callmeTestDelay(CALLME_TEST_WORKER_SLICE_MS);
      await callmeTestSpawnWorker(runtime, eventId, workerToken);
      return { eventId, rescheduled: true };
    }
    await callmeTestDelay(waitMs);
    event = await callmeTestMaybeGet(
      runtime.databases,
      CALLME_TEST_COLLECTION,
      eventId
    );
    if (!event || callmeTestText(event.status) !== "PENDING") {
      return { ignored: "not pending" };
    }
    if (callmeTestNoTaker(event)) {
      // Nobody takes it. Like a real order, recipients' alerts simply run out; no push.
      await runtime.databases.updateDocument({
        databaseId: DATABASE_ID,
        collectionId: CALLME_TEST_COLLECTION,
        documentId: eventId,
        data: { status: "EXPIRED", expiresAt: callmeTestNow() }
      });
      await callmeTestReleaseLock(runtime.databases, eventId);
      try { await callmeTestDeleteAudio(runtime, callmeTestText(event.audioFileId)); } catch {}
      return { eventId, status: "EXPIRED" };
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
        fakeAcceptAfterThreeSecondsV1: false,
        fakeRecordedAudioCompletionIndependentV1: false,
        fakeAcceptOpenRandomDelayV2: true,
        fakeAcceptCountdownMs: 3_000,
        fakePostUnlockDelaySeconds: [1, 2, 3],
        fakeAcceptTapHasNoEffect: true,
        fakeRealismV2: true,
        fakeTakeModes: { FAST: [1, 3], MEDIUM: [3, 10], SLOW: [10, 30], NONE: "alert window runs out" },
        fakeTypedPickupText: true,
        fakeWorkerSliceMs: CALLME_TEST_WORKER_SLICE_MS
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
