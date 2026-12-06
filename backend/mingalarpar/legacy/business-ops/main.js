import crypto from "node:crypto";
import { FareQuoteError, activeCustomerTariff, customerQuotePoints, customerTariff, verifyCustomerQuote, issueCustomerFareQuote, fetchCustomerRoadRoute, reserveCustomerRouteAttempt } from "./customer-fare-quote-v1.js";
const STRICT_CUSTOMER_MAX = 999;
const STRICT_NUMERIC_MAX = 9999;
const STRICT_ID_LEASE_MS = 120000;
const STRICT_ID_REGISTRATIONS = "RegistrationRequest";
const STRICT_ID_COUNTERS = "SystemCounters";
const CUSTOMER_ORDERS = "CustomerOrder";
const CUSTOMER_SESSIONS = "CustomerSession";
const CUSTOMERS = "UserAccount";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "mingalarpartaxi";
const BUCKET_ID = process.env.CALLMETAXI_BUCKET_ID || "pickup_media_bucket";
const USERS = "UserAccount";
const DRIVERS = "DriverProfile";
const SETTINGS = "AppSettings";
const REDEEMS = "RedeemCode";
const CHATS = "ChatMessage";
const SESSIONS = "LegacySessionV2";
const ORDER_COUNTERS = "OrderIdV2Counter";
const ORDER_RESERVATIONS = "OrderIdV2Reservation";
const WITHDRAWALS = "CashWithdrawalV2";
const DIRECT_TRANSFERS = "DirectTransferV2";
const ADMIN_ACCOUNT = "AdminCommissionAccountV2";
const ADMIN_CLEARS = "AdminCommissionClearV2";
const ADMIN_APPROVALS = "AdminCommissionApprovalV2";
const FINANCE_OPS = "FinanceOperationV2";
const TOPUPS = "TopUpRecord";
const WALLET_HISTORY = "WalletHistory";
const TRIPS = "TripRecord";
const ORDERS = "RideOrder";
const SAVED_LOCATIONS = "SavedLocation";
const DISPATCH_OFFERS = "DispatchOffer";
const DISPATCH_CLAIMS = "DispatchClaim";
const GUIDE_USAGE_IMAGES = "AppGuideUsageImageV1";
const GUIDE_USAGE_SECTIONS = "AppGuideUsageSectionV2";
const GUIDE_CONTENT = "AppGuideContentV1";
const ADMIN_LEDGER = "AdminCommissionLedgerV2";
// MINGALARPAR_COIN_CUSTOMER_BACKEND_V1
const COIN_LEDGER = "CoinLedger";
const COIN_REDEMPTIONS = "CoinRedemption";
const CUSTOMER_WALLET_LEDGER = "CustomerWalletLedger";
const COIN_REDEEM_BLOCK = 10000;
const MAX_KS = 100_000_000;
const SESSION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const TX_TTL_SECONDS = 300;
const MAX_TX_RETRIES = 5;

const text = (value) => (value == null ? "" : String(value));
const normalized = (value) => text(value).trim().toLowerCase();
const normalizedRole = (value) => {
  let role = normalized(value).replace(/[\s_-]/g, "");
  if (role.endsWith("role")) role = role.slice(0, -4);
  return role === "superadmin" || role === "superadministrator" ? "admin" : role;
};
const now = () => Date.now();
const hash = (value) => crypto.createHash("sha256").update(text(value)).digest("hex");
const stableId = (prefix, value) => hash(`${prefix}:${value}`).slice(0, 36);
const randomToken = () => crypto.randomBytes(48).toString("base64url");

function integer(value, name, min = 0, max = MAX_KS) {
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) {
    throw new ClientError(`${name} is invalid`, 400, "VALIDATION_ERROR");
  }
  return parsed;
}

function required(value, name, max = 2048) {
  const result = text(value).trim();
  if (!result || result.length > max) throw new ClientError(`${name} is invalid`, 400, "VALIDATION_ERROR");
  return result;
}

class ClientError extends Error {
  constructor(message, status = 400, code = "BAD_REQUEST") {
    super(message);
    this.status = status;
    this.publicCode = code;
  }
}

class AppwriteError extends Error {
  constructor(message, status, body) {
    super(message);
    this.status = status;
    this.body = body;
  }
}

// MINGALARPAR_CUSTOMER_NOTE_SCHEMA_SAFE_V1
// customerNote is additive. If a legacy/partially-migrated RideOrder schema rejects
// only this field, retry the same create once without the note instead of blocking
// every order creator. Once the schema exists, the first write persists the note.
function customerNoteSchemaMismatch(exception) {
  if (!(exception instanceof AppwriteError)) return false;
  if (![400, 422].includes(Number(exception.status || 0))) return false;
  const details = `${text(exception.message)} ${JSON.stringify(exception.body || {})}`.toLowerCase();
  if (!details.includes("customernote")) return false;
  return details.includes("unknown attribute") ||
    details.includes("invalid document structure") ||
    details.includes("attribute not found") ||
    details.includes("unknown field");
}

async function createOrderDocumentSchemaSafe(api, orderDocumentId, data) {
  try {
    await api.create(ORDERS, orderDocumentId, data);
    return { customerNotePersisted: Object.hasOwn(data, "customerNote") };
  } catch (exception) {
    if (!customerNoteSchemaMismatch(exception) || !Object.hasOwn(data, "customerNote")) throw exception;
    const fallbackData = { ...data };
    delete fallbackData.customerNote;
    await api.create(ORDERS, orderDocumentId, fallbackData);
    return { customerNotePersisted: false };
  }
}

function customerNoteFieldForOrder(customerPortalOrder, supplied) {
  if (!customerPortalOrder) return {};
  return { customerNote: text(supplied?.customerNote).trim().slice(0, 1000) };
}

function runtimeCredentials(req) {
  const endpoint = process.env.APPWRITE_FUNCTION_API_ENDPOINT;
  const project = process.env.APPWRITE_FUNCTION_PROJECT_ID;
  const key = process.env.APPWRITE_FUNCTION_API_KEY || req.headers["x-appwrite-key"];
  if (!endpoint || !project || !key) throw new Error("Function runtime credentials are missing");
  return { endpoint: endpoint.replace(/\/$/, ""), project, key };
}

function query(method, attribute, values) {
  const payload = { method };
  if (attribute !== undefined) payload.attribute = attribute;
  if (values !== undefined) payload.values = Array.isArray(values) ? values : [values];
  return JSON.stringify(payload);
}

class Api {
  constructor(credentials) {
    this.endpoint = credentials.endpoint;
    this.project = credentials.project;
    this.key = credentials.key;
  }

  async request(method, path, body, params = []) {
    const url = new URL(`${this.endpoint}${path}`);
    for (const [key, value] of params) url.searchParams.append(key, value);
    const response = await fetch(url, {
      method,
      headers: {
        "X-Appwrite-Project": this.project,
        "X-Appwrite-Key": this.key,
        "Content-Type": "application/json"
      },
      body: body === undefined ? undefined : JSON.stringify(body)
    });
    const raw = await response.text();
    let parsed = {};
    if (raw) {
      try { parsed = JSON.parse(raw); } catch { parsed = { message: raw }; }
    }
    if (!response.ok) {
      throw new AppwriteError(parsed.message || `Appwrite HTTP ${response.status}`, response.status, parsed);
    }
    return parsed;
  }

  list(collectionId, queries = [], total = false) {
    const params = queries.map((item) => ["queries[]", item]);
    params.push(["total", total ? "true" : "false"], ["ttl", "0"]);
    return this.request("GET", `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(collectionId)}/documents`, undefined, params);
  }

  get(collectionId, documentId, transactionId = "") {
    const params = [];
    if (transactionId) params.push(["transactionId", transactionId]);
    return this.request(
      "GET",
      `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(collectionId)}/documents/${encodeURIComponent(documentId)}`,
      undefined,
      params
    );
  }

  async maybeGet(collectionId, documentId) {
    try { return await this.get(collectionId, documentId); }
    catch (exception) { if (exception instanceof AppwriteError && exception.status === 404) return null; throw exception; }
  }

  create(collectionId, documentId, data, transactionId = "") {
    const body = { documentId, data };
    if (transactionId) body.transactionId = transactionId;
    return this.request("POST", `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(collectionId)}/documents`, body);
  }

  update(collectionId, documentId, data, transactionId = "") {
    const body = { data };
    if (transactionId) body.transactionId = transactionId;
    return this.request("PATCH", `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(collectionId)}/documents/${encodeURIComponent(documentId)}`, body);
  }

  delete(collectionId, documentId, transactionId = "") {
    const body = transactionId ? { transactionId } : undefined;
    return this.request(
      "DELETE",
      `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(collectionId)}/documents/${encodeURIComponent(documentId)}`,
      body
    );
  }

  storageFile(fileId) {
    return this.request("GET", `/storage/buckets/${encodeURIComponent(BUCKET_ID)}/files/${encodeURIComponent(fileId)}`);
  }

  createTransaction() { return this.request("POST", "/databases/transactions", { ttl: TX_TTL_SECONDS }); }
  stage(transactionId, operations) {
    return this.request("POST", `/databases/transactions/${encodeURIComponent(transactionId)}/operations`, { operations });
  }
  commit(transactionId) {
    return this.request("PATCH", `/databases/transactions/${encodeURIComponent(transactionId)}`, { commit: true });
  }
  rollback(transactionId) {
    return this.request("PATCH", `/databases/transactions/${encodeURIComponent(transactionId)}`, { rollback: true });
  }


  async uploadFile(bucketId, fileId, buffer, mime, extension) {
    const form = new FormData();
    form.append("fileId", fileId);
    form.append("file", new Blob([buffer], { type: mime }), `${fileId}.${extension}`);
    const response = await fetch(
      `${this.endpoint}/storage/buckets/${encodeURIComponent(bucketId)}/files`,
      {
        method: "POST",
        headers: {
          "X-Appwrite-Project": this.project,
          "X-Appwrite-Key": this.key
        },
        body: form
      }
    );
    const raw = await response.text();
    let parsed = {};
    if (raw) {
      try { parsed = JSON.parse(raw); } catch { parsed = { message: raw }; }
    }
    if (!response.ok) {
      throw new AppwriteError(parsed.message || `Appwrite HTTP ${response.status}`, response.status, parsed);
    }
    return parsed;
  }

  async deleteFile(bucketId, fileId) {
    const response = await fetch(
      `${this.endpoint}/storage/buckets/${encodeURIComponent(bucketId)}/files/${encodeURIComponent(fileId)}`,
      {
        method: "DELETE",
        headers: {
          "X-Appwrite-Project": this.project,
          "X-Appwrite-Key": this.key
        }
      }
    );
    if (response.status === 404) return;
    if (!response.ok) {
      const raw = await response.text();
      throw new AppwriteError(raw || `Appwrite HTTP ${response.status}`, response.status, {});
    }
  }

  publicFileView(bucketId, fileId) {
    if (!fileId) return "";
    return `${this.endpoint}/storage/buckets/${encodeURIComponent(bucketId)}/files/${encodeURIComponent(fileId)}/view?project=${encodeURIComponent(this.project)}`;
  }
}

async function exactlyOne(api, collectionId, field, value) {
  const result = await api.list(collectionId, [query("equal", field, [value]), query("limit", undefined, [2])]);
  if (result.documents.length !== 1) {
    throw new ClientError(`${collectionId}.${field} must identify one record`, 409, "IDENTITY_AMBIGUOUS");
  }
  return result.documents[0];
}

async function profileName(api, account) {
  const direct = text(account.driverName || account.name).trim();
  if (direct) return direct;
  const result = await api.list(DRIVERS, [query("equal", "phone", [text(account.phone)]), query("limit", undefined, [1])]);
  return text(result.documents[0]?.name).trim() || text(account.userId) || "User";
}

// MINGALARPAR_V140_EDITABLE_VEHICLE_CLASS_SCOPED_ONBOARDING
const MP_VEHICLE_CLASS_LOCKS = "VehicleClassLockV1";
// Replaced from the verified local count archive during preparation, never from a population-wide default.
const MP_V140_PROMPT_COHORT = Object.freeze([{"accountDocumentId":"6a9a7f9462b163cd779b","userId":"0004"},{"accountDocumentId":"6a9ba00c3dcca529b2e5","userId":"0062"}]);
function mpVehicleClassNormalize(value) {
  const v = text(value).trim().toUpperCase();
  if (v === "EV" || v === "FIELDER") return v;
  return v === "OTHER" || v === "OTHERS" ? "OTHERS" : "";
}
function mpVehicleIsDriver(actor) {
  return text(actor?.role).trim().toLowerCase().replace(/\s+/g, "") === "driver";
}
function mpVehiclePromptEnrolled(actor) {
  return mpVehicleIsDriver(actor) && MP_V140_PROMPT_COHORT.some(row =>
    row.accountDocumentId === text(actor.$id) && row.userId === text(actor.userId));
}
async function mpVehicleProfile(api, actor) {
  if (!mpVehicleIsDriver(actor)) return null;
  const phone = text(actor.phone).trim();
  if (!phone) return null;
  const result = await api.list("DriverProfile", [query("equal", "phone", [phone]), query("limit", undefined, [2])]);
  const docs = result.documents || [];
  if (docs.length > 1) throw new ClientError("Profile identity is ambiguous", 409, "PROFILE_IDENTITY_AMBIGUOUS");
  return docs[0] || null;
}
async function mpVehicleGetMaybe(api, collection, id, tx) {
  try { return await api.get(collection, id, tx); }
  catch (error) { if (error instanceof AppwriteError && error.status === 404) return null; throw error; }
}
function mpVehicleResolved(account, profile, lock) {
  const choices = ["EV", "FIELDER", "OTHERS"];
  if (lock) {
    if (text(lock.userAccountId) && text(lock.userAccountId) !== text(account.$id)) {
      throw new ClientError("Vehicle record owner mismatch", 409, "VEHICLE_CLASS_LOCK_OWNER_MISMATCH");
    }
    const vehicleClass = mpVehicleClassNormalize(lock.vehicleClass);
    if (!vehicleClass) throw new ClientError("Vehicle class record is invalid", 409, "VEHICLE_CLASS_LOCK_INVALID");
    return { locked: true, vehicleClass, conflict: false, promptRequired: false, editable: true, choices };
  }
  const rawA = text(account.vehicleClass).trim(), rawP = text(profile?.vehicleClass).trim();
  const a = mpVehicleClassNormalize(rawA), p = mpVehicleClassNormalize(rawP);
  const invalid = Boolean((rawA && !a) || (rawP && !p));
  const conflict = Boolean(a && p && a !== p);
  // An existing invalid/conflicting record is a review case, NOT a reason to re-onboard a completed user.
  const vehicleClass = invalid || conflict ? "" : a || p;
  return { locked: Boolean(vehicleClass), vehicleClass, conflict, invalid,
    promptRequired: !rawA && !rawP && mpVehiclePromptEnrolled(account), editable: !invalid && !conflict, choices };
}
function mpVehicleOp(action, collectionId, documentId, data) {
  return { action, databaseId: DATABASE_ID, collectionId, documentId, data };
}
async function mpVehicleTransaction(api, actor, body = null, setOnce = false) {
  const id = required(actor?.$id, "accountDocumentId", 128);
  if (body) {
    // This endpoint is always self-only, even for staff. Never use a body-supplied identity as the write target.
    for (const field of ["accountDocumentId", "userAccountId", "accountId", "targetAccountId"]) {
      if (body[field] != null && text(body[field]) !== id)
        throw new ClientError("Vehicle edit is self only", 403, "VEHICLE_CLASS_OWNER_MISMATCH");
    }
    if (body.userId != null && text(body.userId) !== text(actor.userId))
      throw new ClientError("Vehicle edit is self only", 403, "VEHICLE_CLASS_OWNER_MISMATCH");
  }
  const requested = body ? mpVehicleClassNormalize(body.vehicleClass) : "";
  if (body && !requested) throw new ClientError("EV, FIELDER or OTHERS is required", 400, "VEHICLE_CLASS_REQUIRED");
  if (body && !setOnce && !Object.prototype.hasOwnProperty.call(body, "expectedVehicleClass"))
    throw new ClientError("Reload the vehicle class before editing", 409, "VEHICLE_CLASS_STATE_CHANGED");
  const profileLookup = await mpVehicleProfile(api, actor);
  const transaction = await api.createTransaction();
  const tx = required(transaction?.$id, "transactionId", 128);
  let finished = false;
  try {
    const account = await api.get("UserAccount", id, tx);
    if (text(account.phone) !== text(actor.phone) || text(account.userId) !== text(actor.userId))
      throw new ClientError("Account identity changed", 409, "PROFILE_IDENTITY_AMBIGUOUS");
    const profile = profileLookup && mpVehicleIsDriver(account)
      ? await api.get("DriverProfile", profileLookup.$id, tx) : null;
    if (profile && text(profile.phone) !== text(account.phone))
      throw new ClientError("Profile identity changed", 409, "PROFILE_IDENTITY_AMBIGUOUS");
    const lock = await mpVehicleGetMaybe(api, MP_VEHICLE_CLASS_LOCKS, id, tx);
    const state = mpVehicleResolved(account, profile, lock);
    if (body && (state.conflict || state.invalid))
      throw new ClientError("Existing vehicle data needs review", 409, "VEHICLE_CLASS_CONFLICT");
    if (body && setOnce && state.locked && state.vehicleClass !== requested)
      throw new ClientError("Use Edit Profile to change the selection", 409, "VEHICLE_CLASS_LOCKED");
    if (body && !setOnce) {
      const expectedRaw = text(body.expectedVehicleClass).trim();
      const expected = mpVehicleClassNormalize(expectedRaw);
      if ((expectedRaw && !expected) || expected !== state.vehicleClass)
        throw new ClientError("Vehicle class changed; reload and try again", 409, "VEHICLE_CLASS_STATE_CHANGED");
    }
    const chosen = body ? requested : state.vehicleClass;
    if (!chosen) {
      await api.rollback(tx); finished = true;
      return state;
    }
    const needsWrite = Boolean(body && requested !== state.vehicleClass) || !lock ||
      mpVehicleClassNormalize(account.vehicleClass) !== chosen ||
      Boolean(profile && mpVehicleClassNormalize(profile.vehicleClass) !== chosen);
    if (needsWrite) {
      // Touch canonical+copies in ONE transaction. A stale state repair must conflict with a newer profile edit.
      const ops = [mpVehicleOp(lock ? "update" : "create", MP_VEHICLE_CLASS_LOCKS, id, lock ?
        { vehicleClass: chosen } : {
          userAccountId: id, userId: text(account.userId), phone: text(account.phone), vehicleClass: chosen,
          lockedAt: new Date().toISOString(), source: body ? (setOnce ? "ACCOUNT_SET_ONCE" : "PROFILE_EDIT_V140") : "ACCOUNT_STATE_ADOPT"
        }), mpVehicleOp("update", "UserAccount", id, { vehicleClass: chosen })];
      if (profile) ops.push(mpVehicleOp("update", "DriverProfile", profile.$id, { vehicleClass: chosen }));
      await api.stage(tx, ops);
      await api.commit(tx); finished = true;
      // Never report a successful edit from local variables alone.
      const canonical = await api.get(MP_VEHICLE_CLASS_LOCKS, id);
      const after = await api.get("UserAccount", id);
      const afterProfile = profile ? await api.get("DriverProfile", profile.$id) : null;
      if (mpVehicleClassNormalize(canonical.vehicleClass) !== chosen ||
          mpVehicleClassNormalize(after.vehicleClass) !== chosen ||
          (afterProfile && mpVehicleClassNormalize(afterProfile.vehicleClass) !== chosen))
        throw new ClientError("Vehicle selection changed during verification; reload", 409, "VEHICLE_CLASS_STATE_CHANGED");
    } else { await api.rollback(tx); finished = true; }
    return { locked: true, vehicleClass: chosen, conflict: false, promptRequired: false, editable: true,
      choices: ["EV", "FIELDER", "OTHERS"], idempotent: Boolean(body && state.vehicleClass === chosen) };
  } catch (error) {
    if (!finished) { try { await api.rollback(tx); } catch {} }
    throw error;
  }
}
async function mpVehicleClassState(api, actor) { return mpVehicleTransaction(api, actor); }
async function mpVehicleClassSetOnce(api, actor, body) { return mpVehicleTransaction(api, actor, body, true); }
async function mpVehicleClassUpdate(api, actor, body) { return mpVehicleTransaction(api, actor, body, false); }
async function mpVehicleRequireOperationalClass(api, actor, action) {
  if (["PROFILE_VEHICLE_CLASS_STATE", "PROFILE_VEHICLE_CLASS_SET_ONCE", "PROFILE_VEHICLE_CLASS_UPDATE"].includes(action)) return;
  // Only the two audited missing Drivers are in the mandatory-onboarding cohort. No population-wide re-prompt.
  if (!mpVehiclePromptEnrolled(actor)) return;
  const state = await mpVehicleClassState(api, actor);
  if (state.promptRequired) throw new ClientError("EV / Fielder / Others တစ်ခုရွေးပါ။", 428, "VEHICLE_CLASS_SETUP_REQUIRED");
  if (state.conflict || state.invalid) throw new ClientError("Vehicle class data needs review", 409, "VEHICLE_CLASS_CONFLICT");
}

function hasRole(actor, allowed) {
  if (!allowed.includes(normalizedRole(actor.role))) {
    throw new ClientError("You do not have permission for this operation", 403, "ROLE_FORBIDDEN");
  }
}

// CALLMETAXI_DYNAMIC_GUIDE_TERMS_V1
const GUIDE_SECTIONS = new Set(["usage", "terms"]);
const GUIDE_CONTENT_MAX_CHARS = 50_000;

function guideSection(value) {
  const section = normalized(value);
  if (!GUIDE_SECTIONS.has(section)) {
    throw new ClientError("Guide section is invalid", 400, "GUIDE_SECTION_INVALID");
  }
  return section;
}

function guideContentInput(value) {
  const content = text(value).replaceAll("\r\n", "\n").trim();
  if (!content || content.length > GUIDE_CONTENT_MAX_CHARS) {
    throw new ClientError(
      `Guide content must contain 1 to ${GUIDE_CONTENT_MAX_CHARS} characters`,
      400,
      "GUIDE_CONTENT_INVALID"
    );
  }
  return content;
}

function guideContentView(document) {
  return {
    section: guideSection(document?.section || document?.$id),
    content: text(document?.content),
    version: integer(Number(document?.version || 0), "Guide version", 1, Number.MAX_SAFE_INTEGER),
    updatedAt: integer(Number(document?.updatedAt || 0), "Guide updatedAt", 0, Number.MAX_SAFE_INTEGER),
    updatedBy: text(document?.updatedBy),
    updatedByRole: text(document?.updatedByRole)
  };
}

async function publicGuideTerms(api) {
  const [usage, terms] = await Promise.all([
    api.get(GUIDE_CONTENT, "usage"),
    api.get(GUIDE_CONTENT, "terms")
  ]);
  return {
    schemaVersion: 1,
    usage: guideContentView(usage),
    terms: guideContentView(terms)
  };
}

async function updateGuideTerms(api, actor, body) {
  const section = guideSection(body.section);
  hasRole(actor, section === "terms" ? ["admin", "superadmin"] : ["admin", "superadmin", "monitor"]);
  const content = guideContentInput(body.content);
  const expectedVersion = integer(
    Number(body.expectedVersion),
    "expectedVersion",
    1,
    Number.MAX_SAFE_INTEGER
  );
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  try {
    const current = await api.get(GUIDE_CONTENT, section, transactionId);
    const currentVersion = integer(
      Number(current?.version || 0),
      "Guide version",
      1,
      Number.MAX_SAFE_INTEGER
    );
    if (currentVersion !== expectedVersion) {
      throw new ClientError(
        "Content changed on another device. Reload and edit the latest version.",
        409,
        "GUIDE_VERSION_CONFLICT"
      );
    }
    await api.update(
      GUIDE_CONTENT,
      section,
      {
        content,
        version: currentVersion + 1,
        updatedAt: now(),
        updatedBy: text(actor.userId).trim() || text(actor.phone).trim(),
        updatedByRole: text(actor.role).trim()
      },
      transactionId
    );
    await api.commit(transactionId);
    committed = true;
    return guideContentView(await api.get(GUIDE_CONTENT, section));
  } finally {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
  }
}

// CALLMETAXI_DYNAMIC_USAGE_SECTIONS_IMAGES_V2
const GUIDE_USAGE_TITLE_MAX_CHARS = 160;
const GUIDE_USAGE_BODY_MAX_CHARS = 20_000;
const GUIDE_USAGE_PAGE_MAX = 25;
const GUIDE_USAGE_IMAGE_MAX_BYTES = 420 * 1024;
const GUIDE_USAGE_IMAGE_MAX_EDGE = 1600;

function guideUsageText(value, name, max) {
  const result = text(value).replaceAll("\r\n", "\n").trim();
  if (!result || result.length > max) {
    throw new ClientError(`${name} must contain 1 to ${max} characters`, 400, "GUIDE_USAGE_TEXT_INVALID");
  }
  return result;
}

function guideUsageVersion(value) {
  return integer(Number(value), "expectedVersion", 1, Number.MAX_SAFE_INTEGER);
}

function guideUsageId(value) {
  return required(value, "sectionId", 36);
}

function jpegDimensions(buffer) {
  if (!Buffer.isBuffer(buffer) || buffer.length < 4 || buffer[0] !== 0xff || buffer[1] !== 0xd8) {
    throw new ClientError("Guide image must be a valid JPEG", 400, "GUIDE_IMAGE_INVALID");
  }
  const sizeMarkers = new Set([0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf]);
  let offset = 2;
  while (offset + 3 < buffer.length) {
    if (buffer[offset] !== 0xff) { offset += 1; continue; }
    while (offset < buffer.length && buffer[offset] === 0xff) offset += 1;
    if (offset >= buffer.length) break;
    const marker = buffer[offset++];
    if (marker === 0xd8 || marker === 0xd9) continue;
    if (marker === 0xda) break;
    if (offset + 1 >= buffer.length) break;
    const length = buffer.readUInt16BE(offset);
    if (length < 2 || offset + length > buffer.length) break;
    if (sizeMarkers.has(marker)) {
      if (length < 7) break;
      return {
        width: buffer.readUInt16BE(offset + 5),
        height: buffer.readUInt16BE(offset + 3)
      };
    }
    offset += length;
  }
  throw new ClientError("Guide image dimensions are invalid", 400, "GUIDE_IMAGE_INVALID");
}

function guideUsageImageInput(body) {
  const mime = normalized(body?.imageMime);
  const base64 = text(body?.imageBase64).trim();
  if (mime !== "image/jpeg" || !base64 || base64.length > 600_000 || !/^[A-Za-z0-9+/]+={0,2}$/.test(base64)) {
    throw new ClientError("Guide image must be a compressed JPEG", 400, "GUIDE_IMAGE_INVALID");
  }
  if (base64.length % 4 !== 0) {
    throw new ClientError("Guide image base64 is invalid", 400, "GUIDE_IMAGE_INVALID");
  }
  const buffer = Buffer.from(base64, "base64");
  if (buffer.toString("base64") !== base64) {
    throw new ClientError("Guide image base64 is invalid", 400, "GUIDE_IMAGE_INVALID");
  }
  if (!buffer.length || buffer.length > GUIDE_USAGE_IMAGE_MAX_BYTES) {
    throw new ClientError(`Guide image must not exceed ${GUIDE_USAGE_IMAGE_MAX_BYTES} bytes`, 400, "GUIDE_IMAGE_TOO_LARGE");
  }
  const dimensions = jpegDimensions(buffer);
  if (
    dimensions.width < 1 || dimensions.height < 1 ||
    dimensions.width > GUIDE_USAGE_IMAGE_MAX_EDGE || dimensions.height > GUIDE_USAGE_IMAGE_MAX_EDGE
  ) {
    throw new ClientError(`Guide image edges must not exceed ${GUIDE_USAGE_IMAGE_MAX_EDGE}px`, 400, "GUIDE_IMAGE_DIMENSIONS_INVALID");
  }
  const clientWidth = integer(Number(body?.imageWidth), "imageWidth", 1, GUIDE_USAGE_IMAGE_MAX_EDGE);
  const clientHeight = integer(Number(body?.imageHeight), "imageHeight", 1, GUIDE_USAGE_IMAGE_MAX_EDGE);
  if (clientWidth !== dimensions.width || clientHeight !== dimensions.height) {
    throw new ClientError("Guide image dimensions do not match the JPEG", 400, "GUIDE_IMAGE_DIMENSIONS_INVALID");
  }
  return { buffer, mime: "image/jpeg", extension: "jpg", ...dimensions };
}

function guideUsageImageMode(value) {
  const mode = text(value || "KEEP").trim().toUpperCase();
  if (!["KEEP", "REMOVE", "REPLACE"].includes(mode)) {
    throw new ClientError("imageMode is invalid", 400, "GUIDE_IMAGE_MODE_INVALID");
  }
  return mode;
}

function guideUsageDocumentVersion(document) {
  return integer(Number(document?.version || 0), "Guide usage version", 1, Number.MAX_SAFE_INTEGER);
}

function guideUsageSectionView(api, document) {
  const imageFileId = text(document?.imageFileId).trim();
  return {
    id: required(document?.$id, "Guide usage section id", 36),
    title: guideUsageText(document?.title, "Guide usage title", GUIDE_USAGE_TITLE_MAX_CHARS),
    body: guideUsageText(document?.body, "Guide usage body", GUIDE_USAGE_BODY_MAX_CHARS),
    imageFileId,
    imageUrl: imageFileId ? api.publicFileView(GUIDE_USAGE_IMAGES, imageFileId) : "",
    imageWidth: integer(Number(document?.imageWidth || 0), "Guide image width", 0, GUIDE_USAGE_IMAGE_MAX_EDGE),
    imageHeight: integer(Number(document?.imageHeight || 0), "Guide image height", 0, GUIDE_USAGE_IMAGE_MAX_EDGE),
    sortOrder: integer(Number(document?.sortOrder), "Guide usage sortOrder", 1, Number.MAX_SAFE_INTEGER),
    version: guideUsageDocumentVersion(document)
  };
}

async function publicGuideUsageList(api, body) {
  const limit = integer(Number(body?.limit || GUIDE_USAGE_PAGE_MAX), "limit", 1, GUIDE_USAGE_PAGE_MAX);
  const cursor = text(body?.cursor).trim();
  if (cursor.length > 36) throw new ClientError("cursor is invalid", 400, "GUIDE_USAGE_CURSOR_INVALID");
  const queries = [
    query("orderAsc", "sortOrder"),
    query("limit", undefined, [limit + 1])
  ];
  if (cursor) queries.push(query("cursorAfter", undefined, [cursor]));
  const page = await api.list(GUIDE_USAGE_SECTIONS, queries);
  const documents = Array.isArray(page?.documents) ? page.documents : [];
  const visible = documents.slice(0, limit);
  return {
    schemaVersion: 2,
    sections: visible.map((document) => guideUsageSectionView(api, document)),
    nextCursor: documents.length > limit ? text(visible.at(-1)?.$id) : ""
  };
}

async function guideUsageHealthState(api) {
  const [sections, bucket] = await Promise.all([
    api.list(GUIDE_USAGE_SECTIONS, [query("limit", undefined, [1])]),
    api.request("GET", `/storage/buckets/${encodeURIComponent(GUIDE_USAGE_IMAGES)}`)
  ]);
  if (text(bucket?.$id) !== GUIDE_USAGE_IMAGES || !Array.isArray(sections?.documents)) {
    throw new Error("Guide usage V2 resources are unavailable");
  }
  return { guideUsageResourcesReady: true };
}

function guideUsageAudit(actor) {
  return {
    updatedAt: now(),
    updatedBy: text(actor.userId).trim() || text(actor.phone).trim(),
    updatedByRole: text(actor.role).trim()
  };
}

async function createGuideUsageSection(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const title = guideUsageText(body?.title, "Guide usage title", GUIDE_USAGE_TITLE_MAX_CHARS);
  const sectionBody = guideUsageText(body?.body, "Guide usage body", GUIDE_USAGE_BODY_MAX_CHARS);
  const hasImage = text(body?.imageBase64).trim() !== "";
  const image = hasImage ? guideUsageImageInput(body) : null;
  const sectionId = stableId("guide-usage-section", randomToken());
  const imageFileId = image ? stableId("guide-usage-image", `${sectionId}:${randomToken()}`) : "";
  let imageUploaded = false;
  let transactionId = "";
  let committed = false;
  try {
    if (image) {
      await api.uploadFile(GUIDE_USAGE_IMAGES, imageFileId, image.buffer, image.mime, image.extension);
      imageUploaded = true;
    }
    const transaction = await api.createTransaction();
    transactionId = required(transaction?.$id, "transactionId", 128);
    const latest = await api.list(
      GUIDE_USAGE_SECTIONS,
      [query("orderDesc", "sortOrder"), query("limit", undefined, [1])],
      false,
      transactionId
    );
    const maximum = Number(latest?.documents?.[0]?.sortOrder || 0);
    const candidate = now() * 1000 + crypto.randomInt(0, 1000);
    const sortOrder = Math.max(candidate, Number.isSafeInteger(maximum) ? maximum + 1000 : 1);
    const timestamp = now();
    await api.create(
      GUIDE_USAGE_SECTIONS,
      sectionId,
      {
        title,
        body: sectionBody,
        imageFileId,
        imageMime: image?.mime || "",
        imageWidth: image?.width || 0,
        imageHeight: image?.height || 0,
        sortOrder,
        version: 1,
        createdAt: timestamp,
        ...guideUsageAudit(actor)
      },
      transactionId
    );
    await api.commit(transactionId);
    committed = true;
    return guideUsageSectionView(api, await api.get(GUIDE_USAGE_SECTIONS, sectionId));
  } finally {
    if (transactionId && !committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    if (imageUploaded && !committed) {
      try { await api.deleteFile(GUIDE_USAGE_IMAGES, imageFileId); } catch {}
    }
  }
}

async function updateGuideUsageSection(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const sectionId = guideUsageId(body?.sectionId);
  const expectedVersion = guideUsageVersion(body?.expectedVersion);
  const title = guideUsageText(body?.title, "Guide usage title", GUIDE_USAGE_TITLE_MAX_CHARS);
  const sectionBody = guideUsageText(body?.body, "Guide usage body", GUIDE_USAGE_BODY_MAX_CHARS);
  const imageMode = guideUsageImageMode(body?.imageMode);
  const image = imageMode === "REPLACE" ? guideUsageImageInput(body) : null;
  if (imageMode !== "REPLACE" && text(body?.imageBase64).trim()) {
    throw new ClientError("Image data is allowed only in REPLACE mode", 400, "GUIDE_IMAGE_MODE_INVALID");
  }
  const replacementFileId = image ? stableId("guide-usage-image", `${sectionId}:${randomToken()}`) : "";
  let replacementUploaded = false;
  let transactionId = "";
  let committed = false;
  let previousFileId = "";
  try {
    if (image) {
      await api.uploadFile(GUIDE_USAGE_IMAGES, replacementFileId, image.buffer, image.mime, image.extension);
      replacementUploaded = true;
    }
    const transaction = await api.createTransaction();
    transactionId = required(transaction?.$id, "transactionId", 128);
    const current = await api.get(GUIDE_USAGE_SECTIONS, sectionId, transactionId);
    const currentVersion = guideUsageDocumentVersion(current);
    if (currentVersion !== expectedVersion) {
      throw new ClientError("Section changed on another device. Reload and edit the latest version.", 409, "GUIDE_USAGE_VERSION_CONFLICT");
    }
    previousFileId = text(current?.imageFileId).trim();
    const imagePatch = imageMode === "KEEP" ? {} : imageMode === "REMOVE" ? {
      imageFileId: "", imageMime: "", imageWidth: 0, imageHeight: 0
    } : {
      imageFileId: replacementFileId,
      imageMime: image.mime,
      imageWidth: image.width,
      imageHeight: image.height
    };
    await api.update(
      GUIDE_USAGE_SECTIONS,
      sectionId,
      {
        title,
        body: sectionBody,
        ...imagePatch,
        version: currentVersion + 1,
        ...guideUsageAudit(actor)
      },
      transactionId
    );
    await api.commit(transactionId);
    committed = true;
    if (previousFileId && imageMode !== "KEEP" && previousFileId !== replacementFileId) {
      try { await api.deleteFile(GUIDE_USAGE_IMAGES, previousFileId); } catch {}
    }
    return guideUsageSectionView(api, await api.get(GUIDE_USAGE_SECTIONS, sectionId));
  } finally {
    if (transactionId && !committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    if (replacementUploaded && !committed) {
      try { await api.deleteFile(GUIDE_USAGE_IMAGES, replacementFileId); } catch {}
    }
  }
}

async function moveGuideUsageSection(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const sectionId = guideUsageId(body?.sectionId);
  const expectedVersion = guideUsageVersion(body?.expectedVersion);
  const direction = text(body?.direction).trim().toUpperCase();
  if (!["UP", "DOWN"].includes(direction)) {
    throw new ClientError("direction is invalid", 400, "GUIDE_USAGE_DIRECTION_INVALID");
  }
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  try {
    const current = await api.get(GUIDE_USAGE_SECTIONS, sectionId, transactionId);
    const currentVersion = guideUsageDocumentVersion(current);
    if (currentVersion !== expectedVersion) {
      throw new ClientError("Section changed on another device. Reload and try again.", 409, "GUIDE_USAGE_VERSION_CONFLICT");
    }
    const currentSort = integer(Number(current?.sortOrder), "Guide usage sortOrder", 1, Number.MAX_SAFE_INTEGER);
    const neighborQuery = direction === "UP" ? [
      query("lessThan", "sortOrder", [currentSort]),
      query("orderDesc", "sortOrder"),
      query("limit", undefined, [1])
    ] : [
      query("greaterThan", "sortOrder", [currentSort]),
      query("orderAsc", "sortOrder"),
      query("limit", undefined, [1])
    ];
    const result = await api.list(GUIDE_USAGE_SECTIONS, neighborQuery, false, transactionId);
    const neighbor = result?.documents?.[0];
    if (!neighbor) {
      await api.rollback(transactionId);
      committed = true;
      return { moved: false, section: guideUsageSectionView(api, current) };
    }
    const neighborSort = integer(Number(neighbor.sortOrder), "Guide usage neighbor sortOrder", 1, Number.MAX_SAFE_INTEGER);
    const audit = guideUsageAudit(actor);
    await api.update(
      GUIDE_USAGE_SECTIONS,
      sectionId,
      { sortOrder: neighborSort, version: currentVersion + 1, ...audit },
      transactionId
    );
    await api.update(
      GUIDE_USAGE_SECTIONS,
      required(neighbor.$id, "Guide usage neighbor id", 36),
      { sortOrder: currentSort, version: guideUsageDocumentVersion(neighbor) + 1, ...audit },
      transactionId
    );
    await api.commit(transactionId);
    committed = true;
    return { moved: true };
  } finally {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
  }
}

async function deleteGuideUsageSection(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const sectionId = guideUsageId(body?.sectionId);
  const expectedVersion = guideUsageVersion(body?.expectedVersion);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  let imageFileId = "";
  try {
    const current = await api.get(GUIDE_USAGE_SECTIONS, sectionId, transactionId);
    if (guideUsageDocumentVersion(current) !== expectedVersion) {
      throw new ClientError("Section changed on another device. Reload and try again.", 409, "GUIDE_USAGE_VERSION_CONFLICT");
    }
    imageFileId = text(current?.imageFileId).trim();
    await api.delete(GUIDE_USAGE_SECTIONS, sectionId, transactionId);
    await api.commit(transactionId);
    committed = true;
    if (imageFileId) {
      try { await api.deleteFile(GUIDE_USAGE_IMAGES, imageFileId); } catch {}
    }
    return { deleted: true, sectionId };
  } finally {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
  }
}

async function issueSession(api, body) {
  const phone = required(body.phone, "phone", 32);
  const passcodeProof = required(body.passcodeProof, "passcodeProof", 256);
  const deviceId = required(body.deviceId, "deviceId", 512);
  // CALLMETAXI_CUSTOMER_MANUAL_NEW_LOGIN_WINS_V1_SERVER
  const allowDeviceTakeover = body.allowDeviceTakeover === true;
  const account = await canonicalAuthAccount(api, phone, passcodeProof);
  if(normalizedRole(account.role)!=="customer") return issueOperatorSession(api,body);
  if (text(account.passcode) !== passcodeProof) throw new ClientError("Login proof is invalid", 401, "AUTH_FAILED");
  await finalFreezeDeleteExpiredSessionsForAccount(api, account.$id);
  // CALLMETAXI_SESSION_STALE_DEVICE_SELF_HEAL_V1
  // A different currentDeviceId blocks only when that server device still
  // owns a live unrevoked session. A stale lock is self-healed after the
  // already-verified passcode proof; genuine other-device activity stays blocked.
  let currentDeviceId = text(account.currentDeviceId).trim();
  if (normalizedRole(account.role) === "customer" && currentDeviceId && currentDeviceId !== deviceId) {
    // CALLMETAXI_CUSTOMER_SESSION_COLLECTION_ROOTFIX_V1_3_SHADOW
    const legacyShadowId = text(account.legacyUserAccountId).trim();
    const shadow = legacyShadowId ? await api.maybeGet(USERS, legacyShadowId) : null;
    if (shadow && text(shadow.currentDeviceId).trim() === deviceId) {
      await api.update(CUSTOMERS, account.$id, {currentDeviceId: deviceId, updatedAt: now()});
      currentDeviceId = deviceId;
    }
  }
  let bindCurrentDevice = !currentDeviceId;
  if (currentDeviceId && currentDeviceId !== deviceId) {
    const activeSessionCollection = normalizedRole(account.role) === "customer" ? CUSTOMER_SESSIONS : SESSIONS;
    const activeSessionPage = await api.list(activeSessionCollection, [
      query("equal", "accountDocumentId", [account.$id]),
      query("equal", "revoked", [false]),
      query("limit", undefined, [500])
    ]);
    const activeSessions = activeSessionPage.documents || [];
    if (Number(activeSessionPage.total || activeSessions.length) > activeSessions.length) {
      throw new ClientError("Session state is too large to verify safely", 409, "SESSION_STATE_AMBIGUOUS");
    }
    const authoritativeDeviceHash = hash(currentDeviceId);
    const currentDeviceStillActive = activeSessions.some((session) =>
      session.revoked !== true &&
      Number(session.expiresAt || 0) > now() &&
      text(session.deviceIdHash).trim() === authoritativeDeviceHash
    );
    if (currentDeviceStillActive && !allowDeviceTakeover) {
      throw new ClientError("This account is active on another device", 409, "DEVICE_MISMATCH");
    }
    bindCurrentDevice = true;
  }
  if (Number(account.bannedUntil || 0) > now()) throw new ClientError("Account is temporarily suspended", 403, "ACCOUNT_BANNED");

  const token = randomToken();
  const tokenHash = hash(token);
  const issuedAt = now();
  const expiresAt = issuedAt + SESSION_TTL_MS;
  const documentId = stableId("session", tokenHash);
    const sessionData = {
    tokenHash,
    accountDocumentId: account.$id,
    userId: text(account.userId),
    phone: text(account.phone),
    role: text(account.role),
    deviceIdHash: hash(deviceId),
    issuedAt,
    expiresAt,
    revoked: false
  };
  const sessionOperations = [];
  if (bindCurrentDevice) {
    sessionOperations.push({
      action: "update",
      databaseId: DATABASE_ID,
      // CALLMETAXI_CUSTOMER_SESSION_COLLECTION_ROOTFIX_V1_3_DEVICE_WRITE
    collectionId: normalizedRole(account.role) === "customer" ? CUSTOMERS : USERS,
      documentId: account.$id,
      data: { currentDeviceId: deviceId }
    });
  }
  sessionOperations.push({
    action: "create",
    databaseId: DATABASE_ID,
    collectionId: normalizedRole(account.role) === "customer" ? CUSTOMER_SESSIONS : SESSIONS,
    documentId,
    data: sessionData
  });
  await runTransaction(api, async () => sessionOperations);
  return {
    sessionToken: token,
    expiresAt,
    account: {
      accountDocumentId: account.$id,
      userId: text(account.userId),
      phone: text(account.phone),
      role: text(account.role),
      name: normalizedRole(account.role) === "customer" ? text(account.name) : await profileName(api, account)
    }
  };
}

async function actorFromSession(api, body) {
  const token = required(body.sessionToken, "sessionToken", 512);
  const tokenHash = hash(token);
  const customerResult = await api.list(CUSTOMER_SESSIONS, [query("equal", "tokenHash", [tokenHash]), query("limit", undefined, [2])]);
  const legacyResult = await api.list(SESSIONS, [query("equal", "tokenHash", [tokenHash]), query("limit", undefined, [2])]);
  const candidates = [];
  for (const session of customerResult.documents || []) {
    candidates.push({ session, sessionCollection: CUSTOMER_SESSIONS });
  }
  for (const session of legacyResult.documents || []) {
    candidates.push({ session, sessionCollection: SESSIONS });
  }
  if (candidates.length !== 1) throw new ClientError("Session is invalid", 401, "SESSION_INVALID");
  const { session, sessionCollection } = candidates[0];
  if (session.revoked === true || Number(session.expiresAt || 0) <= now()) {
    throw new ClientError("Session has expired", 401, "SESSION_EXPIRED");
  }
  const account = await canonicalSessionAccount(api, session);
  if (text(account.userId) !== text(session.userId) || text(account.phone) !== text(session.phone)) {
    throw new ClientError("Session identity no longer matches", 401, "SESSION_STALE");
  }
  // CALLME_SESSION_DEVICE_FENCE_V1
  if (text(session.deviceIdHash) && text(account.currentDeviceId) &&
      hash(text(account.currentDeviceId)) !== text(session.deviceIdHash)) {
    throw new ClientError("Session device no longer matches", 401, "SESSION_STALE");
  }
  if (normalizedRole(account.role) !== normalizedRole(session.role)) {
    throw new ClientError("Session role changed; log in again", 401, "SESSION_ROLE_CHANGED");
  }
  // CALLMETAXI_SESSION_DEVICE_AUTHORITY_V1
  // A token from a previous logical device becomes invalid immediately when
  // UserAccount.currentDeviceId is re-bound by a successful session issue.
  const authoritativeDeviceId = text(account.currentDeviceId).trim();
  if (authoritativeDeviceId && text(session.deviceIdHash).trim() !== hash(authoritativeDeviceId)) {
    throw new ClientError("Session device changed; log in again", 401, "SESSION_DEVICE_CHANGED");
  }
  if (Number(account.bannedUntil || 0) > now()) throw new ClientError("Account is temporarily suspended", 403, "ACCOUNT_BANNED");
  return { ...account, name: normalizedRole(account.role)==="customer"?text(account.name):await profileName(api, account), sessionDocumentId: session.$id, sessionCollection };
}

async function logoutSession(api, actor) {
  const sessionCollection = text(actor?.sessionCollection).trim() || SESSIONS;
  await api.update(sessionCollection, actor.sessionDocumentId, { revoked: true });
  return { loggedOut: true };
}

/**
 * CALLMETAXI_ACTIVE_USERS_V43
 *
 * Active Users are deliberately separate from Active Taxis.
 *
 * Security:
 * - Session documents remain server-only and are never exposed through client Realtime.
 * - The supplied V39 token is resolved to its deterministic session document ID.
 * - Revoked/expired tokens are rejected with the same public session codes understood
 *   by V39BusinessApi, so the Android client can refresh an expired token once.
 *
 * Efficiency:
 * - One session read validates the caller.
 * - One no-op-safe session update refreshes Appwrite's $updatedAt heartbeat.
 * - One bounded, newest-first session scan computes distinct active userIds.
 * - Android calls this only in foreground/resume and then every 5 minutes.
 */
// CALLMETAXI_V44_ACTIVE_USERS_READ_OPTIMIZATION
// Preserve the V43 public contract (5m Android heartbeat / 7m active window),
// but do not make every caller pay to read the whole historical session set.
const ACTIVE_USER_WINDOW_MS = 7 * 60 * 1000;
const ACTIVE_USER_SCAN_LIMIT = 1000;
const ACTIVE_USER_SUMMARY_ID = "v44_active_users_summary";
const ACTIVE_USER_SUMMARY_TTL_MS = 30 * 1000;

async function activeUsers(api, body) {
  const token = required(body.sessionToken, "sessionToken", 512);
  const tokenHash = hash(token);
  const sessionId = stableId("session", tokenHash);
  const session = await api.maybeGet(SESSIONS, sessionId);

  if (!session || text(session.tokenHash) !== tokenHash) {
    throw new ClientError("Session is invalid", 401, "SESSION_INVALID");
  }

  const timestamp = now();
  if (session.revoked === true || Number(session.expiresAt || 0) <= timestamp) {
    throw new ClientError("Session has expired", 401, "SESSION_EXPIRED");
  }

  const cutoff = timestamp - ACTIVE_USER_WINDOW_MS;
  const previousHeartbeatAt = Date.parse(text(session.$updatedAt));
  const wasActiveBeforeHeartbeat =
    Number.isFinite(previousHeartbeatAt) &&
    previousHeartbeatAt >= cutoff &&
    session.revoked !== true &&
    Number(session.expiresAt || 0) > timestamp;

  // Existing V43 heartbeat semantics are intentionally preserved.
  await api.update(SESSIONS, session.$id, { revoked: false });

  // Shared 30-second materialized count: this changes neither the Android 5m
  // heartbeat nor the backend 7m membership window. A newly active caller forces
  // an immediate recount so joins are not delayed by the summary TTL.
  const summary = await api.maybeGet("SystemCounters", ACTIVE_USER_SUMMARY_ID);
  if (wasActiveBeforeHeartbeat && summary) {
    const summaryUpdatedAt = Date.parse(text(summary.$updatedAt));
    if (
      Number.isFinite(summaryUpdatedAt) &&
      text(summary.counterName) === ACTIVE_USER_SUMMARY_ID &&
      timestamp - summaryUpdatedAt >= 0 &&
      timestamp - summaryUpdatedAt < ACTIVE_USER_SUMMARY_TTL_MS
    ) {
      return {
        activeUsers: Math.max(0, Number(summary.count || 0)),
        sampledAt: timestamp,
        activeWindowMs: ACTIVE_USER_WINDOW_MS
      };
    }
  }

  const cutoffIso = new Date(cutoff).toISOString();
  const result = await api.list(
    SESSIONS,
    [
      // The critical V44 change: filter before rows leave Appwrite.
      query("equal", "revoked", [false]),
      query("greaterThan", "$updatedAt", [cutoffIso]),
      query("orderDesc", "$updatedAt"),
      query("limit", undefined, [ACTIVE_USER_SCAN_LIMIT])
    ],
    false
  );

  const userIds = new Set();
  for (const item of result.documents || []) {
    // Keep V43 defense-in-depth checks even though the query already removes
    // revoked/out-of-window rows.
    if (item.revoked === true) continue;
    if (Number(item.expiresAt || 0) <= timestamp) continue;

    const updatedAt = Date.parse(text(item.$updatedAt));
    if (!Number.isFinite(updatedAt) || updatedAt < cutoff) continue;

    const userId = text(item.userId).trim();
    if (userId) userIds.add(userId);
  }

  const activeUsers = userIds.size;
  const summaryData = {
    counterName: ACTIVE_USER_SUMMARY_ID,
    count: activeUsers
  };

  // Cache write is best-effort. A race between cold Function instances must
  // never make ACTIVE_USERS fail; the freshly computed count remains authoritative.
  try {
    if (summary) await api.update("SystemCounters", ACTIVE_USER_SUMMARY_ID, summaryData);
    else await api.create("SystemCounters", ACTIVE_USER_SUMMARY_ID, summaryData);
  } catch (_) {}

  return {
    activeUsers,
    sampledAt: timestamp,
    activeWindowMs: ACTIVE_USER_WINDOW_MS
  };
}

function operationHash(actor, action, operationKey) {
  return hash(`${actor.$id}:${action}:${required(operationKey, "operationKey", 256)}`);
}

async function completedOperation(api, operationId) {
  const existing = await api.maybeGet(FINANCE_OPS, operationId);
  return existing && normalized(existing.status) === "completed" ? existing : null;
}

function financeOperationData({ operationKeyHash, operationType, actor, target, amount = 0, referenceId = "", status = "COMPLETED", errorCode = "" }) {
  return {
    operationKeyHash,
    operationType,
    status,
    actorAccountId: actor?.$id || "",
    actorUserId: text(actor?.userId),
    targetAccountId: target?.$id || "",
    targetUserId: text(target?.userId),
    amount,
    referenceId,
    errorCode,
    createdAt: now(),
    completedAt: normalized(status) === "completed" ? now() : 0
  };
}

async function runTransaction(api, buildOperations) {
  let lastError;
  for (let attempt = 0; attempt < MAX_TX_RETRIES; attempt += 1) {
    const transaction = await api.createTransaction();
    try {
      const operations = await buildOperations(attempt);
      if (!Array.isArray(operations) || operations.length === 0) {
        await api.rollback(transaction.$id);
        return [];
      }
      await api.stage(transaction.$id, operations);
      await api.commit(transaction.$id);
      return operations;
    } catch (exception) {
      lastError = exception;
      try { await api.rollback(transaction.$id); } catch {}
      if (!(exception instanceof AppwriteError) || exception.status !== 409 || attempt + 1 >= MAX_TX_RETRIES) throw exception;
    }
  }
  throw lastError || new Error("Transaction failed");
}

function prefixFor(source, mode) {
  const sourceKey = normalized(source);
  const modeKey = normalized(mode);
  const customer = sourceKey === "customer" || sourceKey === "customerapp";
  const app = sourceKey === "app";
  const distance = sourceKey === "distance" || sourceKey === "d";
  const manual = sourceKey === "manual" || sourceKey === "man";
  const meter = modeKey === "meter" || modeKey === "m";
  const dong = modeKey === "dong" || modeKey === "fixed" || modeKey === "d";
  if (customer) return "App-C";
  if ((!app && !distance && !manual) || (!meter && !dong)) throw new ClientError("Order ID source/mode is invalid", 400, "ORDER_ID_TYPE_INVALID");
  if (distance) return `Dis-${dong ? "D" : "M"}`;
  return `${manual ? "Man" : "App"}-${dong ? "D" : "M"}`;
}

function yangonDayKey(epochMs = now()) {
  const yangonMs = Number(epochMs) + (6 * 60 + 30) * 60 * 1000;
  return new Date(yangonMs).toISOString().slice(0, 10).replaceAll("-", "");
}
function orderCounterDocumentId(counterKey) { return stableId("order-counter", counterKey); }
function orderReservationDocumentId(operationKeyHash) { return stableId("order-reservation", operationKeyHash); }

async function allocateOrderId(api, actor, body) {
  const prefix = prefixFor(body.source, body.mode);
  const dayKey = yangonDayKey();
  const counterKey = `${dayKey}:${prefix}`;
  const operationKeyHash = hash(`${actor.$id}:ALLOCATE_ORDER_ID:${required(body.operationKey, "operationKey", 256)}`);
  const reservationId = orderReservationDocumentId(operationKeyHash);
  const existing = await api.maybeGet(ORDER_RESERVATIONS, reservationId);
  if (existing) return { reservationId: existing.$id, displayId: existing.displayId, number: existing.number, duplicate: true };

  let allocated;
  await runTransaction(api, async () => {
    const counterId = orderCounterDocumentId(counterKey);
    const counter = await api.maybeGet(ORDER_COUNTERS, counterId);
    const next = integer(Number(counter?.count || 0) + 1, "order counter", 1, 999);
    const displayId = `${prefix}${String(next).padStart(3, "0")}`;
    const timestamp = now();
    const operations = [];
    if (counter) {
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: ORDER_COUNTERS, documentId: counterId, data: { count: next, updatedAt: timestamp } });
    } else {
      operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: ORDER_COUNTERS, documentId: counterId, data: { counterKey, count: next, updatedAt: timestamp } });
    }
    operations.push({
      action: "create", databaseId: DATABASE_ID, collectionId: ORDER_RESERVATIONS, documentId: reservationId,
      data: {
        operationKeyHash,
        displayId,
        prefix,
        dayKey,
        number: next,
        orderDocumentId: text(body.orderDocumentId),
        tripDocumentId: text(body.tripDocumentId),
        createdAt: timestamp
      }
    });
    if (text(body.orderDocumentId).trim()) {
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: "RideOrder", documentId: text(body.orderDocumentId).trim(), data: { orderDisplayIdV2: displayId, orderIdSchemeVersion: 2 } });
    }
    if (text(body.tripDocumentId).trim()) {
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: "TripRecord", documentId: text(body.tripDocumentId).trim(), data: { orderDisplayIdV2: displayId, orderIdSchemeVersion: 2 } });
    }
    allocated = { reservationId, displayId, number: next, duplicate: false };
    return operations;
  });
  return allocated;
}

async function bindOrderId(api, actor, body) {
  const reservationId = required(body.reservationId, "reservationId", 64);
  const reservation = await api.get(ORDER_RESERVATIONS, reservationId);
  const orderDocumentId = text(body.orderDocumentId).trim();
  const tripDocumentId = text(body.tripDocumentId).trim();
  if (!orderDocumentId && !tripDocumentId) throw new ClientError("A document ID is required", 400, "DOCUMENT_ID_REQUIRED");
  const operations = [];
  if (orderDocumentId) operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: "RideOrder", documentId: orderDocumentId, data: { orderDisplayIdV2: reservation.displayId, orderIdSchemeVersion: 2 } });
  if (tripDocumentId) operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: "TripRecord", documentId: tripDocumentId, data: { orderDisplayIdV2: reservation.displayId, orderIdSchemeVersion: 2 } });
  operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: ORDER_RESERVATIONS, documentId: reservationId, data: { orderDocumentId, tripDocumentId } });
  await runTransaction(api, async () => operations);
  return { displayId: reservation.displayId, orderDocumentId, tripDocumentId };
}

function chatDocument(category, channelId, body, type = "text") {
  const timestamp = now();
  const identity = stableId("chat", `${category}:${channelId}:${timestamp}:${body}`);
  return {
    documentId: identity,
    data: {
      customId: identity,
      chatCategory: category,
      channelId,
      senderId: "system",
      senderName: "Mingalar Par Taxi System",
      senderPhone: "System",
      senderRole: "System",
      text: body.slice(0, 2000),
      message: "",
      imageBase64: "",
      audioBase64: "",
      type,
      isRead: false,
      timestamp
    }
  };
}

function directAdjustmentAccessAllowed(actor) {
  return ["superadmin", "admin", "monitor"].includes(normalizedRole(actor?.role));
}

// Compatibility alias retained for old tests/clients, but authorization now follows V2.
function directWithdrawalAccessAllowed(actor) {
  return directAdjustmentAccessAllowed(actor);
}

function requireDirectAdjustmentAccess(actor) {
  if (!directAdjustmentAccessAllowed(actor)) {
    throw new ClientError(
      "Direct wallet adjustment is restricted to SuperAdmin, Admin and Monitor",
      403,
      "DIRECT_WALLET_ADJUSTMENT_FORBIDDEN"
    );
  }
}

function directTargetWallet(target) {
  return normalizedRole(target?.role) === "customer"
    ? { field: "customerTripBalance", type: "CUSTOMER_TRIP_WALLET" }
    : { field: "balance", type: "DRIVER_WALLET" };
}

async function directTransfer(api, actor, body) {
  // MINGALARPAR_DIRECT_WALLET_ADJUSTMENT_V2
  // SuperAdmin/Admin/Monitor may add or subtract. Target role chooses the wallet
  // authoritatively on the server; the client cannot redirect a Customer mutation
  // into Driver Wallet or vice versa.
  requireDirectAdjustmentAccess(actor);
  const targetUserId = required(body.targetUserId, "targetUserId", 32);
  const amount = integer(body.amount, "amount", 1);
  const requestedDirection = normalized(body.direction || "withdraw");
  if (!["deposit", "withdraw"].includes(requestedDirection)) {
    throw new ClientError("Direct direction must be deposit or withdraw", 400, "DIRECT_DIRECTION_INVALID");
  }
  const deposit = requestedDirection === "deposit";
  const direction = deposit ? "DEPOSIT" : "WITHDRAW";
  const actionName = deposit ? "DIRECT_DEPOSIT" : "DIRECT_WITHDRAWAL";
  const opHash = operationHash(actor, actionName, body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) return { transferId: previous.referenceId, duplicate: true };

  let result;
  await runTransaction(api, async () => {
    const target = await exactlyOne(api, USERS, "userId", targetUserId);
    const wallet = directTargetWallet(target);
    const currentBalance = integer(target[wallet.field] || 0, "target wallet balance");
    if (!deposit && currentBalance < amount) {
      throw new ClientError("Wallet balance is insufficient", 409, "INSUFFICIENT_TARGET_WALLET");
    }
    const newBalance = deposit ? currentBalance + amount : currentBalance - amount;
    if (newBalance > MAX_KS) throw new ClientError("Wallet balance exceeds the supported limit", 409, "BALANCE_LIMIT");
    if (newBalance < 0) throw new ClientError("Wallet cannot become negative", 409, "NEGATIVE_WALLET");

    const transferId = stableId("direct-transfer", opHash);
    const timestamp = now();
    const targetName = await profileName(api, target);
    const actorName = text(actor.name).trim() || text(actor.userId) || "Staff";
    const transferData = {
      targetAccountId: target.$id,
      targetUserId: text(target.userId),
      targetName,
      targetPhone: text(target.phone),
      amount,
      direction,
      walletType: wallet.type,
      processedByAccountId: actor.$id,
      processedById: text(actor.userId),
      processedByName: actorName,
      timestamp,
      operationKeyHash: opHash
    };
    const walletHistoryId = stableId(`direct-${requestedDirection}-history`, opHash);
    const signedAmount = deposit ? amount : -amount;
    const historyDescription = `${actorName} (ID ${text(actor.userId)}) -> ${targetName} (ID ${text(target.userId)}) • ${direction} ${amount} Ks`;
    result = {
      transferId, newBalance, duplicate: false, direction, walletType: wallet.type,
      targetUserId: text(target.userId), targetName,
      processedById: text(actor.userId), processedByName: actorName
    };
    return [
      { action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: target.$id, data: { [wallet.field]: newBalance } },
      { action: "create", databaseId: DATABASE_ID, collectionId: DIRECT_TRANSFERS, documentId: transferId, data: transferData },
      {
        action: "create", databaseId: DATABASE_ID, collectionId: WALLET_HISTORY, documentId: walletHistoryId,
        data: { userId: text(target.userId), amount: signedAmount, type: deposit ? "direct_deposit" : "direct_withdrawal", description: historyDescription, timestamp }
      },
      { action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: opHash, operationType: actionName, actor, target, amount, referenceId: transferId }) },
    ];
  });
  return result;
}

async function listDirectTransfers(api, actor, body) {
  requireDirectAdjustmentAccess(actor);
  const limit = integer(body.limit ?? 100, "limit", 1, 500);
  const result = await api.list(DIRECT_TRANSFERS, [query("orderDesc", "timestamp"), query("limit", undefined, [limit])]);
  return { transfers: result.documents };
}

function redeemCodeFor(opHash) {
  const token = crypto.createHmac("sha256", "CALLMETAXI_REDEEM_V39").update(opHash).digest("hex").toUpperCase().slice(0, 8);
  return `TAXI-${token.slice(0, 4)}-${token.slice(4)}`;
}

async function generateRedeem(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const amount = integer(body.amount, "amount", 1);
  const opHash = operationHash(actor, "GENERATE_REDEEM", body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) {
    const document = await api.get(REDEEMS, previous.referenceId);
    return { code: document.code, redeemDocumentId: document.$id, duplicate: true };
  }
  const redeemDocumentId = stableId("redeem", opHash);
  const code = redeemCodeFor(opHash);
  await runTransaction(api, async () => [
    {
      action: "create", databaseId: DATABASE_ID, collectionId: REDEEMS, documentId: redeemDocumentId,
      data: {
        code,
        amount,
        status: "active",
        usedBy: "",
        timestamp: now(),
        createdBy: text(actor.userId),
        createdByName: actor.name,
        createdByAccountId: actor.$id
      }
    },
    { action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: opHash, operationType: "GENERATE_REDEEM", actor, amount, referenceId: redeemDocumentId }) }
  ]);
  return { code, redeemDocumentId, duplicate: false };
}

// MINGALARPAR_COIN_CUSTOMER_BACKEND_V1
function coinRedemptionHistory(rows, redeemRows, userId) {
  const ownerId = text(userId).trim();
  const safeAmount = (value) => {
    const parsed = Number(value);
    return Number.isSafeInteger(parsed) && parsed >= 0 ? parsed : 0;
  };
  const redeemByCode = new Map();
  for (const row of Array.isArray(redeemRows) ? redeemRows : []) {
    const code = text(row?.code).trim().toUpperCase();
    if (code) redeemByCode.set(code, row);
  }
  return (Array.isArray(rows) ? rows : [])
    .filter((row) => text(row?.userId).trim() === ownerId)
    .sort((left, right) => {
      const byTime = safeAmount(right?.timestamp) - safeAmount(left?.timestamp);
      return byTime || text(right?.$id).localeCompare(text(left?.$id));
    })
    .map((row) => {
      const mode = text(row.mode).trim().toUpperCase();
      const code = text(row.code).trim().toUpperCase();
      const redeem = mode === "CODE" ? redeemByCode.get(code) : null;
      return {
        id: text(row.$id),
        amountCoin: safeAmount(row.amountCoin),
        amountKs: safeAmount(row.amountKs),
        mode,
        code,
        status: text(redeem?.status || row.status).trim().toUpperCase(),
        usedBy: text(redeem?.usedBy).trim(),
        timestamp: safeAmount(row.timestamp)
      };
    });
}

async function coinStatus(api, actor, targetUserId = "") {
  const target = targetUserId ? await exactlyOne(api, USERS, "userId", required(targetUserId,"userId",32)) : await orderActionActorAccount(api, actor);
  const [redemptionRows, redeemRows] = await Promise.all([
    listAll(api, COIN_REDEMPTIONS),
    listAll(api, REDEEMS)
  ]);
  const history = coinRedemptionHistory(redemptionRows, redeemRows, target.userId);
  return { userId:text(target.userId), name:await profileName(api,target), coinBalance:integer(target.coinBalance||0,"coinBalance",0), threshold:COIN_REDEEM_BLOCK, redeemableBlocks:Math.floor(Number(target.coinBalance||0)/COIN_REDEEM_BLOCK), history };
}

async function coinRedeem(api, actor, body, adminMode=false) {
  if(adminMode) hasRole(actor,["superadmin","admin"]);
  const target = adminMode ? await exactlyOne(api,USERS,"userId",required(body.userId,"userId",32)) : await orderActionActorAccount(api,actor);
  const mode=text(body.mode).trim().toUpperCase();
  if(!new Set(["WALLET","CODE"]).has(mode)) throw new ClientError("Coin redeem mode is invalid",400,"COIN_MODE_INVALID");
  const operationKey=required(body.operationKey,"operationKey",256);
  const opHash=hash(`${target.$id}:COIN_REDEEM:${operationKey}`);
  const operationId=stableId("coin-finance-operation",opHash);
  const existing=await api.maybeGet(FINANCE_OPS,operationId);
  if(existing && normalized(existing.status)==="completed"){
    const status=await coinStatus(api,actor,text(target.userId));
    if(mode==="CODE" && existing.referenceId){ const c=await api.maybeGet(REDEEMS,existing.referenceId); return {...status,mode,code:text(c?.code),redeemDocumentId:text(c?.$id),duplicate:true}; }
    return {...status,mode,duplicate:true};
  }
  const tx=await api.createTransaction(); const txId=required(tx?.$id,"transactionId",128); let committed=false;
  try{
    const fresh=await api.get(USERS,target.$id,txId); const before=integer(fresh.coinBalance||0,"coinBalance",0);
    if(before<COIN_REDEEM_BLOCK) throw new ClientError("10,000 Coin ပြည့်မှ Redeem လုပ်နိုင်ပါသည်",409,"COIN_NOT_ENOUGH");
    const after=before-COIN_REDEEM_BLOCK; const ks=COIN_REDEEM_BLOCK; const timestamp=now();
    const ledgerId=stableId("coin-redeem-ledger",opHash); const redemptionId=stableId("coin-redemption",opHash);
    const operations=[
      {action:"update",databaseId:DATABASE_ID,collectionId:USERS,documentId:fresh.$id,data:{coinBalance:after}},
      {action:"create",databaseId:DATABASE_ID,collectionId:COIN_LEDGER,documentId:ledgerId,data:{userId:text(fresh.userId),amount:-COIN_REDEEM_BLOCK,type:"REDEEM",referenceId:redemptionId,balanceAfter:after,timestamp,mode,createdBy:text(actor.userId)}},
      {action:"create",databaseId:DATABASE_ID,collectionId:COIN_REDEMPTIONS,documentId:redemptionId,data:{userId:text(fresh.userId),amountCoin:COIN_REDEEM_BLOCK,amountKs:ks,mode,code:"",status:"COMPLETED",timestamp,processedBy:text(actor.userId)}}
    ];
    let code="",redeemDocumentId="";
    if(mode==="WALLET"){
      const walletBefore=integer(fresh.balance||0,"Wallet balance",0); const walletAfter=walletBefore+ks;
      operations.push({action:"update",databaseId:DATABASE_ID,collectionId:USERS,documentId:fresh.$id,data:{balance:walletAfter}});
      operations.push({action:"create",databaseId:DATABASE_ID,collectionId:WALLET_HISTORY,documentId:stableId("coin-wallet",opHash),data:{userId:text(fresh.userId),amount:ks,type:"coin_redeem",description:"Coin Redeem • 1 Coin = 1 Ks",timestamp}});
    } else {
      redeemDocumentId=stableId("coin-redeem-code",opHash); code=redeemCodeFor(opHash);
      operations.push({action:"create",databaseId:DATABASE_ID,collectionId:REDEEMS,documentId:redeemDocumentId,data:{code,amount:ks,status:"active",usedBy:"",timestamp,createdBy:text(fresh.userId),createdByName:await profileName(api,fresh),createdByAccountId:fresh.$id}});
      operations[2].data.code=code;
    }
    operations.push({action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:operationId,data:financeOperationData({operationKeyHash:opHash,operationType:`COIN_REDEEM_${mode}`,actor,target:fresh,amount:ks,referenceId:redeemDocumentId||redemptionId})});
    await api.stage(txId,operations); await api.commit(txId); committed=true;
    const status=await coinStatus(api,actor,text(fresh.userId));
    return {...status,mode,code,redeemDocumentId,duplicate:false};
  }catch(e){ if(!committed)try{await api.rollback(txId)}catch{} throw e; }
}

async function customerWalletStatus(api,actor){
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const walletBalance=customerWalletValue(account);
  return {userId:text(account.userId),walletBalance,customerTripBalance:walletBalance,minimumKs:0};
}

async function customerWalletRedeemCode(api,actor,body){
  const account=await orderActionActorAccount(api,actor); if(normalizedRole(account.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const code=required(body.code,"code",64).toUpperCase(); const operationKey=required(body.operationKey,"operationKey",256); const opHash=operationHash(actor,"CUSTOMER_WALLET_REDEEM_CODE",operationKey); const opId=stableId("finance-operation",opHash);
  const prev=await completedOperation(api,opId); if(prev){const fresh=await api.get(USERS,account.$id);return {amount:integer(prev.amount||0,"amount",0),customerTripBalance:integer(fresh.customerTripBalance||0,"customerTripBalance",0),duplicate:true};}
  const page=await api.list(REDEEMS,[query("equal","code",[code]),query("limit",undefined,[2])]); if(page.documents.length!==1) throw new ClientError("Redeem Code မမှန်ပါ",404,"REDEEM_NOT_FOUND"); const redeem=page.documents[0];
  const tx=await api.createTransaction(); const txId=required(tx?.$id,"transactionId",128); let committed=false;
  try{ const freshCode=await api.get(REDEEMS,redeem.$id,txId); if(normalized(freshCode.status)!=="active") throw new ClientError("Redeem Code အသုံးပြုပြီးပါပြီ",409,"REDEEM_USED"); const fresh=await api.get(USERS,account.$id,txId); const amount=integer(freshCode.amount,"amount",1); const after=integer(integer(fresh.customerTripBalance||0,"customerTripBalance",0)+amount,"customerTripBalance after",0); const timestamp=now();
    await api.stage(txId,[
      {action:"update",databaseId:DATABASE_ID,collectionId:REDEEMS,documentId:freshCode.$id,data:{status:"used",usedBy:text(fresh.userId)}},
      {action:"update",databaseId:DATABASE_ID,collectionId:USERS,documentId:fresh.$id,data:{customerTripBalance:after}},
      {action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,documentId:stableId("customer-wallet-code",opHash),data:{userId:text(fresh.userId),amount,type:"REDEEM_CODE",referenceId:freshCode.$id,balanceAfter:after,timestamp,description:`Redeem ${code}`}},
      {action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:opId,data:financeOperationData({operationKeyHash:opHash,operationType:"CUSTOMER_WALLET_REDEEM_CODE",actor,target:fresh,amount,referenceId:freshCode.$id})}
    ]); await api.commit(txId);committed=true;return {amount,customerTripBalance:after,duplicate:false};
  }catch(e){if(!committed)try{await api.rollback(txId)}catch{}throw e;}
}

function normalizeKpay(value) {
  const number = text(value).replace(/\D/g, "");
  if (!/^09\d{7,9}$/.test(number)) throw new ClientError("KPay number must start with 09 and contain 9 to 11 digits", 400, "KPAY_INVALID");
  return number;
}

async function submitWithdrawal(api, actor, body) {
  const amount = integer(body.amount, "amount", 1);
  const kpayNumber = normalizeKpay(body.kpayNumber);
  const opHash = operationHash(actor, "SUBMIT_WITHDRAWAL", body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) return { requestId: previous.referenceId, duplicate: true };

  let result;
  await runTransaction(api, async () => {
    const latest = await api.get(USERS, actor.$id);
    const currentCash = integer(latest.balance || 0, "Wallet balance");
    if (currentCash < amount) throw new ClientError("Wallet balance is insufficient", 409, "INSUFFICIENT_CASH_WALLET");
    const requestId = stableId("cash-withdrawal", opHash);
    const requestedAt = now();
    const chat = chatDocument("system_notifications", "global", `${actor.name} (${text(actor.userId)}) မှ Wallet ${amount.toLocaleString()} Ks ငွေထုတ် request တင်ထားပါသည်။`, "money_sound");
    result = { requestId, reservedBalance: currentCash - amount, duplicate: false };
    return [
      { action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: actor.$id, data: { balance: currentCash - amount } },
      {
        action: "create", databaseId: DATABASE_ID, collectionId: WITHDRAWALS, documentId: requestId,
        data: {
          requesterAccountId: actor.$id,
          requesterUserId: text(actor.userId),
          requesterName: actor.name,
          requesterPhone: text(actor.phone),
          amount,
          kpayNumber,
          status: "PENDING",
          payoutFileId: "",
          payoutUrl: "",
          requestedAt,
          processedByAccountId: "",
          processedById: "",
          processedByName: "",
          processedAt: 0,
          rejectReason: "",
          operationKeyHash: opHash
        }
      },
      { action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: opHash, operationType: "SUBMIT_WITHDRAWAL", actor, target: actor, amount, referenceId: requestId }) },
      { action: "create", databaseId: DATABASE_ID, collectionId: CHATS, documentId: chat.documentId, data: chat.data }
    ];
  });
  return result;
}

async function listWithdrawals(api, actor, body) {
  const limit = integer(body.limit ?? 100, "limit", 1, 500);
  const queries = [query("orderDesc", "requestedAt"), query("limit", undefined, [limit])];
  const role = normalizedRole(actor.role);
  const staff = ["superadmin", "admin", "monitor"].includes(role);
  if (!staff) queries.unshift(query("equal", "requesterAccountId", [actor.$id]));
  if (text(body.status).trim()) queries.unshift(query("equal", "status", [text(body.status).trim().toUpperCase()]));
  const result = await api.list(WITHDRAWALS, queries);
  return { withdrawals: result.documents, scope: staff ? "STAFF_ALL" : "OWN" };
}

async function reviewWithdrawal(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const requestId = required(body.requestId, "requestId", 64);
  const decision = normalized(body.decision);
  if (!["approve", "reject"].includes(decision)) throw new ClientError("decision must be approve or reject", 400, "DECISION_INVALID");
  const request = await api.get(WITHDRAWALS, requestId);
  if (normalized(request.status) !== "pending") return { requestId, status: request.status, duplicate: true };

  let payoutFileId = "";
  let payoutUrl = "";
  if (decision === "approve") {
    payoutFileId = required(body.payoutFileId, "payoutFileId", 64);
    const file = await api.storageFile(payoutFileId);
    if (!normalized(file.mimeType).startsWith("image/")) throw new ClientError("Payout attachment must be an image", 400, "PAYOUT_NOT_IMAGE");
    payoutUrl = `${api.endpoint}/storage/buckets/${encodeURIComponent(BUCKET_ID)}/files/${encodeURIComponent(payoutFileId)}/view?project=${encodeURIComponent(api.project)}`;
  }
  const rejectReason = decision === "reject" ? required(body.rejectReason || "Rejected by staff", "rejectReason", 500) : "";
  const status = decision === "approve" ? "APPROVED" : "REJECTED";
  const reviewHash = hash(`${requestId}:${status}`);
  const reviewOperationId = stableId("finance-operation", reviewHash);
  const previous = await completedOperation(api, reviewOperationId);
  if (previous) return { requestId, status, duplicate: true };

  let result;
  await runTransaction(api, async () => {
    const latestRequest = await api.get(WITHDRAWALS, requestId);
    if (normalized(latestRequest.status) !== "pending") {
      result = { requestId, status: latestRequest.status, duplicate: true };
      return [];
    }
    const requester = await api.get(USERS, text(latestRequest.requesterAccountId));
    const processedAt = now();
    const operations = [];
    if (decision === "reject") {
      const currentCash = integer(requester.balance || 0, "Wallet balance");
      const refunded = currentCash + integer(latestRequest.amount, "withdrawal amount", 1);
      if (refunded > MAX_KS) throw new ClientError("Refund exceeds the supported balance limit", 409, "BALANCE_LIMIT");
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: requester.$id, data: { balance: refunded } });
    }
    operations.push({
      action: "update", databaseId: DATABASE_ID, collectionId: WITHDRAWALS, documentId: requestId,
      data: {
        status,
        payoutFileId,
        payoutUrl,
        processedByAccountId: actor.$id,
        processedById: text(actor.userId),
        processedByName: actor.name,
        processedAt,
        rejectReason
      }
    });
    operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: reviewOperationId, data: financeOperationData({ operationKeyHash: reviewHash, operationType: `WITHDRAWAL_${status}`, actor, target: requester, amount: integer(latestRequest.amount, "withdrawal amount", 1), referenceId: requestId }) });
    const chatBody = decision === "approve"
      ? `Wallet ငွေထုတ် request ${integer(latestRequest.amount, "amount", 1).toLocaleString()} Ks ကို အတည်ပြုပြီး KPay သို့လွှဲပေးပြီးပါပြီ။`
      : `Wallet ငွေထုတ် request ကို ပယ်ချခဲ့ပြီး ${integer(latestRequest.amount, "amount", 1).toLocaleString()} Ks ကို Wallet သို့ ပြန်ထည့်ပြီးပါပြီ။`;
    const chat = chatDocument("support_chats", text(requester.phone), chatBody, "money_sound");
    operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: CHATS, documentId: chat.documentId, data: chat.data });
    result = { requestId, status, payoutUrl, duplicate: false };
    return operations;
  });
  return result;
}

async function currentAdmins(api) {
  const result = await api.list(USERS, [query("equal", "role", ["Admin"]), query("limit", undefined, [500])]);
  const admins = [];
  for (const document of result.documents) admins.push({ ...document, name: await profileName(api, document) });
  return admins;
}

async function loadAdminCommission(api, actor, body) {
  hasRole(actor, ["admin"]);
  const account = await api.get(ADMIN_ACCOUNT, "global");
  const limit = integer(body.limit ?? 100, "limit", 1, 500);
  const requests = await api.list(ADMIN_CLEARS, [query("orderDesc", "requestedAt"), query("limit", undefined, [limit])]);
  const approvals = await api.list(ADMIN_APPROVALS, [query("limit", undefined, [5000])]);
  const byRequest = new Map();
  for (const approval of approvals.documents) {
    const list = byRequest.get(approval.requestId) || [];
    list.push(approval);
    byRequest.set(approval.requestId, list);
  }
  return {
    account,
    requests: requests.documents.map((request) => ({ ...request, approvers: byRequest.get(request.$id) || [] }))
  };
}

async function requestAdminClear(api, actor, body) {
  hasRole(actor, ["admin"]);
  const amount = integer(body.amount, "amount", 1);
  const opHash = operationHash(actor, "ADMIN_COMMISSION_CLEAR_REQUEST", body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) return { requestId: previous.referenceId, duplicate: true };
  const admins = await currentAdmins(api);
  if (admins.length === 0) throw new ClientError("No Admin accounts are available", 409, "NO_ADMINS");
  const pending = await api.list(ADMIN_CLEARS, [query("equal", "status", ["PENDING_APPROVAL"]), query("limit", undefined, [1])]);
  if (pending.documents.length > 0) throw new ClientError("Another Admin Commission clear request is pending", 409, "CLEAR_ALREADY_PENDING");

  let result;
  await runTransaction(api, async () => {
    const account = await api.get(ADMIN_ACCOUNT, "global");
    const balance = integer(account.balance || 0, "Admin Commission balance");
    if (amount > balance) throw new ClientError("Admin Commission balance is insufficient", 409, "INSUFFICIENT_ADMIN_COMMISSION");
    const requestId = stableId("admin-clear", opHash);
    const requestedAt = now();
    const operations = [
      {
        action: "create", databaseId: DATABASE_ID, collectionId: ADMIN_CLEARS, documentId: requestId,
        data: {
          amount,
          status: "PENDING_APPROVAL",
          requestedByAccountId: actor.$id,
          requestedById: text(actor.userId),
          requestedByName: actor.name,
          requestedAt,
          requiredApproverCount: admins.length,
          approvedCount: 0,
          balanceBefore: balance,
          balanceAfter: 0,
          completedAt: 0,
          operationKeyHash: opHash
        }
      },
      { action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: opHash, operationType: "ADMIN_COMMISSION_CLEAR_REQUEST", actor, amount, referenceId: requestId }) }
    ];
    for (const admin of admins) {
      const approvalKey = `${requestId}:${admin.$id}`;
      operations.push({
        action: "create", databaseId: DATABASE_ID, collectionId: ADMIN_APPROVALS, documentId: stableId("admin-approval", approvalKey),
        data: {
          approvalKey,
          requestId,
          adminAccountId: admin.$id,
          adminUserId: text(admin.userId),
          adminName: admin.name,
          approved: false,
          approvedAt: 0
        }
      });
    }
    const chat = chatDocument("admin_commission_alerts", "admin_commission", `${actor.name} မှ Admin Commission ${amount.toLocaleString()} Ks clear request တင်ထားပါသည်။ Admin အားလုံး Approve ပေးရန်လိုအပ်ပါသည်။`);
    operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: CHATS, documentId: chat.documentId, data: chat.data });
    result = { requestId, requiredApproverCount: admins.length, balanceBefore: balance, duplicate: false };
    return operations;
  });
  return result;
}

async function approveAdminClear(api, actor, body) {
  hasRole(actor, ["admin"]);
  const requestId = required(body.requestId, "requestId", 64);
  const approvalId = stableId("admin-approval", `${requestId}:${actor.$id}`);
  const operationHashValue = hash(`${requestId}:APPROVE:${actor.$id}`);
  const operationId = stableId("finance-operation", operationHashValue);
  const previous = await completedOperation(api, operationId);
  if (previous) return { requestId, duplicate: true, completed: normalized(previous.errorCode) === "completed" };

  let result;
  await runTransaction(api, async () => {
    const request = await api.get(ADMIN_CLEARS, requestId);
    if (normalized(request.status) !== "pending_approval") {
      result = { requestId, duplicate: true, completed: normalized(request.status) === "completed" };
      return [];
    }
    const approval = await api.get(ADMIN_APPROVALS, approvalId);
    if (approval.approved === true) {
      result = { requestId, duplicate: true, completed: false };
      return [];
    }
    const approvalsResult = await api.list(ADMIN_APPROVALS, [query("equal", "requestId", [requestId]), query("limit", undefined, [500])]);
    const approvedCount = approvalsResult.documents.filter((item) => item.approved === true).length + 1;
    const requiredCount = integer(request.requiredApproverCount, "required approver count", 1, 500);
    const completed = approvedCount >= requiredCount;
    const timestamp = now();
    const operations = [
      { action: "update", databaseId: DATABASE_ID, collectionId: ADMIN_APPROVALS, documentId: approvalId, data: { approved: true, approvedAt: timestamp } },
      { action: "update", databaseId: DATABASE_ID, collectionId: ADMIN_CLEARS, documentId: requestId, data: { approvedCount } }
    ];
    let balanceAfter = 0;
    if (completed) {
      const account = await api.get(ADMIN_ACCOUNT, "global");
      const currentBalance = integer(account.balance || 0, "Admin Commission balance");
      const amount = integer(request.amount, "clear amount", 1);
      if (currentBalance < amount) throw new ClientError("Admin Commission balance changed and is insufficient", 409, "ADMIN_COMMISSION_CHANGED");
      balanceAfter = currentBalance - amount;
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: ADMIN_ACCOUNT, documentId: "global", data: { balance: balanceAfter, lifetimeCleared: integer(account.lifetimeCleared || 0, "lifetimeCleared") + amount, updatedAt: timestamp } });
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: ADMIN_CLEARS, documentId: requestId, data: { status: "COMPLETED", balanceAfter, completedAt: timestamp } });
      const chat = chatDocument("admin_commission_alerts", "admin_commission", `Admin Commission ${amount.toLocaleString()} Ks clear request ကို Admin အားလုံး Approve ပြီးပါပြီ။ ကျန်လက်ကျန် ${balanceAfter.toLocaleString()} Ks ဖြစ်သည်။`, "money_sound");
      operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: CHATS, documentId: chat.documentId, data: chat.data });
    }
    operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: operationHashValue, operationType: "ADMIN_COMMISSION_APPROVE", actor, amount: integer(request.amount, "clear amount", 1), referenceId: requestId, errorCode: completed ? "COMPLETED" : "PENDING" }) });
    result = { requestId, approvedCount, requiredCount, completed, balanceAfter, duplicate: false };
    return operations;
  });
  return result;
}

const REPORT_MAX_RANGE_MS = 370 * 24 * 60 * 60 * 1000;
const REPORT_MAX_DOCUMENTS_PER_COLLECTION = 100_000;
const STAFF_REPORT_ALLOWED_USER_IDS = new Set(["0000", "0001"]);

// MINGALARPAR_STAFF_REPORT_EXACT_ID_ALLOWLIST_V1
function staffReportAccessAllowed(actor) {
  return normalizedRole(actor?.role) === "admin" &&
    STAFF_REPORT_ALLOWED_USER_IDS.has(text(actor?.userId).trim());
}

function requireStaffReportAccess(actor) {
  if (!staffReportAccessAllowed(actor)) {
    throw new ClientError(
      "Reports are restricted to user IDs 0000 and 0001",
      403,
      "REPORT_ACCESS_FORBIDDEN"
    );
  }
}

function reportRange(body) {
  const startAt = integer(body.startAt, "startAt", 0, Number.MAX_SAFE_INTEGER);
  const endAt = integer(body.endAt, "endAt", 0, Number.MAX_SAFE_INTEGER);
  if (endAt < startAt) throw new ClientError("Report end date must not be before start date", 400, "REPORT_RANGE_INVALID");
  if (endAt - startAt > REPORT_MAX_RANGE_MS) {
    throw new ClientError("Report range cannot exceed one year", 400, "REPORT_RANGE_TOO_LARGE");
  }
  return { startAt, endAt };
}

async function listAll(api, collectionId) {
  const documents = [];
  let cursor = "";
  while (true) {
    const queries = [query("orderAsc", "$id"), query("limit", undefined, [100])];
    if (cursor) queries.push(query("cursorAfter", undefined, [cursor]));
    const page = await api.list(collectionId, queries);
    documents.push(...page.documents);
    if (documents.length > REPORT_MAX_DOCUMENTS_PER_COLLECTION) {
      throw new ClientError(`${collectionId} report source is too large`, 409, "REPORT_DATA_TOO_LARGE");
    }
    if (page.documents.length < 100) break;
    cursor = text(page.documents.at(-1)?.$id);
    if (!cursor) break;
  }
  return documents;
}

const inRange = (value, range) => {
  const timestamp = Number(value || 0);
  return Number.isFinite(timestamp) && timestamp >= range.startAt && timestamp <= range.endAt;
};
const amountOf = (value) => Math.max(0, Number(value || 0));
const metricOf = (rows, selector = (row) => row.amount) => ({
  count: rows.length,
  total: rows.reduce((sum, row) => sum + amountOf(selector(row)), 0)
});
const isDirectTransferRecord = (row) => {
  const method = normalized(row.paymentMethod);
  return ["superadmin", "direct transfer", "directtransfer", "တိုက်ရိုက်"].some((marker) => method.includes(marker));
};
const isCompleted = (status) => ["completed", "approved"].includes(normalized(status));
const rankIdentity = (row, keys) => {
  for (const key of keys) {
    const value = text(row[key]).trim();
    if (value) return value;
  }
  return "အမည်မသိ";
};

function reportAccounting(kpayDeposits, redeemInflow, cashWithdrawals, appEarned, adminEarned, adminCleared) {
  const walletInflow = amountOf(kpayDeposits) + amountOf(redeemInflow);
  const walletOutflow = amountOf(cashWithdrawals);
  const appCommissionGenerated = amountOf(appEarned);
  const adminCommissionPayable = amountOf(adminEarned);
  return {
    walletInflow,
    walletOutflow,
    netWalletFunding: walletInflow - walletOutflow,
    // AdminCommissionLedgerV2 is populated from TripRecord.appCommission.
    // It is a payable allocation of the same economic amount, not a second
    // commission income stream. Never add both values as gross profit.
    grossCommissionGenerated: appCommissionGenerated,
    retainedBusinessIncome: appCommissionGenerated - adminCommissionPayable,
    adminCommissionPayable,
    adminCommissionPaid: amountOf(adminCleared)
  };
}

function reportBucketKey(timestamp, range) {
  const span = range.endAt - range.startAt;
  const date = new Date(Number(timestamp || 0) + (6 * 60 + 30) * 60 * 1000);
  if (span <= 31 * 24 * 60 * 60 * 1000) return date.toISOString().slice(0, 10);
  return date.toISOString().slice(0, 7);
}

function reportBucketLabel(key) {
  const parts = key.split("-");
  if (parts.length === 3) return `${parts[2]}/${parts[1]}/${parts[0]}`;
  if (parts.length === 2) return `${parts[1]}/${parts[0]}`;
  return key;
}

function addTimeline(map, timestamp, range, patch) {
  if (!inRange(timestamp, range)) return;
  const key = reportBucketKey(timestamp, range);
  const current = map.get(key) || {
    key,
    label: reportBucketLabel(key),
    walletIn: 0,
    walletOut: 0,
    appCommission: 0,
    adminCommission: 0,
    orders: 0,
    trips: 0
  };
  for (const field of ["walletIn", "walletOut", "appCommission", "adminCommission", "orders", "trips"]) {
    current[field] += Number(patch[field] || 0);
  }
  map.set(key, current);
}

function topRows(rows, { keyKeys, nameKeys, secondaryKeys, includeSplit = false }) {
  const grouped = new Map();
  for (const row of rows) {
    const key = rankIdentity(row, keyKeys);
    const current = grouped.get(key) || {
      key,
      name: rankIdentity(row, nameKeys),
      secondary: rankIdentity(row, secondaryKeys),
      total: 0,
      appCount: 0,
      manualCount: 0,
      amount: 0
    };
    current.total += 1;
    if (includeSplit) {
      if (row.isManualTrip === true) current.manualCount += 1;
      else current.appCount += 1;
    } else {
      current.appCount += 1;
    }
    current.amount += amountOf(row.appCommission);
    grouped.set(key, current);
  }
  return [...grouped.values()]
    .sort((a, b) => b.total - a.total || b.amount - a.amount || a.name.localeCompare(b.name))
    .slice(0, 5);
}

async function loadReportSources(api, includeDirectTransfers) {
  const [topups, walletHistory, withdrawals, redeems, trips, adminLedger, adminClears, orders, adminAccount, directTransfers] = await Promise.all([
    listAll(api, TOPUPS),
    listAll(api, WALLET_HISTORY),
    listAll(api, WITHDRAWALS),
    listAll(api, REDEEMS),
    listAll(api, TRIPS),
    listAll(api, ADMIN_LEDGER),
    listAll(api, ADMIN_CLEARS),
    listAll(api, ORDERS),
    api.maybeGet(ADMIN_ACCOUNT, "global"),
    includeDirectTransfers ? listAll(api, DIRECT_TRANSFERS) : Promise.resolve([])
  ]);
  return { topups, walletHistory, withdrawals, redeems, trips, adminLedger, adminClears, orders, adminAccount, directTransfers };
}

async function reportSummary(api, actor, body) {
  requireStaffReportAccess(actor);
  const range = reportRange(body);
  const isSuperAdmin = ["superadmin", "admin"].includes(normalizedRole(actor.role));
  const source = await loadReportSources(api, isSuperAdmin);

  const periodTopups = source.topups.filter((row) => inRange(row.timestamp, range) && !isDirectTransferRecord(row));
  const completedDeposits = periodTopups.filter((row) => normalized(row.type) === "deposit" && isCompleted(row.status));
  const pendingDeposits = periodTopups.filter((row) => normalized(row.type) === "deposit" && normalized(row.status) === "pending");
  const rejectedDeposits = periodTopups.filter((row) => normalized(row.type) === "deposit" && normalized(row.status) === "rejected");

  const redeemUsage = source.walletHistory.filter((row) => normalized(row.type) === "redeem_code" && inRange(row.timestamp, range));
  const generatedRedeems = source.redeems.filter((row) => inRange(row.timestamp, range));
  const usedCodes = generatedRedeems.filter((row) => normalized(row.status) === "used");
  const unusedCodes = generatedRedeems.filter((row) => normalized(row.status) !== "used");

  const requestedWithdrawals = source.withdrawals.filter((row) => inRange(row.requestedAt, range));
  const approvedWithdrawals = source.withdrawals.filter((row) => normalized(row.status) === "approved" && inRange(row.processedAt, range));
  const rejectedWithdrawals = source.withdrawals.filter((row) => normalized(row.status) === "rejected" && inRange(row.processedAt, range));
  const pendingWithdrawals = source.withdrawals.filter((row) => normalized(row.status) === "pending" && inRange(row.requestedAt, range));

  const periodTrips = source.trips.filter((row) => inRange(row.timestamp || row.endTime, range));
  const periodOrders = source.orders.filter((row) => inRange(row.timestamp, range) && row.isManualTrip !== true);
  const appCommissionEarned = periodTrips.reduce((sum, row) => sum + amountOf(row.appCommission), 0);
  const periodAdminLedger = source.adminLedger.filter((row) => inRange(row.timestamp, range));
  const adminCommissionEarned = periodAdminLedger.reduce((sum, row) => sum + amountOf(row.amount), 0);
  const completedAdminClears = source.adminClears.filter((row) => normalized(row.status) === "completed" && inRange(row.completedAt, range));
  const pendingAdminClears = source.adminClears.filter((row) => normalized(row.status) === "pending_approval" && inRange(row.requestedAt, range));
  const adminCommissionCleared = completedAdminClears.reduce((sum, row) => sum + amountOf(row.amount), 0);

  const kpayMetric = metricOf(completedDeposits);
  const redeemMetric = metricOf(redeemUsage);
  const withdrawalApprovedMetric = metricOf(approvedWithdrawals);
  const accounting = reportAccounting(
    kpayMetric.total,
    redeemMetric.total,
    withdrawalApprovedMetric.total,
    appCommissionEarned,
    adminCommissionEarned,
    adminCommissionCleared
  );

  const timelineMap = new Map();
  for (const row of completedDeposits) addTimeline(timelineMap, row.timestamp, range, { walletIn: amountOf(row.amount) });
  for (const row of redeemUsage) addTimeline(timelineMap, row.timestamp, range, { walletIn: amountOf(row.amount) });
  for (const row of approvedWithdrawals) addTimeline(timelineMap, row.processedAt, range, { walletOut: amountOf(row.amount) });
  for (const row of periodTrips) addTimeline(timelineMap, row.timestamp || row.endTime, range, { appCommission: amountOf(row.appCommission), trips: 1 });
  for (const row of periodAdminLedger) addTimeline(timelineMap, row.timestamp, range, { adminCommission: amountOf(row.amount) });
  for (const row of periodOrders) addTimeline(timelineMap, row.timestamp, range, { orders: 1 });

  const result = {
    ...range,
    generatedAt: now(),
    walletFlow: {
      kpayDeposits: kpayMetric,
      redeemInflow: redeemMetric,
      cashWithdrawals: withdrawalApprovedMetric,
      totalInflow: accounting.walletInflow,
      totalOutflow: accounting.walletOutflow,
      netFundingMovement: accounting.netWalletFunding
    },
    depositPending: metricOf(pendingDeposits),
    depositRejected: metricOf(rejectedDeposits),
    withdrawals: {
      requested: metricOf(requestedWithdrawals),
      approved: withdrawalApprovedMetric,
      pending: metricOf(pendingWithdrawals),
      rejected: metricOf(rejectedWithdrawals)
    },
    redeems: {
      generated: metricOf(generatedRedeems),
      usedCodes: metricOf(usedCodes),
      unusedCodes: metricOf(unusedCodes),
      actualWalletInflow: redeemMetric
    },
    commissions: {
      appEarned: appCommissionEarned,
      adminEarned: adminCommissionEarned,
      adminCleared: adminCommissionCleared,
      adminPendingClear: pendingAdminClears.reduce((sum, row) => sum + amountOf(row.amount), 0),
      adminOutstandingCurrent: amountOf(source.adminAccount?.balance),
      grossGenerated: accounting.grossCommissionGenerated,
      retainedBusinessIncome: accounting.retainedBusinessIncome,
      periodAdminMovement: adminCommissionEarned - adminCommissionCleared
    },
    orders: {
      createdOrders: periodOrders.length,
      cancelledOrders: periodOrders.filter((row) => normalized(row.status) === "cancelled").length,
      completedTrips: periodTrips.length,
      appTrips: periodTrips.filter((row) => row.isManualTrip !== true).length,
      manualTrips: periodTrips.filter((row) => row.isManualTrip === true).length
    },
    topOrderCreators: topRows(periodOrders, {
      keyKeys: ["creatorId", "createdBy", "creatorName"],
      nameKeys: ["creatorName", "createdBy", "creatorId"],
      secondaryKeys: ["creatorId", "createdBy"]
    }),
    topAllTripDrivers: topRows(periodTrips, {
      keyKeys: ["driverId", "driverPhone", "driverName"],
      nameKeys: ["driverName", "driverId", "driverPhone"],
      secondaryKeys: ["driverId", "driverPhone"],
      includeSplit: true
    }),
    topAppOrderDrivers: topRows(periodTrips.filter((row) => row.isManualTrip !== true), {
      keyKeys: ["driverId", "driverPhone", "driverName"],
      nameKeys: ["driverName", "driverId", "driverPhone"],
      secondaryKeys: ["driverId", "driverPhone"]
    }),
    timeline: [...timelineMap.values()].sort((a, b) => a.key.localeCompare(b.key))
  };

  if (isSuperAdmin) {
    const directV2 = source.directTransfers.filter((row) => inRange(row.timestamp, range));
    const directLegacy = source.topups.filter((row) =>
      inRange(row.timestamp, range) && isDirectTransferRecord(row) && normalized(row.status) !== "pending"
    );
    result.directTransfers = {
      deposits: metricOf([
        ...directV2.filter((row) => normalized(row.direction) === "deposit"),
        ...directLegacy.filter((row) => normalized(row.type) !== "withdraw")
      ]),
      withdrawals: metricOf([
        ...directV2.filter((row) => normalized(row.direction) === "withdraw"),
        ...directLegacy.filter((row) => normalized(row.type) === "withdraw")
      ])
    };
  }
  return result;
}

function detailRow({ id, title, subtitle, amount, direction, status, timestamp, imageUrl = "", note = "" }) {
  return {
    id: text(id),
    title: text(title),
    subtitle: text(subtitle),
    amount: amountOf(amount),
    direction: text(direction),
    status: text(status),
    timestamp: Number(timestamp || 0),
    imageUrl: text(imageUrl),
    note: text(note)
  };
}


// MINGALARPAR_REPORT_TRIP_ANALYTICS_V1
async function reportTripAnalytics(api, actor, body) {
  requireStaffReportAccess(actor);
  const range = reportRange(body);
  const [trips, orders] = await Promise.all([
    listAll(api, TRIPS),
    listAll(api, ORDERS)
  ]);

  const periodTrips = trips.filter((row) => inRange(row.timestamp || row.endTime, range));
  const periodOrders = orders.filter((row) => inRange(row.timestamp, range) && row.isManualTrip !== true);
  const appTrips = periodTrips.filter((row) => row.isManualTrip !== true);
  const manualTrips = periodTrips.filter((row) => row.isManualTrip === true);

  const statusCount = (value) => periodOrders.filter((row) => normalized(row.status) === value).length;
  const acceptedOrders = periodOrders.filter((row) =>
    ["accepted", "assigned", "active", "arrived", "waiting"].includes(normalized(row.status))
  ).length;
  const inProgressOrders = statusCount("in_progress");

  const sumNumber = (rows, field) => rows.reduce((sum, row) => {
    const value = Number(row[field] || 0);
    return sum + (Number.isFinite(value) ? Math.max(0, value) : 0);
  }, 0);

  const totalDistanceKm = sumNumber(periodTrips, "distance");
  const appDistanceKm = sumNumber(appTrips, "distance");
  const manualDistanceKm = sumNumber(manualTrips, "distance");
  const totalFare = sumNumber(periodTrips, "cost");
  const appFare = sumNumber(appTrips, "cost");
  const manualFare = sumNumber(manualTrips, "cost");

  return {
    ...range,
    generatedAt: now(),
    orders: {
      created: periodOrders.length,
      completed: appTrips.length,
      cancelled: statusCount("cancelled"),
      pending: statusCount("pending"),
      accepted: acceptedOrders,
      inProgress: inProgressOrders
    },
    trips: {
      total: periodTrips.length,
      app: appTrips.length,
      manual: manualTrips.length,
      meter: periodTrips.filter((row) => row.isDongOrder !== true).length,
      dong: periodTrips.filter((row) => row.isDongOrder === true).length,
      totalDistanceKm,
      appDistanceKm,
      manualDistanceKm,
      totalFare,
      appFare,
      manualFare,
      averageDistanceKm: periodTrips.length > 0 ? totalDistanceKm / periodTrips.length : 0,
      averageFare: periodTrips.length > 0 ? Math.round(totalFare / periodTrips.length) : 0
    },
    topOrderCreators: topRows(periodOrders, {
      keyKeys: ["creatorId", "createdBy", "creatorName"],
      nameKeys: ["creatorName", "createdBy", "creatorId"],
      secondaryKeys: ["creatorId", "createdBy"]
    }),
    topAllDrivers: topRows(periodTrips, {
      keyKeys: ["driverId", "driverPhone", "driverName"],
      nameKeys: ["driverName", "driverId", "driverPhone"],
      secondaryKeys: ["driverId", "driverPhone"],
      includeSplit: true
    }),
    topAppDrivers: topRows(appTrips, {
      keyKeys: ["driverId", "driverPhone", "driverName"],
      nameKeys: ["driverName", "driverId", "driverPhone"],
      secondaryKeys: ["driverId", "driverPhone"]
    }),
    topManualDrivers: topRows(manualTrips, {
      keyKeys: ["driverId", "driverPhone", "driverName"],
      nameKeys: ["driverName", "driverId", "driverPhone"],
      secondaryKeys: ["driverId", "driverPhone"]
    })
  };
}

async function loadReportDetailSources(api, category) {
  const empty = {
    topups: [],
    walletHistory: [],
    withdrawals: [],
    redeems: [],
    trips: [],
    adminLedger: [],
    adminClears: [],
    orders: [],
    adminAccount: null,
    directTransfers: []
  };
  switch (category) {
    case "DEPOSITS":
      return { ...empty, topups: await listAll(api, TOPUPS) };
    case "WITHDRAWALS":
      return { ...empty, withdrawals: await listAll(api, WITHDRAWALS) };
    case "REDEEM_CODES":
      return { ...empty, redeems: await listAll(api, REDEEMS) };
    case "REDEEM_USAGE":
      return { ...empty, walletHistory: await listAll(api, WALLET_HISTORY) };
    case "APP_COMMISSION":
      return { ...empty, trips: await listAll(api, TRIPS) };
    case "ADMIN_COMMISSION_EARNED":
      return { ...empty, adminLedger: await listAll(api, ADMIN_LEDGER) };
    case "ADMIN_COMMISSION_CLEARED":
      return { ...empty, adminClears: await listAll(api, ADMIN_CLEARS) };
    case "DIRECT_TRANSFERS": {
      const [directTransfers, topups] = await Promise.all([
        listAll(api, DIRECT_TRANSFERS),
        listAll(api, TOPUPS)
      ]);
      return { ...empty, directTransfers, topups };
    }
    default:
      throw new ClientError("Unsupported report category", 400, "REPORT_CATEGORY_INVALID");
  }
}

async function reportDetails(api, actor, body) {
  requireStaffReportAccess(actor);
  const range = reportRange(body);
  const category = required(body.category, "category", 64).toUpperCase();
  const limit = integer(body.limit ?? 100, "limit", 20, 200);
  const offset = text(body.cursor).trim() ? integer(body.cursor, "cursor", 0, 1_000_000) : 0;
  const isSuperAdmin = ["superadmin", "admin"].includes(normalizedRole(actor.role));
  if (category === "DIRECT_TRANSFERS" && !isSuperAdmin) {
    throw new ClientError("Direct Transfer reports are SuperAdmin only", 403, "ROLE_FORBIDDEN");
  }
  const source = await loadReportDetailSources(api, category);
  let rows;
  switch (category) {
    case "DEPOSITS":
      rows = source.topups
        .filter((row) => inRange(row.timestamp, range) && normalized(row.type) === "deposit" && !isDirectTransferRecord(row))
        .map((row) => detailRow({
          id: row.$id || row.customId,
          title: `${text(row.userId) || "User"} • ${text(row.paymentMethod) || "Deposit"}`,
          subtitle: text(row.driverPhone),
          amount: row.amount,
          direction: "IN",
          status: row.status,
          timestamp: row.timestamp,
          imageUrl: row.slipUrl
        }));
      break;
    case "WITHDRAWALS":
      rows = source.withdrawals
        .filter((row) => inRange(row.requestedAt, range) || inRange(row.processedAt, range))
        .map((row) => detailRow({
          id: row.$id,
          title: `${text(row.requesterName) || text(row.requesterUserId)} • ${text(row.kpayNumber)}`,
          subtitle: `User ID ${text(row.requesterUserId)} • ${text(row.requesterPhone)}`,
          amount: row.amount,
          direction: "OUT",
          status: row.status,
          timestamp: Number(row.processedAt || 0) > 0 ? row.processedAt : row.requestedAt,
          imageUrl: row.payoutUrl,
          note: text(row.processedByName) ? `စစ်ဆေးသူ: ${text(row.processedByName)}` : ""
        }));
      break;
    case "REDEEM_CODES":
      rows = source.redeems
        .filter((row) => inRange(row.timestamp, range))
        .map((row) => detailRow({
          id: row.$id,
          title: text(row.code),
          subtitle: `ထုတ်ပေးသူ: ${text(row.createdByName) || text(row.createdBy) || "အမည်မသိ"}`,
          amount: row.amount,
          direction: normalized(row.status) === "used" ? "IN" : "PENDING",
          status: row.status,
          timestamp: row.timestamp,
          note: text(row.usedBy) ? `အသုံးပြုသူ: ${text(row.usedBy)}` : "မသုံးရသေးပါ"
        }));
      break;
    case "REDEEM_USAGE":
      rows = source.walletHistory
        .filter((row) => normalized(row.type) === "redeem_code" && inRange(row.timestamp, range))
        .map((row) => detailRow({
          id: row.$id,
          title: `${text(row.userId) || "User"} • Redeem Wallet Inflow`,
          subtitle: text(row.description),
          amount: row.amount,
          direction: "IN",
          status: "COMPLETED",
          timestamp: row.timestamp
        }));
      break;
    case "APP_COMMISSION":
      rows = source.trips
        .filter((row) => inRange(row.timestamp || row.endTime, range) && amountOf(row.appCommission) > 0)
        .map((row) => detailRow({
          id: row.$id || row.customId,
          title: `${text(row.orderDisplayIdV2) || text(row.visibleOrderId) || text(row.customId) || "Trip"} • ${text(row.driverName)}`,
          subtitle: `Driver ID ${text(row.driverId)} • Fare ${amountOf(row.cost).toLocaleString()} Ks`,
          amount: row.appCommission,
          direction: "IN",
          status: "EARNED",
          timestamp: row.timestamp || row.endTime
        }));
      break;
    case "ADMIN_COMMISSION_EARNED":
      rows = source.adminLedger
        .filter((row) => inRange(row.timestamp, range))
        .map((row) => detailRow({
          id: row.$id,
          title: `${text(row.orderDisplayIdV2) || text(row.visibleOrderId) || text(row.tripId)} • ${text(row.driverName)}`,
          subtitle: `Driver ID ${text(row.driverId)} • ${text(row.source)}`,
          amount: row.amount,
          direction: "LIABILITY_IN",
          status: "EARNED",
          timestamp: row.timestamp
        }));
      break;
    case "ADMIN_COMMISSION_CLEARED":
      rows = source.adminClears
        .filter((row) => inRange(row.requestedAt, range) || inRange(row.completedAt, range))
        .map((row) => detailRow({
          id: row.$id,
          title: `Admin Commission Clear • ${text(row.requestedByName)}`,
          subtitle: `Approvals ${Number(row.approvedCount || 0)}/${Number(row.requiredApproverCount || 0)}`,
          amount: row.amount,
          direction: normalized(row.status) === "completed" ? "OUT" : "PENDING",
          status: row.status,
          timestamp: Number(row.completedAt || 0) > 0 ? row.completedAt : row.requestedAt,
          note: normalized(row.status) === "completed" ? `Balance after ${amountOf(row.balanceAfter).toLocaleString()} Ks` : "Admin အားလုံး approval စောင့်နေသည်"
        }));
      break;
    case "DIRECT_TRANSFERS": {
      const v2Rows = source.directTransfers
        .filter((row) => inRange(row.timestamp, range))
        .map((row) => detailRow({
          id: row.$id,
          title: `${text(row.targetName) || text(row.targetUserId)} • Wallet`,
          subtitle: `လုပ်ဆောင်သူ: ${text(row.processedByName)} • User ID ${text(row.targetUserId)}`,
          amount: row.amount,
          direction: normalized(row.direction) === "withdraw" ? "OUT" : "IN",
          status: "COMPLETED",
          timestamp: row.timestamp,
          note: `V2 • ${text(row.direction).toUpperCase()}`
        }));
      const legacyRows = source.topups
        .filter((row) => inRange(row.timestamp, range) && isDirectTransferRecord(row) && normalized(row.status) !== "pending")
        .map((row) => detailRow({
          id: row.$id || row.customId,
          title: `${text(row.userId) || "User"} • Wallet`,
          subtitle: `${text(row.driverPhone)} • ${text(row.paymentMethod)}`,
          amount: row.amount,
          direction: normalized(row.type) === "withdraw" ? "OUT" : "IN",
          status: row.status || "COMPLETED",
          timestamp: row.timestamp,
          imageUrl: row.slipUrl,
          note: "Legacy Direct Transfer"
        }));
      rows = [...v2Rows, ...legacyRows];
      break;
    }
    default:
      throw new ClientError("Unsupported report category", 400, "REPORT_CATEGORY_INVALID");
  }
  rows.sort((a, b) => b.timestamp - a.timestamp || a.id.localeCompare(b.id));
  const page = rows.slice(offset, offset + limit);
  const nextOffset = offset + page.length;
  return {
    category,
    rows: page,
    totalCount: rows.length,
    nextCursor: nextOffset < rows.length ? String(nextOffset) : "",
    hasMore: nextOffset < rows.length
  };
}


async function reportHealthState(api) {
  const reportCollections = [
    TOPUPS,
    WALLET_HISTORY,
    WITHDRAWALS,
    REDEEMS,
    TRIPS,
    ADMIN_LEDGER,
    ADMIN_CLEARS,
    ORDERS,
    DIRECT_TRANSFERS
  ];
  await Promise.all(reportCollections.map((collectionId) =>
    api.list(collectionId, [query("limit", undefined, [1])])
  ));
  await api.maybeGet(ADMIN_ACCOUNT, "global");
  return {
    reportsReady: true,
    reportMaxRangeDays: Math.floor(REPORT_MAX_RANGE_MS / (24 * 60 * 60 * 1000)),
    reportSources: reportCollections.length + 1,
    directTransferReportSuperAdminOnly: true
  };
}

async function capabilityState(api) {
  const result = await api.list(SETTINGS, [query("limit", undefined, [2])]);
  if (result.documents.length !== 1) throw new ClientError("AppSettings must have one document", 409, "SETTINGS_INVALID");
  const settings = result.documents[0];
  return {
    orderIdV2Enabled: settings.orderIdV2Enabled === true,
    financeV2Enabled: settings.financeV2Enabled === true,
    cashWithdrawalEnabled: settings.cashWithdrawalEnabled === true,
    adminCommissionEnabled: settings.adminCommissionEnabled === true
  };
}

// MINGALARPAR_PRIORITY_RULES_V1
const ORDER_CANCELLATION_FEE_KS = 3000;
const PRIVATE_CHAT_MULTI_STOP_ENABLED = false;
// MINGALARPAR_CREATE3000_ACCEPT1500_DRIVER1000_V1_11
const DRIVER_ORDER_COMMISSION_PRESETS = Object.freeze([1000]);

function driverOrderCommissionFor(role, serviceFee, customServiceFee) {
  const canonical = {
    serviceFee: f5e1cNonnegativeInt(serviceFee, "serviceFee"),
    customServiceFee: f5e1cNonnegativeInt(customServiceFee, "customServiceFee")
  };
  if (normalizedRole(role) === "driver") {
    // New orders have exactly 1000 Ks creator commission. Accept the old UI's
    // legitimate 2000 preset as input, but never persist it on a new order.
    // The existing idempotent-order lookup occurs BEFORE this normalization,
    // so previously agreed orders/settlements are not retrospectively changed.
    if (![1000, 2000].includes(canonical.serviceFee) || canonical.customServiceFee !== 0) {
      throw new ClientError(
        "Driver order commission must be 1000 Ks",
        400,
        "DRIVER_ORDER_COMMISSION_INVALID"
      );
    }
    return { serviceFee: 1000, customServiceFee: 0 };
  }
  return canonical;
}

function roleStaffGateShouldRelease(staffOfferCount, claimedCount, declinedCount) {
  return staffOfferCount > 0 && claimedCount === 0 && declinedCount > 0;
}

function dispatchTypeForCreator(role, requestedType) {
  const canonical = text(requestedType || "GLOBAL").trim().toUpperCase();
  if (!new Set(["GLOBAL", "DISTANCE"]).has(canonical)) {
    throw new ClientError("dispatchType is invalid", 400, "DISPATCH_TYPE_INVALID");
  }
  // Staff may choose DISTANCE. Staff-first priority remains backend-only and
  // applies exclusively when a staff creator explicitly chooses GLOBAL.
  return canonical;
}

// MINGALARPAR_CUSTOMER_WORLD_ISOLATION_V1
const MANAGED_OPERATOR_ROLES = new Set(["admin", "monitor", "driver"]);
function isShadowSuperAdminRole(value) {
  return normalized(value).replace(/[\s_-]/g, "").replace(/role$/, "") in { superadmin: 1, superadministrator: 1 };
}
function managedRoleTransitionAllowed(currentRole, nextRole) {
  const current = normalizedRole(currentRole);
  const next = normalizedRole(nextRole);
  if (current === "customer") return next === "customer";
  if (!MANAGED_OPERATOR_ROLES.has(current)) return false;
  return MANAGED_OPERATOR_ROLES.has(next);
}
function canonicalManagedRole(value) {
  const role = normalizedRole(value);
  if (role === "admin") return "Admin";
  if (role === "monitor") return "Monitor";
  if (role === "driver") return "Driver";
  if (role === "customer") return "Customer";
  throw new ClientError("Managed role is invalid", 400, "MANAGED_ROLE_INVALID");
}
async function manageUserRole(api, actor, body) {
  hasRole(actor, ["admin"]); // legacy SuperAdmin normalizes to Admin; Monitor is intentionally excluded.
  const targetUserId = required(body.targetUserId, "targetUserId", 32);
  const nextWireRole = canonicalManagedRole(body.newRole);
  const target = await exactlyOne(api, USERS, "userId", targetUserId);
  if (isShadowSuperAdminRole(target.role)) {
    throw new ClientError("SuperAdmin identity is protected", 403, "SUPERADMIN_TARGET_PROTECTED");
  }
  if (!managedRoleTransitionAllowed(target.role, nextWireRole)) {
    throw new ClientError(
      "Customer and operator accounts cannot be converted by role mutation; delete and recreate the account instead",
      409,
      "ACCOUNT_WORLD_MUTATION_FORBIDDEN"
    );
  }
  if (text(target.role) === nextWireRole) {
    return { targetUserId, role: nextWireRole, changed: false };
  }
  await api.update(USERS, target.$id, { role: nextWireRole });
  return { targetUserId, role: nextWireRole, changed: true };
}

// MINGALARPAR_CUSTOMER_ALL_PAYMENT_3000_WALLET_GATE_V2
// Customer order eligibility is fixed business policy: Cash and Trip Wallet orders
// both require at least 3,000 Ks in customerTripBalance. No environment toggle can
// accidentally weaken or disable this gate.
function customerWalletOrderMinimumKs(){ return 3000; }
function customerOrderWalletStatusForAccount(account) {
  const minimumBalance = customerWalletOrderMinimumKs();
  const balance = integer(account?.customerTripBalance || 0, "customerTripBalance", 0);
  if (balance < minimumBalance) {
    throw new ClientError(
      `Customer Trip Wallet balance must be at least ${minimumBalance} Ks to create an order`,
      409,
      "LOW_CUSTOMER_TRIP_WALLET"
    );
  }
  return { eligible: true, balance, walletField: "customerTripBalance", minimumBalance };
}

// MINGALARPAR_CUSTOMER_EV_FIELDER_COMBINED_V2
// Keep the selected class immutable. EV and FIELDER share eligibility; legacy
// EV_FIELDER remains accepted during a staggered APK rollout.
function normalizeCustomerRequestedVehicleClass(value){
  const v=text(value).trim().toUpperCase();
  if(v==="EV"||v==="FIELDER"||v==="OTHERS"||v==="EV_FIELDER")return v;
  throw new ClientError("Vehicle class is invalid",400,"VEHICLE_CLASS_INVALID");
}

function vehicleClassEligibleForOrder(order, actorVehicleClass) {
  const rawRequired = text(order?.requestedVehicleClass || "FIELDER").trim().toUpperCase();
  const actual = text(actorVehicleClass).trim().toUpperCase();
  if (order?.customerPortalOrder === true) {
    const required = normalizeCustomerRequestedVehicleClass(rawRequired);
    if (required === "EV" || required === "FIELDER") return new Set(["EV", "FIELDER"]).has(actual);
    if (required === "EV_FIELDER") return new Set(["EV", "FIELDER"]).has(actual);
    if (required === "OTHERS") return new Set(["EV", "FIELDER", "OTHERS"]).has(actual);
    return false;
  }
  // Preserve the pre-existing non-customer rule: EV is strict; FIELDER remains legacy-broad.
  return rawRequired !== "EV" || actual === "EV";
}

// MINGALARPAR_SERVER_3000_ORDER_WALLET_AUTHORITY_V1
const ORDER_ACTION_MIN_WALLET_KS = 3000; // New App / Customer order creation; Manual uses the1500 action floor.
const ORDER_ACCEPT_MIN_WALLET_KS = 1500;
function orderActionMinimumFor(action) {
  return ["ACCEPT_ORDER", "CONNECT_ORDER_CUSTOMER", "START_ORDER", "CREATE_MANUAL_TRIP"].includes(action)
    ? ORDER_ACCEPT_MIN_WALLET_KS : ORDER_ACTION_MIN_WALLET_KS;
}

function orderActionWalletField(account) {
  return normalizedRole(account?.role) === "customer" ? "customerTripBalance" : "balance";
}

function orderActionWalletBalance(account) {
  const field = orderActionWalletField(account);
  return integer(account?.[field] || 0, field);
}

function orderActionWalletEligible(account, action = "CREATE_ORDER") {
  return orderActionWalletBalance(account) >= orderActionMinimumFor(action);
}

export const testHooks = Object.freeze({
  freshAcceptanceLocationFromPresence, announcementPublish, announcementRepeat, announcementDelete, announcementList,
  customerCompatibleApi, customerWalletRedeemCanonical, actorFromSession,
  customerFareQuote, customerQuotePoints, activeCustomerTariff, verifyCustomerQuote, customerSearchingCancel, customerProfileGet, customerProfileUpdate, customerWriteIdentity, customerOrdersPage, customerHomeOrders, customerDriverTracking, customerRideReceipt, customerRideGps, customerPrivateChatAccess, customerRouteEncode, customerRouteDecode, customerRouteForDriver, customerTrackingCoordinate, customerWalletStatus, publicCustomerRegister, issueSession, createOrderAuthoritatively, normalizeCustomerRequestedVehicleClass,
  normalizedRole,
  prefixFor,
  yangonDayKey,
  normalizeKpay,
  redeemCodeFor,
  coinRedemptionHistory,
  stableId,
  operationHash: (actorId, action, operationKey) => hash(`${actorId}:${action}:${operationKey}`),
  sessionTtlMs: SESSION_TTL_MS,
  txTtlSeconds: TX_TTL_SECONDS,
  reportRange,
  reportAccounting,
  reportBucketKey,
  isDirectTransferRecord,
  orderCancellationFeeKs: ORDER_CANCELLATION_FEE_KS,
  privateChatMultiStopEnabled: PRIVATE_CHAT_MULTI_STOP_ENABLED,
  driverOrderCommissionPresets: DRIVER_ORDER_COMMISSION_PRESETS,
  driverOrderCommissionFor,
  roleStaffGateShouldRelease,
  dispatchTypeForCreator,
  staffReportAccessAllowed,
  orderActionWalletField,
  orderActionWalletBalance,
  orderActionWalletEligible,
  orderActionMinimumWalletKs: ORDER_ACTION_MIN_WALLET_KS,
  orderAcceptMinimumWalletKs: ORDER_ACCEPT_MIN_WALLET_KS,
  orderActionMinimumFor,
  customerWalletOrderMinimumKs,
  customerOrderWalletStatusForAccount,
  normalizeCustomerRequestedVehicleClass,
  vehicleClassEligibleForOrder,
  managedRoleTransitionAllowed,
  directWithdrawalAccessAllowed, directAdjustmentAccessAllowed, directTargetWallet, directTransfer, listDirectTransfers,
  customerBankMethod, submitCustomerBankDeposit, reviewWalletDeposit, customerWalletHistory,
  customerOwnsOrder, customerJourneyStage, customerTrips, customerTripDetail, declineCustomerStaffOffer,
  customerWalletRedeemCode, createOrderAuthoritatively, createOrderDocumentSchemaSafe, customerNoteSchemaMismatch, customerNoteFieldForOrder, declineOrderOfferAuthoritatively,
  acceptOrderAuthoritatively, cancelOrderAuthoritatively, sd1MaxRevealAt, AppwriteError, ClientError
});

async function orderActionActorAccount(api, actor) {
  const userId = required(actor?.userId, "actor userId", 32);
  return canonicalActorAccount(api,actor);
}

async function requireOrderActionWallet(api, actor, action = "CREATE_ORDER") {
  // Fresh server wallet remains authoritative. Accept/connected-order START
  // share 1500; creation and new Manual trips keep the original 3000 floor.
  const account = await orderActionActorAccount(api, actor);
  const walletField = orderActionWalletField(account);
  const balance = orderActionWalletBalance(account);
  const minimumBalance = orderActionMinimumFor(action);
  if (!orderActionWalletEligible(account, action)) {
    throw new ClientError(
      `Wallet balance must be at least ${minimumBalance} Ks for this order action`,
      409,
      `LOW_ORDER_WALLET_${minimumBalance}`
    );
  }
  return { account, balance, walletField, minimumBalance };
}

async function orderActionWalletStatus(api, actor) {
  const account = await orderActionActorAccount(api, actor);
  if (normalizedRole(account.role) === "customer") {
    return customerOrderWalletStatusForAccount(account);
  }
  const status = await requireOrderActionWallet(api, actor);
  return {
    eligible: true,
    balance: status.balance,
    walletField: status.walletField,
    minimumBalance: status.minimumBalance
  };
}

function lifecycleIdentitySet(actor) {
  return new Set(
    [
      actor?.accountDocumentId,
      actor?.accountUserId,
      actor?.userId,
      actor?.publicUserId,
      actor?.phone,
      actor?.$id
    ]
      .map(v => normalized(v))
      .filter(Boolean)
  );
}

function lifecycleOrderAcceptedByActor(order, actor) {
  const caller = lifecycleIdentitySet(actor);
  return [order?.acceptedById, order?.acceptedByPublicId, order?.acceptedBy]
    .map(v => normalized(v))
    .filter(Boolean)
    .some(v => caller.has(v));
}

function lifecycleAcceptableStatus(value) {
  return new Set(["", "pending", "available", "active", "new"]).has(normalized(value));
}

// MINGALARPAR_SMART_DISPATCH_SD1
function sd1OfferId(orderId,userId){ return "sdo_"+hash(`${orderId}:${userId}`).slice(0,30); }
function sd1ClaimId(orderId){ return "sdc_"+hash(orderId).slice(0,30); }
function sd1DispatchType(order){
  return Number(order?.dispatchRevision||0)===1 ? text(order?.dispatchType).trim().toUpperCase() : "LEGACY";
}
async function sd1OfferForActor(api,orderId,actor,transactionId=""){
  const userId=text(actor?.userId).trim();
  if(!userId) throw new ClientError("Driver identity is missing",409,"DISPATCH_IDENTITY_MISSING");
  return api.maybeGet(DISPATCH_OFFERS,sd1OfferId(orderId,userId),transactionId);
}
async function sd1MaxRevealAt(api,orderId,fallback){
  // A production order previously exceeded 500 offers. Never derive claim
  // visibility from a silently truncated first page. Fresh-active fanout keeps
  // normal sets small; this bounded pagination protects legacy/abnormal sets.
  let offset=0,maxReveal=Number(fallback||0);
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
  throw new ClientError("Dispatch offer state is too large to verify safely",409,"DISPATCH_OFFER_STATE_TOO_LARGE");
}

// MINGALARPAR_ACCEPTANCE_SERVER_HARD_FRESHNESS_V1
// ActiveDriverLocation is primary. Its Android publisher already enforces the <=500m
// dispatch-quality gate; body fallback carries its measured accuracy explicitly.
const ACCEPT_LOCATION_MAX_AGE_MS = 120000;
const ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS = 30000;
const ACCEPT_LOCATION_MAX_ACCURACY_METERS = 500;

function acceptanceCoordinateValid(lat,lng){
  return Number.isFinite(lat) && Number.isFinite(lng) &&
    lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180 &&
    !(lat === 0 && lng === 0);
}

function acceptanceLocationCandidate(lat,lng,capturedAt,accuracyMeters,source){
  lat=Number(lat); lng=Number(lng); capturedAt=Number(capturedAt); accuracyMeters=Number(accuracyMeters);
  const t=now();
  if(!acceptanceCoordinateValid(lat,lng)) return null;
  if(!Number.isFinite(capturedAt) || capturedAt <= 0 || capturedAt > t + ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS) return null;
  if(t - capturedAt > ACCEPT_LOCATION_MAX_AGE_MS) return null;
  if(!Number.isFinite(accuracyMeters) || accuracyMeters < 0 || accuracyMeters > ACCEPT_LOCATION_MAX_ACCURACY_METERS) return null;
  return {lat,lng,capturedAt,accuracyMeters,source:text(source).trim() || "UNKNOWN"};
}

function acceptanceLocationFromBody(body){
  return acceptanceLocationCandidate(
    body?.acceptanceLat, body?.acceptanceLng, body?.acceptanceCapturedAt,
    body?.acceptanceAccuracyMeters, body?.acceptanceSource || "LOCAL"
  );
}

async function freshAcceptanceLocationFromPresence(api, phone){
  phone=text(phone).trim();
  if(!phone) return null;
  const page=await api.list("ActiveDriverLocation",[
    query("equal","phone",[phone]),
    query("orderDesc","$updatedAt"),
    query("limit",undefined,[10])
  ],true);
  const docs=page.documents||[];
  if(Number(page.total||docs.length)>10)
    throw new ClientError("Driver location state is too large to verify safely",409,"ACCEPTANCE_LOCATION_STATE_AMBIGUOUS");
  for(const row of docs){
    // Stored presence has no accuracy attribute. 500 is a conservative ceiling because
    // ActiveDriverPresenceManager refuses dispatch publication above 500m.
    // MINGALARPAR_ACCEPT_PRESENCE_SERVER_CLOCK_V1: the row's age is taken from Appwrite's
    // $updatedAt, so a phone whose clock is minutes off can still accept with a fresh row.
    const candidate=acceptanceLocationCandidate(row?.lat,row?.lng,Date.parse(text(row?.$updatedAt)),500,"PRESENCE");
    if(candidate) return candidate;
  }
  return null;
}


async function acceptOrderAuthoritatively(api, actor, body) {
  hasRole(actor, ["driver", "admin", "monitor"]);
  // CALLMETAXI_F5C1_ATOMIC_ACCEPT_V1
  // Fresh authoritative wallet gate for every role remains mandatory.
  const { account: acceptAccount } = await requireOrderActionWallet(api, actor, "ACCEPT_ORDER");

  const orderId = required(body.orderId, "orderId", 128);
  const driverName =
    text(body.driverName).trim() ||
    text(actor?.name).trim() ||
    text(actor?.userId).trim() ||
    "Driver";
  const carNo = text(body.carNo).trim();

  const acceptanceLocation =
    await freshAcceptanceLocationFromPresence(api, actor?.phone) ||
    acceptanceLocationFromBody(body);
  if(!acceptanceLocation){
    throw new ClientError(
      "Fresh driver location is required before accepting this order",
      409,
      "ACCEPTANCE_LOCATION_REQUIRED"
    );
  }

  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    // Transaction-scoped read is required for single-winner conflict detection.
    const order = await api.get(ORDERS, orderId, transactionId);
    // MINGALARPAR_SINGLE_UNSTARTED_ACCEPT_LOCK_V1
    const acceptActorAccount = await api.get(USERS, actor.$id, transactionId);
    const existingConnectedOrderId = text(acceptActorAccount?.connectedOrderId).trim();
    if (existingConnectedOrderId && existingConnectedOrderId !== orderId) {
      let connectedOrder = null;
      try {
        connectedOrder = await api.get(ORDERS, existingConnectedOrderId, transactionId);
      } catch (connectedReadError) {
        const connectedReadCode = Number(connectedReadError?.code ?? connectedReadError?.status ?? 0);
        if (connectedReadCode !== 404) throw connectedReadError;
      }
      if (connectedOrder) {
        const connectedStatus = normalized(connectedOrder.status);
        const releasedByStart = connectedStatus === "in_progress";
        const terminal = new Set(["completed", "cancelled", "canceled", "rejected"]).has(connectedStatus);
        if (!releasedByStart && !terminal && connectedOrder.iceOrder !== true) {
          throw new ClientError("လက်ခံထားသော Order ကို စတင်ပြီးမှ အခြား Order လက်ခံနိုင်ပါသည်။", 409, "DRIVER_HAS_UNSTARTED_ACCEPTED_ORDER");
        }
      }
    }

    const requiredVehicleClass = text(order?.requestedVehicleClass || "FIELDER").trim().toUpperCase();
    const actorVehicleClass = text(acceptAccount?.vehicleClass).trim().toUpperCase();
    if (!vehicleClassEligibleForOrder(order, actorVehicleClass)) {
      throw new ClientError(
        `This order requires vehicle class ${requiredVehicleClass}`,
        403,
        "VEHICLE_CLASS_MISMATCH"
      );
    }

    if (order?.iceOrder === true) {
      throw new ClientError("Order is frozen", 409, "ORDER_FROZEN");
    }
    if (!lifecycleAcceptableStatus(order?.status)) {
      throw new ClientError(
        "Order is no longer available",
        409,
        "ORDER_NOT_AVAILABLE"
      );
    }

    const smartType=sd1DispatchType(order);
    if (order.customerPortalOrder === true && smartType === "GLOBAL" && ["", "STAFF"].includes(text(order.dispatchWave).toUpperCase())) {
      hasRole(actor, ["admin", "monitor"]);
      const staffOffer = await sd1OfferForActor(api, orderId, actor, transactionId);
      if (!staffOffer || text(staffOffer.wave).toUpperCase() !== "STAFF")
        throw new ClientError("Customer staff review is active", 403, "CUSTOMER_STAFF_REVIEW");
    }
    if(smartType!=="LEGACY"){
      const excluded=new Set(Array.isArray(order?.excludedDriverIds)?order.excludedDriverIds.map(v=>text(v).trim()).filter(Boolean):[]);
      if(excluded.has(text(actor?.userId).trim())||excluded.has(text(actor?.phone).trim()))
        throw new ClientError("Driver is excluded",403,"DISPATCH_EXCLUDED");

      const offer=await sd1OfferForActor(api,orderId,actor,transactionId);
      if(!offer || text(offer.status).toUpperCase()!=="OFFERED")
        throw new ClientError("Order was not offered to this driver",403,"DISPATCH_NOT_OFFERED");
      if(Date.now()<Number(offer.acceptNotBefore||0))
        throw new ClientError("Accept is still locked",409,"ACCEPT_LOCKED");
      const claimId=sd1ClaimId(orderId);
      if(await api.maybeGet(DISPATCH_CLAIMS,claimId,transactionId))
        throw new ClientError("Order is no longer available",409,"ORDER_NOT_AVAILABLE");

      const revealAt=await sd1MaxRevealAt(api,orderId,Date.now());
      await api.create(DISPATCH_CLAIMS,claimId,{
        orderId,
        winnerUserId:text(actor?.userId),
        winnerPhone:text(actor?.phone),
        winnerName:driverName,
        carNo,
        dispatchType:smartType,
        claimedAt:Date.now(),
        revealAt,
        published:false
      },transactionId);
      await api.update(DISPATCH_OFFERS,offer.$id,{status:"CLAIMED"},transactionId);
      await api.update(ORDERS,orderId,{
        dispatchHasClaim:true,
        dispatchClaimRevealAt:revealAt,
        dispatchWave:text(offer.wave)
      },transactionId);
    } else {
      await api.update(
        ORDERS,
        orderId,
        {
          status: "accepted",
          acceptedBy: text(actor?.phone),
          acceptedById: text(actor?.userId),
          acceptedByName: driverName,
          carNo
        },
        transactionId
      );
    }

    try {
      // acceptance + per-user mutex commit together
    await api.update(USERS, actor.$id, { connectedOrderId: orderId }, transactionId);
    await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      // Concurrent mutation => this caller loses the accept race.
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError(
          "Order is no longer available",
          409,
          "ORDER_NOT_AVAILABLE"
        );
      }
      throw exception;
    }

    const finalOrder=await api.get(ORDERS,orderId);
    if(finalOrder.customerPortalOrder===true) {try{await publishCustomerAcceptanceGps(api,actor,finalOrder,acceptanceLocation,body);}catch{}}
    return {
      orderId,
      status: sd1DispatchType(finalOrder)==="LEGACY" ? "accepted" : "claimed",
      acceptedBy:text(actor?.phone),
      acceptedById:text(actor?.userId),
      acceptedByName:driverName,
      carNo,
      dispatchType:sd1DispatchType(finalOrder),
      revealAt:Number(finalOrder?.dispatchClaimRevealAt||0),
      acceptanceLat:Number(acceptanceLocation.lat),
      acceptanceLng:Number(acceptanceLocation.lng),
      acceptanceLocationAt:Number(acceptanceLocation.capturedAt),
      acceptanceAccuracyMeters:Number(acceptanceLocation.accuracyMeters),
      acceptanceLocationSource:text(acceptanceLocation.source)
    };
  } catch (exception) {
    if (!committed) {
      try {
        await api.rollback(transactionId);
      } catch {}
    }
    throw exception;
  }
}


// MINGALARPAR_F1C_CONNECTED_ORDER_AUTHORITY_V2
// MINGALARPAR_SCHEDULED_ORDER_CONNECTION_FREE_V1
// MINGALARPAR_EXCLUSIVE_CONNECTED_ORDER_SERVER_V1
async function connectedOrderActorState(api, actor, transactionId = null) {
  // MINGALARPAR_CONNECTED_AUTHORITY_SOURCE_REPAIR_V1_8
  // actor.$id is the actual UserAccount returned by actorFromSession.
  const accountDocumentId = required(actor?.$id, "accountDocumentId", 128);
  const account = await api.get(USERS, accountDocumentId, transactionId || "");
  const rawConnectedOrderId = text(account?.connectedOrderId).trim();
  let connectedOrderId = rawConnectedOrderId;
  let scheduledConnectedOrderId = "";
  let terminalConnectedOrderId = "";
  let terminalStatus = "";
  if (rawConnectedOrderId) {
    try {
      const connectedOrder = await api.get(ORDERS, rawConnectedOrderId, transactionId || "");
      if (connectedOrder?.isScheduled === true) {
        connectedOrderId = "";
        scheduledConnectedOrderId = rawConnectedOrderId;
      } else if (
        text(connectedOrder?.$id) === rawConnectedOrderId &&
        lifecycleOrderAcceptedByActor(connectedOrder, actor) &&
        // MINGALARPAR_FROZEN_CONNECTED_ORDER_RELEASE_V1: a frozen order no longer blocks Start
        (new Set(["completed", "cancelled", "frozen"]).has(normalized(connectedOrder?.status)) || connectedOrder?.iceOrder === true)
      ) {
        // MINGALARPAR_TERMINAL_CONNECTED_ORDER_RECOVERY_V1_9
        // A positively read, owned terminal order is not an active connection.
        // Missing/unreadable/unknown/other-owner references remain fail closed.
        connectedOrderId = "";
        terminalConnectedOrderId = rawConnectedOrderId;
        terminalStatus = normalized(connectedOrder.status);
      }
    } catch (exception) {
      // No permission/read/network error may unlock another normal order.
    }
  }
  return {
    accountDocumentId,
    connectedOrderId,
    rawConnectedOrderId,
    scheduledConnectedOrderId,
    terminalConnectedOrderId,
    terminalStatus,
    scheduledConnectionIgnored: Boolean(scheduledConnectedOrderId)
  };
}

async function connectedOrderAcceptedDriverAccount(
  api,
  order,
  transactionId = null
) {
  const candidates = [
    ["userId", text(order?.acceptedById).trim()],
    ["phone", text(order?.acceptedBy).trim()]
  ];

  for (const [field, value] of candidates) {
    if (!value) continue;
    const result = await api.list(
      USERS,
      [query("equal", field, [value]), query("limit", undefined, [2])]
    );
    if (result.documents.length !== 1) continue;
    const lookup = result.documents[0];
    return transactionId
      ? await api.get(USERS, lookup.$id, transactionId)
      : lookup;
  }
  return null;
}

async function getConnectedOrderStateAuthoritatively(api, actor) {
  let state = await connectedOrderActorState(api, actor);
  if (state.terminalConnectedOrderId) {
    // Repair only the caller's still-matching terminal reference, transactionally.
    // No real order/finance lifecycle is changed; same-status write is a race fence.
    const transaction = await api.createTransaction();
    const tx = required(transaction?.$id, "transactionId", 128);
    let committed = false;
    try {
      const latest = await connectedOrderActorState(api, actor, tx);
      if (latest.terminalConnectedOrderId) {
        await api.stage(tx, [
          { action: "update", databaseId: DATABASE_ID, collectionId: ORDERS,
            documentId: latest.terminalConnectedOrderId, data: { status: latest.terminalStatus } },
          { action: "update", databaseId: DATABASE_ID, collectionId: USERS,
            documentId: latest.accountDocumentId, data: { connectedOrderId: "" } }
        ]);
        await api.commit(tx);
        committed = true;
      } else {
        await api.rollback(tx);
        committed = true;
      }
    } catch (exception) {
      if (!committed) { try { await api.rollback(tx); } catch {} }
      throw exception;
    }
    state = await connectedOrderActorState(api, actor);
  }
  return {
    connectedOrderId: state.connectedOrderId,
    scheduledOrderConnectionFree: true,
    scheduledConnectionIgnored: state.scheduledConnectionIgnored === true
  };
}

// MINGALARPAR_ADMIN_CONNECTED_ORDER_UNLOCK_V1
function requireExactAdmin(actor) {
  if (normalizedRole(actor?.role) !== "admin") {
    throw new ClientError(
      "Admin role is required",
      403,
      "ADMIN_ONLY"
    );
  }
}

async function adminGetOrderConnectionStateAuthoritatively(api, actor, body) {
  requireExactAdmin(actor);
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get(ORDERS, orderId);

  if (order?.isManualTrip === true || order?.isScheduled === true) {
    return {
      orderId,
      connected: false,
      connectedOrderId: "",
      scheduledOrderConnectionFree: order?.isScheduled === true,
      driverUserId: text(order?.acceptedById),
      driverPhone: text(order?.acceptedBy)
    };
  }

  const driverAccount = await connectedOrderAcceptedDriverAccount(api, order);
  if (!driverAccount) {
    return {
      orderId,
      connected: false,
      connectedOrderId: "",
      driverUserId: text(order?.acceptedById),
      driverPhone: text(order?.acceptedBy)
    };
  }

  const connectedOrderId = text(driverAccount.connectedOrderId).trim();
  return {
    orderId,
    connected: connectedOrderId === orderId,
    connectedOrderId,
    driverUserId: text(driverAccount.userId),
    driverPhone: text(driverAccount.phone)
  };
}

async function adminUnlockConnectedOrderAuthoritatively(api, actor, body) {
  requireExactAdmin(actor);
  const orderId = required(body.orderId, "orderId", 128);

  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    if (order?.isManualTrip === true) {
      throw new ClientError(
        "Manual trip does not use connected-order lock",
        409,
        "CONNECTED_ORDER_MANUAL_NOT_SUPPORTED"
      );
    }

    const driverAccount = await connectedOrderAcceptedDriverAccount(
      api,
      order,
      transactionId
    );
    if (!driverAccount) {
      throw new ClientError(
        "Accepted driver account was not found",
        404,
        "CONNECTED_ORDER_DRIVER_NOT_FOUND"
      );
    }

    const connectedOrderId = text(driverAccount.connectedOrderId).trim();
    if (!connectedOrderId) {
      try { await api.rollback(transactionId); } catch {}
      return {
        orderId,
        unlocked: false,
        alreadyUnlocked: true,
        connectedOrderId: ""
      };
    }

    if (connectedOrderId !== orderId) {
      throw new ClientError(
        "Driver is connected to another App Order",
        409,
        "CONNECTED_ORDER_ADMIN_TARGET_CHANGED"
      );
    }

    await api.update(
      USERS,
      driverAccount.$id,
      { connectedOrderId: "" },
      transactionId
    );

    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError(
          "Connected-order state changed concurrently",
          409,
          "CONNECTED_ORDER_STATE_CHANGED"
        );
      }
      throw exception;
    }

    return {
      orderId,
      unlocked: true,
      alreadyUnlocked: false,
      connectedOrderId: ""
    };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

async function connectOrderCustomerAuthoritatively(api, actor, body) {
  // MINGALARPAR_CONNECT_SINGLE_TRANSACTION_V1_8
  // Replace the obsolete clear-on-contact routine, not the authorization policy.
  await requireOrderActionWallet(api, actor, "CONNECT_ORDER_CUSTOMER");
  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let finalized = false;
  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    const status = normalized(order?.status);
    if (!lifecycleOrderAcceptedByActor(order, actor)) {
      throw new ClientError("Order belongs to another driver", 403, "ORDER_DRIVER_MISMATCH");
    }
    if (!new Set(["accepted", "assigned", "active", "in_progress"]).has(status)) {
      throw new ClientError("Order cannot be connected from its current state", 409, "CONNECTED_ORDER_STATE_INVALID");
    }
    const state = await connectedOrderActorState(api, actor, transactionId);
    const exempt = order?.isManualTrip === true || order?.isScheduled === true || order?.distanceOver100m === true;
    // Exempt contacts never write an unrelated normal lock, nor re-lock departure.
    if (exempt || (status === "in_progress" && !state.connectedOrderId)) {
      await api.rollback(transactionId);
      finalized = true;
      return { orderId, status, connectedOrderId: state.connectedOrderId,
        lockAcquired: false, persistenceVerified: false };
    }
    if (state.connectedOrderId && state.connectedOrderId !== orderId) {
      throw new ClientError("Another App Order is already connected", 409, "CONNECTED_ORDER_EXCLUSIVE_LOCK");
    }
    // Both documents participate: serialize contact vs contact/START/cancel/distance.
    // The status write is a same-value conflict guard, not a lifecycle transition.
    await api.stage(transactionId, [
      { action: "update", databaseId: DATABASE_ID, collectionId: ORDERS,
        documentId: orderId, data: { status: order.status } },
      { action: "update", databaseId: DATABASE_ID, collectionId: USERS,
        documentId: state.accountDocumentId, data: { connectedOrderId: orderId } }
    ]);
    await api.commit(transactionId);
    finalized = true;
    const saved = await api.get(USERS, state.accountDocumentId);
    if (text(saved?.connectedOrderId).trim() !== orderId) {
      throw new ClientError("Customer connection lock could not be persisted", 409, "CONNECTED_ORDER_PERSISTENCE_FAILED");
    }
    return { orderId, status, connectedOrderId: orderId,
      lockAcquired: true, persistenceVerified: true };
  } catch (exception) {
    if (!finalized) { try { await api.rollback(transactionId); } catch {} }
    if (exception instanceof AppwriteError && exception.status === 409) {
      throw new ClientError("Connected-order state changed concurrently", 409, "CONNECTED_ORDER_STATE_CHANGED");
    }
    throw exception;
  }
}

// MINGALARPAR_CONNECTED_ORDER_PERSISTENCE_POSTCONDITION_V1
async function connectOrderCustomerPersistenceV1(api, actor, body) {
  // MINGALARPAR_CONNECT_COMPAT_DELEGATE_V1_8
  // Keep the dispatch entry point; authority and verification now share one transaction.
  return connectOrderCustomerAuthoritatively(api, actor, body);
}


async function startOrderAuthoritatively(api, actor, body) {
  // CALLMETAXI_F5D1_START_TX_V1
  await requireOrderActionWallet(api, actor, "START_ORDER");

  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    // MINGALARPAR_EXCLUSIVE_CONNECTED_ORDER_START_PRESERVE_V1
    const exclusiveConnectedState = await connectedOrderActorState(
      api,
      actor,
      transactionId
    );
    if (
      exclusiveConnectedState.connectedOrderId &&
      exclusiveConnectedState.connectedOrderId !== orderId
    ) {
      throw new ClientError(
        "Only the connected App Order can be started",
        409,
        "CONNECTED_ORDER_EXCLUSIVE_LOCK"
      );
    }

    const status = normalized(order?.status);

    if (!lifecycleOrderAcceptedByActor(order, actor)) {
      throw new ClientError(
        "Order belongs to another driver",
        403,
        "ORDER_DRIVER_MISMATCH"
      );
    }

    const duplicate = status === "in_progress";

    const connectionState =
      await connectedOrderActorState(api, actor, transactionId);

    if (
      !duplicate &&
      connectionState.connectedOrderId &&
      connectionState.connectedOrderId !== orderId
    ) {
      throw new ClientError(
        "Another connected App Order must be started first",
        409,
        "CONNECTED_ORDER_START_BLOCKED"
      );
    }

    if (!duplicate && !new Set(["accepted", "assigned", "active"]).has(status)) {
      throw new ClientError(
        "Order cannot be started from its current state",
        409,
        "ORDER_START_STATE_INVALID"
      );
    }

    // Even an idempotent in_progress retry stages the same value so commit
    // still detects a concurrent state change after our transaction read.
    await api.update(
      ORDERS,
      orderId,
      { status: "in_progress" },
      transactionId
    );

    // MINGALARPAR_START_RETAINS_CONNECTION_UNTIL_DISTANCE_V1_8
    // START preserves this connection; distance/departure or cancellation releases it.
    // The same-value write serializes START vs CONNECT on the UserAccount row.
    if (!duplicate || connectionState.connectedOrderId === orderId) {
      await api.update(
        USERS,
        connectionState.accountDocumentId,
        {
          connectedOrderId: connectionState.connectedOrderId
        },
        transactionId
      );
    }

    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError(
          "Order state changed while starting",
          409,
          "ORDER_START_STATE_CHANGED"
        );
      }
      throw exception;
    }

    return { orderId, status: "in_progress", duplicate };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

// CALLMETAXI_F5H3_MANUAL_TIMESTAMP_RESPONSE_V1
function manualTripEpochMillis(value) {
  const numeric = Number(value);
  if (Number.isFinite(numeric) && numeric > 0) {
    const epoch = Math.trunc(numeric);
    if (Number.isSafeInteger(epoch)) return epoch;
  }
  return Date.now();
}

async function createManualTripAuthoritatively(api, actor, body) {
  // CALLMETAXI_F5D1_MANUAL_IDEMPOTENT_V1
  await requireOrderActionWallet(api, actor, "CREATE_MANUAL_TRIP");

  const orderDocumentId = required(
    body.orderDocumentId,
    "orderDocumentId",
    128
  );
  const operationKey = required(body.operationKey, "operationKey", 256);
  const mode = normalized(body.mode);
  if (!new Set(["meter", "dong"]).has(mode)) {
    throw new ClientError("Invalid manual trip mode", 400, "INVALID_MANUAL_MODE");
  }

  const isDongOrder = mode === "dong";
  const dongPrice = isDongOrder
    ? Math.max(0, integer(body.dongPrice || 0, "dongPrice"))
    : 0;

  // Server owns order-number allocation. The actor is part of the allocator's
  // idempotency key, so the same operationKey recovers the same reservation.
  const allocation = await allocateOrderId(api, actor, {
    source: "manual",
    mode,
    operationKey
  });
  const displayId = required(allocation?.displayId, "displayId", 64);
  const reservationId = required(allocation?.reservationId, "reservationId", 128);

  const settingsResult = await api.list(
    "AppSettings",
    [query("limit", undefined, [1])]
  );
  const settings = settingsResult.documents?.[0] || {};

  const appCommission = Math.max(
    0,
    integer(settings.appCommission || 0, "appCommission")
  );
  const adminOrderCommission = Math.max(
    0,
    integer(
      settings.adminOrderFee ||
        settings.adminOrderCommission ||
        0,
      "adminOrderCommission"
    )
  );

  const driverName =
    text(body.driverName).trim() ||
    text(actor?.name).trim() ||
    text(actor?.userId).trim() ||
    "Driver";
  const carNo = text(body.carNo).trim();

  const existing = await api.maybeGet(ORDERS, orderDocumentId);
  if (existing) {
    if (
      existing?.isManualTrip !== true ||
      !lifecycleOrderAcceptedByActor(existing, actor)
    ) {
      throw new ClientError(
        "Manual trip document already belongs to another operation",
        409,
        "MANUAL_TRIP_DOCUMENT_CONFLICT"
      );
    }

    // Retry recovery: if RideOrder exists but a prior bind failed, retry bind
    // and return success only after the reservation is bound.
    await bindOrderId(api, actor, { reservationId, orderDocumentId });
    const recovered = await api.get(ORDERS, orderDocumentId);

    return {
      orderId: orderDocumentId,
      displayId:
        text(recovered?.orderDisplayIdV2) ||
        text(recovered?.visibleOrderId) ||
        displayId,
      status: normalized(recovered?.status) || "in_progress",
      isManualTrip: true,
      isDongOrder: recovered?.isDongOrder === true,
      dongPrice: integer(recovered?.dongPrice || dongPrice, "dongPrice"),
      appCommission: integer(
        recovered?.appCommission || appCommission,
        "appCommission"
      ),
      adminOrderCommission: integer(
        recovered?.adminOrderCommission || adminOrderCommission,
        "adminOrderCommission"
      ),
      acceptedBy: text(recovered?.acceptedBy) || text(actor?.phone),
      acceptedById: text(recovered?.acceptedById) || text(actor?.userId),
      acceptedByName: text(recovered?.acceptedByName) || driverName,
      carNo: text(recovered?.carNo) || carNo,
      timestamp: manualTripEpochMillis(recovered?.timestamp),
      recovered: true
    };
  }

  const now = Date.now();
  const data = {
    customId: orderDocumentId,
    customerPhone: "",
    pickupAddress: "",
    dropoffAddress: "",
    mapLink: "",
    audioBase64: "",
    status: "in_progress",
    createdBy: "",
    creatorId: "",
    creatorName: "",
    acceptedBy: text(actor?.phone),
    acceptedByName: driverName,
    acceptedById: text(actor?.userId),
    carNo,
    iceOrder: false,
    timestamp: now,
    visibleOrderId: displayId,
    isManualTrip: true,
    isDongOrder,
    dongPrice,
    appCommission,
    adminOrderCommission,
    serviceFee: 0,
    customServiceFee: 0,
    domeFee: 0,
    isAdminOrder: true,
    excludedDriverIds: [],
    orderDisplayIdV2: displayId,
    orderIdSchemeVersion: 2
  };

  try {
    // MINGALARPAR_F1C_CONNECTED_BLOCKS_NEW_MANUAL_V4
    // Existing-manual idempotent/recovery branches above are preserved.
    // Only a NEW manual order reaches this transaction gate.
    const connectionGuardTransaction = await api.createTransaction();
    const connectionGuardTransactionId = required(
      connectionGuardTransaction?.$id,
      "transactionId",
      128
    );
    let connectionGuardCommitted = false;

    try {
      // MINGALARPAR_EXCLUSIVE_CONNECTED_ORDER_MANUAL_TX_V1
      // V1.2: existing transaction reused; nested transaction forbidden.
      const connectionState = await connectedOrderActorState(
        api,
        actor,
        connectionGuardTransactionId
      );

      if (connectionState.connectedOrderId) {
        throw new ClientError(
          "Connected App Order must be started before a new manual trip",
          409,
          "MANUAL_TRIP_CONNECTED_ORDER_BLOCKED"
        );
      }

      // Serialize CONNECT vs NEW-MANUAL against the same UserAccount row.
      await api.update(
        USERS,
        connectionState.accountDocumentId,
        { connectedOrderId: "" },
        connectionGuardTransactionId
      );

      await api.create(
        ORDERS,
        orderDocumentId,
        data,
        connectionGuardTransactionId
      );

      try {
        await api.commit(connectionGuardTransactionId);
        connectionGuardCommitted = true;
      } catch (exception) {
        if (exception instanceof AppwriteError && exception.status === 409) {
          throw new ClientError(
            "Connected-order state changed while creating manual trip",
            409,
            "MANUAL_TRIP_CONNECTION_STATE_CHANGED"
          );
        }
        throw exception;
      }
    } catch (exception) {
      if (!connectionGuardCommitted) {
        try { await api.rollback(connectionGuardTransactionId); } catch {}
      }
      throw exception;
    }
  } catch (exception) {
    // A retry can race with the first attempt after allocation. Recover only
    // the same actor's manual document; never overwrite another operation.
    if (!(exception instanceof AppwriteError && exception.status === 409)) {
      throw exception;
    }
    const raced = await api.get(ORDERS, orderDocumentId);
    if (
      raced?.isManualTrip !== true ||
      !lifecycleOrderAcceptedByActor(raced, actor)
    ) {
      throw new ClientError(
        "Manual trip document conflict",
        409,
        "MANUAL_TRIP_DOCUMENT_CONFLICT"
      );
    }
  }
  // Binding is no longer best-effort on Android. If this fails, the server
  // action fails. A retry uses the same allocation and recovers the existing
  // RideOrder, then retries this bind before returning success.
  await bindOrderId(api, actor, { reservationId, orderDocumentId });
  const finalOrder = await api.get(ORDERS, orderDocumentId);

  return {
    orderId: orderDocumentId,
    displayId:
      text(finalOrder?.orderDisplayIdV2) ||
      text(finalOrder?.visibleOrderId) ||
      displayId,
    status: normalized(finalOrder?.status) || "in_progress",
    isManualTrip: true,
    isDongOrder: finalOrder?.isDongOrder === true,
    dongPrice: integer(finalOrder?.dongPrice || dongPrice, "dongPrice"),
    appCommission: integer(
      finalOrder?.appCommission || appCommission,
      "appCommission"
    ),
    adminOrderCommission: integer(
      finalOrder?.adminOrderCommission || adminOrderCommission,
      "adminOrderCommission"
    ),
    acceptedBy: text(finalOrder?.acceptedBy) || text(actor?.phone),
    acceptedById: text(finalOrder?.acceptedById) || text(actor?.userId),
    acceptedByName: text(finalOrder?.acceptedByName) || driverName,
    carNo: text(finalOrder?.carNo) || carNo,
    timestamp: manualTripEpochMillis(finalOrder?.timestamp),
    recovered: false
  };
}

// CALLMETAXI_F5E1A_LOW_RISK_AUTHORITY_V1
function lifecycleStaffActor(actor) {
  return new Set(["superadmin", "admin", "monitor"]).has(
    normalizedRole(actor?.role)
  );
}

function requireCreatorOrStaff(actor, order) {
  if (lifecycleStaffActor(actor) || lifecycleCreatorAllowed(actor, order)) return;
  throw new ClientError(
    "Order creator or staff permission is required",
    403,
    "ORDER_PERMISSION_DENIED"
  );
}

function requireAcceptedDriverOrStaff(actor, order) {
  if (lifecycleStaffActor(actor) || lifecycleOrderAcceptedByActor(order, actor)) return;
  throw new ClientError(
    "Accepted driver or staff permission is required",
    403,
    "ORDER_DRIVER_MISMATCH"
  );
}

async function runOrderMutationTransaction(api, orderId, callback, conflictCode) {
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    const result = await callback(order, transactionId);
    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError(
          "Order state changed while applying this action",
          409,
          conflictCode
        );
      }
      throw exception;
    }
    return result;
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

async function setOrderFreezeAuthoritatively(api, actor, body) {
  const fixedOrder=await api.get(ORDERS,required(body.orderId,"orderId",128));
  if(fixedOrder.customerPortalOrder===true && fixedOrder.isDongOrder===true) throw new ClientError("Fixed Customer fare cannot be frozen",409,"CUSTOMER_FIXED_FARE_LOCKED");
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      requireCreatorOrStaff(actor, order);
      const status = normalized(order?.status);
      if (new Set(["completed", "cancelled"]).has(status)) {
        throw new ClientError(
          "Archived orders cannot be frozen",
          409,
          "ORDER_FREEZE_STATE_INVALID"
        );
      }
      const duplicate = status === "frozen" && order?.iceOrder === true;
      await api.update(
        ORDERS,
        orderId,
        { status: "frozen", iceOrder: true },
        transactionId
      );
      return { orderId, status: "frozen", iceOrder: true, duplicate };
    },
    "ORDER_FREEZE_STATE_CHANGED"
  );
}

async function markOrderDistanceThresholdAuthoritatively(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      requireAcceptedDriverOrStaff(actor, order);
      const status = normalized(order?.status);
      if (!new Set(["accepted", "in_progress", "completed"]).has(status)) {
        throw new ClientError(
          "Distance threshold is not valid for this order state",
          409,
          "ORDER_DISTANCE_STATE_INVALID"
        );
      }
      const duplicate = order?.distanceOver100m === true;
      await api.update(
        ORDERS,
        orderId,
        { distanceOver100m: true },
        transactionId
      );
      // MINGALARPAR_EXCLUSIVE_CONNECTED_ORDER_DISTANCE_RELEASE_V1
      const exclusiveDistanceDriver = await connectedOrderAcceptedDriverAccount(
        api, order, transactionId
      );
      if (text(exclusiveDistanceDriver?.connectedOrderId).trim() === orderId) {
        await api.update(
          USERS,
          exclusiveDistanceDriver.$id,
          { connectedOrderId: "" },
          transactionId
        );
      }
      return { orderId, distanceOver100m: true, duplicate };
    },
    "ORDER_DISTANCE_STATE_CHANGED"
  );
}

async function declineOrderForDriverAuthoritatively(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      const status = normalized(order?.status);
      if (!lifecycleAcceptableStatus(status)) {
        throw new ClientError(
          "Order is no longer available",
          409,
          "ORDER_NOT_AVAILABLE"
        );
      }
      const before = new Set(
        Array.isArray(order?.excludedDriverIds)
          ? order.excludedDriverIds.map(v => text(v).trim()).filter(Boolean)
          : []
      );
      const excluded = new Set(before);
      const phone = text(actor?.phone).trim();
      const userId = text(actor?.userId).trim();
      if (phone) excluded.add(phone);
      if (userId) excluded.add(userId);
      const duplicate =
        (!phone || before.has(phone)) &&
        (!userId || before.has(userId));
      await api.update(
        ORDERS,
        orderId,
        { excludedDriverIds: [...excluded] },
        transactionId
      );
      return { orderId, excludedDriverIds: [...excluded], duplicate };
    },
    "ORDER_DECLINE_STATE_CHANGED"
  );
}

async function deleteArchivedOrderAuthoritatively(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      const status = normalized(order?.status);
      if (!new Set(["completed", "cancelled"]).has(status)) {
        throw new ClientError(
          "Only completed or cancelled orders can be deleted",
          409,
          "ORDER_DELETE_STATE_INVALID"
        );
      }
      await api.delete(ORDERS, orderId, transactionId);
      return { orderId, deleted: true, status };
    },
    "ORDER_DELETE_STATE_CHANGED"
  );
}

async function setOrderStatusAuthorized(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const newStatus = normalized(required(body.status, "status", 32));

  const forbidden = new Set([
    "accepted",
    "in_progress",
    "cancelled",
    "completed"
  ]);
  if (forbidden.has(newStatus)) {
    throw new ClientError(
      "Use the dedicated lifecycle action for this status",
      409,
      "ORDER_STATUS_DEDICATED_ACTION_REQUIRED"
    );
  }

  const allowed = new Set(["pending", "available", "active", "frozen"]);
  if (!allowed.has(newStatus)) {
    throw new ClientError(
      "Unsupported order status",
      400,
      "ORDER_STATUS_INVALID"
    );
  }

  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      requireCreatorOrStaff(actor, order);
      const patch =
        newStatus === "frozen"
          ? { status: "frozen", iceOrder: true }
          : { status: newStatus };
      await api.update(ORDERS, orderId, patch, transactionId);
      return { orderId, status: newStatus };
    },
    "ORDER_STATUS_STATE_CHANGED"
  );
}

// CALLMETAXI_F5E1C_FINAL5_AUTHORITY_V1
function f5e1cNonnegativeInt(value, label) {
  return Math.max(0, integer(Number(value || 0), label));
}

// CALLMETAXI_ORDER_LIFECYCLE_TIMESTAMP_V1_1
function f5e1cTimestampMs(value, label) {
  return integer(Number(value || 0), label, 0, Number.MAX_SAFE_INTEGER);
}

function f5e1cInitialOrderStatus(value) {
  const status = normalized(value);
  return new Set(["", "pending", "available", "active", "new"]).has(status)
    ? (status || "pending")
    : "pending";
}

function f5e1cExcluded(value) {
  return [...new Set(
    (Array.isArray(value) ? value : [])
      .map(v => text(v).trim())
      .filter(Boolean)
  )];
}

async function createOperatorOrderAuthoritatively(api, actor, body) {
  const orderDocumentId = required(body.orderDocumentId, "orderDocumentId", 128);
  const operationKey = required(body.operationKey, "operationKey", 256);
  const supplied =
    body.orderData && typeof body.orderData === "object" && !Array.isArray(body.orderData)
      ? body.orderData
      : {};

  const rawRequestedVehicleClass = text(normalizedRole(actor?.role) === "customer" ? supplied.requestedVehicleClass : (supplied.requestedVehicleClass || "FIELDER")).trim().toUpperCase();
  const paymentMethod = text(supplied.paymentMethod || "CASH").trim().toUpperCase();
  if (!new Set(["CASH","WALLET"]).has(paymentMethod)) throw new ClientError("paymentMethod is invalid",400,"PAYMENT_METHOD_INVALID");
  const pickupLat = Number(supplied.pickupLat || 0), pickupLng = Number(supplied.pickupLng || 0);
  if ((pickupLat || pickupLng) && (!Number.isFinite(pickupLat)||!Number.isFinite(pickupLng)||pickupLat < -90||pickupLat > 90||pickupLng < -180||pickupLng > 180)) throw new ClientError("Pickup location is invalid",400,"PICKUP_LOCATION_INVALID");
  // MINGALARPAR_CUSTOMER_PORTAL_MAP_DESTINATION_V1
  const dropoffLat = Number(supplied.dropoffLat || 0), dropoffLng = Number(supplied.dropoffLng || 0);
  if ((dropoffLat || dropoffLng) && (!Number.isFinite(dropoffLat)||!Number.isFinite(dropoffLng)||dropoffLat < -90||dropoffLat > 90||dropoffLng < -180||dropoffLng > 180)) throw new ClientError("Destination location is invalid",400,"DROPOFF_LOCATION_INVALID");
  const customerPortalOrder = normalizedRole(actor?.role) === "customer";
  const requestedVehicleClass = customerPortalOrder
    ? normalizeCustomerRequestedVehicleClass(rawRequestedVehicleClass)
    : rawRequestedVehicleClass;
  const allowedVehicleClasses = customerPortalOrder
    ? new Set(["EV", "FIELDER", "EV_FIELDER", "OTHERS"])
    : new Set(["EV", "FIELDER", "OTHERS"]);
  if (!allowedVehicleClasses.has(requestedVehicleClass)) {
    throw new ClientError("requestedVehicleClass is invalid", 400, "VEHICLE_CLASS_INVALID");
  }
  const isDongOrder = supplied.isDongOrder === true;
  const dispatchRevision=customerPortalOrder || Number(supplied.dispatchRevision||0)===1 ? 1 : 0;
  const dispatchType=dispatchRevision===1
    ? (customerPortalOrder ? "DISTANCE" : dispatchTypeForCreator(actor?.role, required(supplied.dispatchType||"GLOBAL","dispatchType",16)))
    : "LEGACY";
  if(dispatchType==="DISTANCE"){
    const lat=Number(supplied.dispatchCenterLat),lng=Number(supplied.dispatchCenterLng);
    if(!Number.isFinite(lat)||!Number.isFinite(lng)||lat < -90||lat > 90||lng < -180||lng > 180)
      throw new ClientError("Distance center is invalid",400,"DISPATCH_CENTER_INVALID");
  }
  // Resolve an already-created retry first. It remains recoverable even if the wallet
  // changed after creation, but a conflicting document never consumes a new order number.
  const existing = await api.maybeGet(ORDERS, orderDocumentId);
  if (existing) {
    if (!lifecycleCreatorAllowed(actor, existing) || existing?.isManualTrip === true) {
      throw new ClientError("Order document conflict", 409, "ORDER_DOCUMENT_CONFLICT");
    }
    const allocation = await allocateOrderId(api, actor, {
      source: customerPortalOrder ? "customer" : (dispatchType === "DISTANCE" ? "distance" : "app"),
      mode: isDongOrder ? "dong" : "meter",
      operationKey
    });
    const displayId = required(allocation?.displayId, "displayId", 64);
    const reservationId = required(allocation?.reservationId, "reservationId", 128);
    await bindOrderId(api, actor, { reservationId, orderDocumentId });
    return {
      orderId: orderDocumentId,
      displayId: text(existing?.orderDisplayIdV2) || text(existing?.visibleOrderId) || displayId,
      status: normalized(existing?.status),
      recovered: true
    };
  }

  // MINGALARPAR_CUSTOMER_ALL_PAYMENT_3000_WALLET_GATE_V2
  // New Customer CASH and WALLET orders both require the same fresh 3,000 Ks
  // customerTripBalance gate BEFORE allocating App-Cxxx, so an ineligible request
  // cannot burn an order number. Operator-world orders keep their existing balance gate.
  let actorAccount;
  if (customerPortalOrder) {
    actorAccount = await orderActionActorAccount(api, actor);
    customerOrderWalletStatusForAccount(actorAccount);
  } else {
    ({ account: actorAccount } = await requireOrderActionWallet(api, actor));
  }

  const allocation = await allocateOrderId(api, actor, {
    source: customerPortalOrder ? "customer" : (dispatchType === "DISTANCE" ? "distance" : "app"),
    mode: isDongOrder ? "dong" : "meter",
    operationKey
  });
  const displayId = required(allocation?.displayId, "displayId", 64);
  const reservationId = required(allocation?.reservationId, "reservationId", 128);
  const isStaff = lifecycleStaffActor(actor);
  const orderCommission = driverOrderCommissionFor(
    actor?.role,
    supplied.serviceFee,
    supplied.customServiceFee
  );
  const creatorName =
    text(actorAccount?.name).trim() ||
    text(actor?.name).trim() ||
    text(actor?.userId).trim() ||
    "Driver";
  const rawTimestamp = Number(supplied.timestamp || now());
  const scheduled = supplied.isScheduled === true;

  const data = {
    customId: orderDocumentId,
    customerName: text(supplied.customerName || actorAccount?.name || actor?.name).slice(0,255),
    customerPhone: customerPortalOrder ? text(actorAccount.phone) : text(supplied.customerPhone),
    pickupAddress: text(supplied.pickupAddress),
    dropoffAddress: text(supplied.dropoffAddress),
    mapLink: text(supplied.mapLink),
    // CALLMETAXI_G2B_HIDDEN_RIDEORDER_LINKS_V1
    pickupMapLink: text(supplied.pickupMapLink).slice(0, 1000),
    dropoffMapLink: text(supplied.dropoffMapLink).slice(0, 1000),
    audioBase64: text(supplied.audioBase64),
    pickupLat,
    pickupLng,
    dropoffLat,
    dropoffLng,
    customerPortalOrder,
    requestedVehicleClass,
    paymentMethod,
    // Only Customer Portal orders carry the additive customerNote field.
    // Driver/Admin/Monitor order creation is schema-independent from this feature.
    ...customerNoteFieldForOrder(customerPortalOrder, supplied),
    status: f5e1cInitialOrderStatus(supplied.status),
    createdBy: text(actor?.phone),
    creatorId: text(actor?.userId),
    creatorName,
    acceptedBy: "",
    acceptedByName: "",
    acceptedById: "",
    carNo: "",
    iceOrder: false,
    timestamp: Number.isFinite(rawTimestamp) && rawTimestamp > 0 ? Math.trunc(rawTimestamp) : now(),
    visibleOrderId: displayId,
    isManualTrip: false,
    isDongOrder,
    dongPrice: isDongOrder ? f5e1cNonnegativeInt(supplied.dongPrice, "dongPrice") : 0,
    distanceOver100m: false,
    appCommission: f5e1cNonnegativeInt(supplied.appCommission, "appCommission"),
    adminOrderCommission: isStaff
      ? f5e1cNonnegativeInt(supplied.adminOrderCommission, "adminOrderCommission")
      : 0,
    serviceFee: isStaff || customerPortalOrder ? 0 : orderCommission.serviceFee,
    customServiceFee: isStaff || customerPortalOrder ? 0 : orderCommission.customServiceFee,
    domeFee: f5e1cNonnegativeInt(supplied.domeFee, "domeFee"),
    isAdminOrder: isStaff,
    excludedDriverIds: f5e1cExcluded(supplied.excludedDriverIds),
    isLocked: false,
    isScheduled: scheduled,
    scheduledAt: scheduled ? f5e1cTimestampMs(supplied.scheduledAt, "scheduledAt") : 0,
    alertRevision: Math.max(1, f5e1cNonnegativeInt(supplied.alertRevision || 1, "alertRevision")),
    // MINGALARPAR_ORDER_ALERT_SERVER_CLOCK_V1: the 120 s alert window starts on the server clock,
    // not on the creator's phone clock (receivers with a different clock dropped the push).
    alertRequestedAt: now(),
    alertExpiresAt: now() + 120000,
    scheduledReminderSentAt: f5e1cTimestampMs(supplied.scheduledReminderSentAt, "scheduledReminderSentAt"),
    dispatchRevision,
    dispatchType,
    dispatchCenterLat: dispatchType==="DISTANCE" ? Number(supplied.dispatchCenterLat) : 0,
    dispatchCenterLng: dispatchType==="DISTANCE" ? Number(supplied.dispatchCenterLng) : 0,
    dispatchCenterName:text(supplied.dispatchCenterName).slice(0,255),
    dispatchCenterSource:text(supplied.dispatchCenterSource).slice(0,32),
    dispatchCenterRef:text(supplied.dispatchCenterRef).slice(0,1000),
    dispatchStartedAt:dispatchRevision===1 ? f5e1cTimestampMs(supplied.dispatchStartedAt||rawTimestamp,"dispatchStartedAt") : 0,
    // Customer review is established before any push execution can race acceptance.
    dispatchWave:customerPortalOrder ? "D1" : "",
    dispatchHasClaim:false,
    dispatchClaimRevealAt:0,
    audioDurationMs:dispatchRevision===1 ? integer(Number(supplied.audioDurationMs||0),"audioDurationMs",0,120000) : 0,
    orderDisplayIdV2: displayId,
    orderIdSchemeVersion: 2
  };

  try {
    await createOrderDocumentSchemaSafe(api, orderDocumentId, data);
  } catch (exception) {
    if (!(exception instanceof AppwriteError && exception.status === 409)) throw exception;
    const raced = await api.get(ORDERS, orderDocumentId);
    if (!lifecycleCreatorAllowed(actor, raced) || raced?.isManualTrip === true) {
      throw new ClientError("Order document conflict", 409, "ORDER_DOCUMENT_CONFLICT");
    }
  }

  await bindOrderId(api, actor, { reservationId, orderDocumentId });
  const finalOrder = await api.get(ORDERS, orderDocumentId);
  return {
    orderId: orderDocumentId,
    displayId: text(finalOrder?.orderDisplayIdV2) || text(finalOrder?.visibleOrderId) || displayId,
    status: normalized(finalOrder?.status),
    recovered: false
  };
}

async function cancelOrderAuthoritatively(api, actor, body) {
  if(normalizedRole(actor?.role)==="customer") return customerSearchingCancel(api,actor,body);
  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    requireCreatorOrStaff(actor, order);
    const status = normalized(order?.status);
    // MINGALARPAR_SUBAGENT_GO_CREATOR_CANCEL_AFTER_DEPARTURE_LOCK_V1
    // START_ORDER is the authoritative trip_departed boundary (status=in_progress).
    // The creator is locked immediately; a different Staff account keeps the
    // existing emergency cancellation path. Customer Portal keeps its own rule below.
    if (status === "in_progress" && normalizedRole(actor.role) !== "customer" && lifecycleCreatorAllowed(actor, order)) {
      throw new ClientError("Trip has departed; creator cancellation is locked", 409, "ORDER_CANCEL_AFTER_DEPARTURE_LOCKED");
    }
    // Customer cancellation must never use the legacy Driver-wallet fee path.
    if (order.customerPortalOrder === true && status === "in_progress") {
      throw new ClientError("ခရီးစဉ် စတင်ပြီးဖြစ်၍ Staff နှင့် ဆက်သွယ်ပါ။", 409, "CUSTOMER_TRIP_STARTED");
    }
    if (normalizedRole(actor.role) === "customer" && status !== "cancelled" &&
        (!["pending", "scheduled"].includes(status) || order.dispatchHasClaim === true)) {
      throw new ClientError("ယာဉ်မောင်း လက်ခံနေပြီ / လက်ခံပြီးဖြစ်၍ Staff နှင့် ဆက်သွယ်ပါ။", 409, "CUSTOMER_CANCEL_STATE");
    }


    if (status === "cancelled") {
      try { await api.rollback(transactionId); } catch {}
      return { orderId, status: "cancelled", duplicate: true, feeCredited: false };
    }
    if (status === "completed") {
      throw new ClientError("Completed orders cannot be cancelled", 409, "ORDER_CANCEL_STATE_INVALID");
    }

    let feeCredited = false;
    let creditedUserId = "";
    if (status === "in_progress") {
      const acceptedById = text(order?.acceptedById).trim();
      if (acceptedById) {
        // MINGALARPAR_F1A_ATOMIC_CANCEL_TRANSFER_V1
        const creatorId = text(order?.creatorId).trim();
        if (!creatorId) {
          throw new ClientError("Order creator is missing", 409, "ORDER_CANCEL_CREATOR_MISSING");
        }
        if (creatorId === acceptedById) {
          throw new ClientError("Creator and accepted driver cannot be the same account", 409, "ORDER_CANCEL_ACTOR_CONFLICT");
        }

        const creatorLookup = await exactlyOne(api, USERS, "userId", creatorId);
        const creator = await api.get(USERS, creatorLookup.$id, transactionId);
        const creatorOldBalance = Number(creator?.balance ?? 0);
        if (!Number.isSafeInteger(creatorOldBalance)) {
          throw new ClientError("Creator Wallet balance is invalid", 409, "ORDER_CANCEL_CREATOR_BALANCE_INVALID");
        }

        const lookup = await exactlyOne(api, USERS, "userId", acceptedById);
        const driver = await api.get(USERS, lookup.$id, transactionId);
        const oldBalance = f5e1cNonnegativeInt(driver?.balance, "Wallet balance");
        const timestamp = now();
        const displayOrderId =
          text(order?.orderDisplayIdV2) || text(order?.visibleOrderId) || orderId;
        const acceptedByPhone =
          text(order?.acceptedBy).trim() || text(driver?.phone).trim();

        const walletHistoryId =
          `cfw_${hash(`cancel-fee:${orderId}:${acceptedById}`).slice(0, 28)}`;
        const creatorPhone =
          text(order?.createdBy).trim() || text(creator?.phone).trim();

        const creatorHistoryId =
          `cfd_${hash(`cancel-fee-debit:${orderId}:${creatorId}`).slice(0, 28)}`;

        // Exact historical rule: creator can go negative. This and the existing
        // driver credit/history/order-cancel all commit or roll back together.
        await api.update(
          USERS,
          creator.$id,
          { balance: creatorOldBalance - ORDER_CANCELLATION_FEE_KS },
          transactionId
        );
        await api.create(
          "WalletHistory",
          creatorHistoryId,
          { userId: creatorId, amount: -ORDER_CANCELLATION_FEE_KS, type: "cancel_fee_deduct", timestamp },
          transactionId
        );

        if (creatorPhone) {
          const creatorChatId =
            `cfdc_${hash(`cancel-chat-debit:${orderId}:${creatorId}`).slice(0, 27)}`;
          await api.create(
            "ChatMessage",
            creatorChatId,
            {
              customId: creatorChatId,
              chatCategory: "support_chats",
              channelId: creatorPhone,
              senderId: "system",
              senderName: "System Auto Message",
              senderPhone: "Admin",
              senderRole: "Admin",
              text: `⚠️ အသိပေးချက်: ${displayOrderId} ပယ်ဖျက်မှုအတွက် Wallet မှ ${ORDER_CANCELLATION_FEE_KS} Ks ဖြတ်တောက်ပါသည်။`,
              type: "money_sound",
              timestamp
            },
            transactionId
          );
        }

        // MINGALARPAR_F1C_CANCEL_RELEASE_V2
        // The cancellation credit remains in the same transaction. Clear the lock only if
        // THIS order owns it; no separate second update to the same document.
        await api.update(
          USERS,
          driver.$id,
          {
            balance: oldBalance + ORDER_CANCELLATION_FEE_KS,
            connectedOrderId:
              text(driver?.connectedOrderId).trim() === orderId
                ? ""
                : text(driver?.connectedOrderId).trim()
          },
          transactionId
        );
        await api.create(
          "WalletHistory",
          walletHistoryId,
          { userId: acceptedById, amount: ORDER_CANCELLATION_FEE_KS, type: "cancel_fee_credit", timestamp },
          transactionId
        );

        if (acceptedByPhone) {
          const chatId =
            `cfc_${hash(`cancel-chat:${orderId}:${acceptedById}`).slice(0, 28)}`;
          await api.create(
            "ChatMessage",
            chatId,
            {
              customId: chatId,
              chatCategory: "support_chats",
              channelId: acceptedByPhone,
              senderId: "system",
              senderName: "System Auto Message",
              senderPhone: "Admin",
              senderRole: "Admin",
              text: `✅ အသိပေးချက်: ${displayOrderId} ပယ်ဖျက်မှုအတွက် Wallet သို့ ${ORDER_CANCELLATION_FEE_KS} Ks ဖြည့်သွင်းပေးပါသည်။`,
              type: "money_sound",
              timestamp
            },
            transactionId
          );
        }
        feeCredited = true;
        creditedUserId = acceptedById;
      }
    }

    // A connected order can be cancelled before in_progress/F1A fees apply.
    if (status !== "in_progress") {
      const connectedDriver =
        await connectedOrderAcceptedDriverAccount(api, order, transactionId);
      if (
        connectedDriver &&
        text(connectedDriver?.connectedOrderId).trim() === orderId
      ) {
        await api.update(
          USERS,
          connectedDriver.$id,
          { connectedOrderId: "" },
          transactionId
        );
      }
    }

    await api.update(ORDERS, orderId, { status: "cancelled" }, transactionId);
    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError("Order state changed while cancelling", 409, "ORDER_CANCEL_STATE_CHANGED");
      }
      throw exception;
    }

    return {
      orderId,
      status: "cancelled",
      duplicate: false,
      feeCredited,
      creditedUserId,
      feeAmount: feeCredited ? ORDER_CANCELLATION_FEE_KS : 0
    };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

async function completeOrderAuthoritatively(api, actor, body) {
  const customerCompletionOrder = await api.get(ORDERS,required(body.orderId,"orderId",128));
  if(customerCompletionOrder.customerPortalOrder===true) throw new ClientError("Customer order must complete through trip settlement",409,"CUSTOMER_SETTLEMENT_REQUIRED");
  const orderId = required(body.orderId, "orderId", 128);
  const finalCost = f5e1cNonnegativeInt(body.finalCost, "finalCost");
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      requireAcceptedDriverOrStaff(actor, order);
      const status = normalized(order?.status);
      if (status === "cancelled") {
        throw new ClientError("Cancelled orders cannot be completed", 409, "ORDER_COMPLETE_STATE_INVALID");
      }
      // MINGALARPAR_COMPLETION_MATCHING_CONNECTION_RELEASE_V1_9
      // Clear only A's accepted driver's A lock; B and staff's own lock are protected.
      if (new Set(["accepted", "in_progress", "completed"]).has(status) && order?.isManualTrip !== true) {
        const driver = await connectedOrderAcceptedDriverAccount(api, order, transactionId);
        if (driver && text(driver.connectedOrderId).trim() === orderId) {
          await api.update(USERS, driver.$id, { connectedOrderId: "" }, transactionId);
        }
      }
      if (status === "completed") {
        return {
          orderId,
          status: "completed",
          cost: f5e1cNonnegativeInt(order?.cost, "cost"),
          duplicate: true
        };
      }
      if (!new Set(["accepted", "in_progress"]).has(status)) {
        throw new ClientError("Order cannot be completed from its current state", 409, "ORDER_COMPLETE_STATE_INVALID");
      }
      await api.update(
        ORDERS,
        orderId,
        { status: "completed", cost: finalCost },
        transactionId
      );
      return { orderId, status: "completed", cost: finalCost, duplicate: false };
    },
    "ORDER_COMPLETE_STATE_CHANGED"
  );
}

// MINGALARPAR_MANUAL_STUCK_FINISH_SELF_HEAL_V1
// Stale RideOrder cleanup is permitted only after unique finalized TripRecord proof.
// This code never writes TripRecord, wallet, finance, commission, or synthetic settlement data.
function manualTripSettlementRecordValid(trip, order, driverId) {
  if (!trip || trip.isManualTrip !== true) return false;
  if (text(trip.driverId).trim() !== driverId) return false;
  const cost = Number(trip.cost);
  const startTime = Number(trip.startTime || 0);
  const endTime = Number(trip.endTime || 0);
  if (!Number.isFinite(cost) || cost < 0) return false;
  if (!Number.isFinite(startTime) || startTime <= 0) return false;
  if (!Number.isFinite(endTime) || endTime < startTime) return false;
  if (!text(trip.settlementVersion).trim()) return false;
  const status = normalized(trip.status || "completed");
  if (status && status !== "completed" && status !== "settled") return false;
  return true;
}

function manualTripDisplayValues(row) {
  return new Set([
    text(row?.orderDisplayIdV2).trim(),
    text(row?.visibleOrderId).trim()
  ].filter(Boolean));
}

function manualTripStartMs(row) {
  const values = [row?.startTime, row?.acceptedAt, row?.timestamp];
  for (const value of values) {
    const n = Number(value || 0);
    if (Number.isFinite(n) && n > 0) return n;
  }
  return 0;
}

async function manualTripSettlementProof(api, order) {
  const orderId = text(order?.$id).trim();
  const driverId = text(order?.acceptedById || order?.driverId).trim();
  if (!orderId || !driverId) return { state: "NO_MATCH_NO_ACTION", candidates: [] };

  const candidates = new Map();
  const add = (trip) => {
    const id = text(trip?.$id).trim();
    if (id) candidates.set(id, trip);
  };

  // Strongest link: RideOrder.tripId -> exact TripRecord document.
  const boundTripId = text(order?.tripId).trim();
  if (boundTripId) {
    const bound = await api.maybeGet(TRIPS, boundTripId);
    if (bound) add(bound);
  }

  // Canonical settlement code uses TripRecord.customId as exact RideOrder identity.
  const exactPage = await api.list(TRIPS, [
    query("equal", "customId", [orderId]),
    query("limit", undefined, [5])
  ], true);
  if (Number(exactPage.total || 0) > 5) {
    return { state: "AMBIGUOUS_NO_ACTION", candidates: [] };
  }
  for (const trip of exactPage.documents || []) add(trip);

  // Legacy fallback is narrowly scoped by indexed visibleOrderId; timestamps never prove identity alone.
  const orderDisplays = manualTripDisplayValues(order);
  for (const display of orderDisplays) {
    const page = await api.list(TRIPS, [
      query("equal", "visibleOrderId", [display]),
      query("orderDesc", "timestamp"),
      query("limit", undefined, [10])
    ], true);
    if (Number(page.total || 0) > 10) {
      return { state: "AMBIGUOUS_NO_ACTION", candidates: [] };
    }
    for (const trip of page.documents || []) add(trip);
  }

  const orderStart = manualTripStartMs(order);
  const qualified = [];
  for (const trip of candidates.values()) {
    if (!manualTripSettlementRecordValid(trip, order, driverId)) continue;
    const exactLink =
      text(trip.$id).trim() === boundTripId ||
      text(trip.customId).trim() === orderId ||
      text(trip.orderId).trim() === orderId ||
      text(trip.rideOrderId).trim() === orderId;
    if (exactLink) {
      qualified.push({ trip, proof: "IMMUTABLE_ORDER_LINK" });
      continue;
    }
    const tripDisplays = manualTripDisplayValues(trip);
    const displayMatch = [...orderDisplays].some((value) => tripDisplays.has(value));
    const tripStart = manualTripStartMs(trip);
    const timeMatch = orderStart > 0 && tripStart > 0 && Math.abs(tripStart - orderStart) <= 30000;
    if (displayMatch && timeMatch) {
      qualified.push({ trip, proof: "LEGACY_DISPLAY_DRIVER_TIME" });
    }
  }

  if (qualified.length === 0) return { state: "NO_MATCH_NO_ACTION", candidates: [] };
  if (qualified.length > 1) return {
    state: "AMBIGUOUS_NO_ACTION",
    candidates: qualified.map((x) => text(x.trip.$id))
  };
  return {
    state: "PROVED",
    tripId: text(qualified[0].trip.$id),
    proof: qualified[0].proof
  };
}

function manualTripProofStillMatches(trip, order, proof) {
  const orderId = text(order?.$id).trim();
  const driverId = text(order?.acceptedById || order?.driverId).trim();
  if (!trip || text(trip.$id).trim() !== text(proof?.tripId).trim()) return false;
  if (!manualTripSettlementRecordValid(trip, order, driverId)) return false;

  if (proof?.proof === "IMMUTABLE_ORDER_LINK") {
    const boundTripId = text(order?.tripId).trim();
    return (
      text(trip.$id).trim() === boundTripId ||
      text(trip.customId).trim() === orderId ||
      text(trip.orderId).trim() === orderId ||
      text(trip.rideOrderId).trim() === orderId
    );
  }

  if (proof?.proof === "LEGACY_DISPLAY_DRIVER_TIME") {
    const orderDisplays = manualTripDisplayValues(order);
    const tripDisplays = manualTripDisplayValues(trip);
    const displayMatch = [...orderDisplays].some((value) => tripDisplays.has(value));
    const orderStart = manualTripStartMs(order);
    const tripStart = manualTripStartMs(trip);
    return displayMatch && orderStart > 0 && tripStart > 0 && Math.abs(tripStart - orderStart) <= 30000;
  }
  return false;
}

async function finishManualTripAuthoritatively(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const existing = await api.maybeGet(ORDERS, orderId);
  if (!existing) {
    return { orderId, deleted: true, duplicate: true, recoveryState: "ALREADY_SETTLED_CLEANED" };
  }
  if (existing?.isManualTrip !== true) {
    throw new ClientError("Order is not a manual trip", 409, "MANUAL_TRIP_REQUIRED");
  }
  requireAcceptedDriverOrStaff(actor, existing);

  const proof = await manualTripSettlementProof(api, existing);
  if (proof.state === "AMBIGUOUS_NO_ACTION") {
    throw new ClientError("Manual trip settlement proof is ambiguous; no cleanup performed", 409, "AMBIGUOUS_NO_ACTION");
  }
  if (proof.state !== "PROVED") {
    throw new ClientError("Manual trip is not proven settled; no cleanup performed", 409, "ACTIVE_NOT_SETTLED:NO_MATCH_NO_ACTION");
  }

  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  try {
    let order;
    try {
      order = await api.get(ORDERS, orderId, transactionId);
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 404) {
        try { await api.rollback(transactionId); } catch {}
        return { orderId, deleted: true, duplicate: true, recoveryState: "ALREADY_SETTLED_CLEANED" };
      }
      throw exception;
    }
    if (order?.isManualTrip !== true) {
      throw new ClientError("Order is not a manual trip", 409, "MANUAL_TRIP_REQUIRED");
    }
    requireAcceptedDriverOrStaff(actor, order);
    const currentDriverId = text(order.acceptedById || order.driverId).trim();
    const originalDriverId = text(existing.acceptedById || existing.driverId).trim();
    if (currentDriverId !== originalDriverId) {
      throw new ClientError("Manual trip changed while finishing", 409, "MANUAL_FINISH_STATE_CHANGED");
    }

    let currentTrip;
    try {
      currentTrip = await api.get(TRIPS, proof.tripId, transactionId);
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 404) {
        throw new ClientError("Manual trip settlement proof changed; no cleanup performed", 409, "MANUAL_FINISH_PROOF_CHANGED");
      }
      throw exception;
    }
    if (!manualTripProofStillMatches(currentTrip, order, proof)) {
      throw new ClientError("Manual trip settlement proof changed; no cleanup performed", 409, "MANUAL_FINISH_PROOF_CHANGED");
    }

    await api.delete(ORDERS, orderId, transactionId);
    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError("Manual trip changed while finishing", 409, "MANUAL_FINISH_STATE_CHANGED");
      }
      throw exception;
    }
    return {
      orderId,
      deleted: true,
      duplicate: false,
      recoveryState: "ALREADY_SETTLED_CLEANED",
      tripId: proof.tripId,
      proof: proof.proof
    };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}


/** CALLMETAXI_G2_SAVED_LOCATIONS_V1 */
function savedLocationMapLink(latitude, longitude) {
  return `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(`${latitude},${longitude}`)}`;
}

function savedLocationData(body, actor, existing = null) {
  const name = required(body.name, "name", 128).trim();
  const latitude = Number(body.latitude);
  const longitude = Number(body.longitude);
  if (!Number.isFinite(latitude) || latitude < -90 || latitude > 90) {
    throw new ClientError("Latitude is invalid", 400, "LOCATION_LAT_INVALID");
  }
  if (!Number.isFinite(longitude) || longitude < -180 || longitude > 180) {
    throw new ClientError("Longitude is invalid", 400, "LOCATION_LNG_INVALID");
  }
  const timestamp = now();
  return {
    name,
    latitude,
    longitude,
    mapLink: savedLocationMapLink(latitude, longitude),
    createdByUserId: existing ? text(existing.createdByUserId) : text(actor.userId),
    updatedByUserId: text(actor.userId),
    // CALLMETAXI_SAVED_LOCATION_CREATED_AT_MS_V1_3
    createdAtMs: existing ? integer(existing.createdAtMs || timestamp, "createdAtMs", 0, Number.MAX_SAFE_INTEGER) : timestamp,
    updatedAtMs: timestamp,
    enabled: true
  };
}

function savedLocationView(document) {
  return {
    id: document.$id,
    name: text(document.name),
    latitude: Number(document.latitude),
    longitude: Number(document.longitude),
    mapLink: text(document.mapLink),
    createdByUserId: text(document.createdByUserId),
    updatedByUserId: text(document.updatedByUserId),
    createdAtMs: Number(document.createdAtMs || 0),
    updatedAtMs: Number(document.updatedAtMs || 0)
  };
}

async function listSavedLocations(api, actor, body) {
  const result = await api.list(SAVED_LOCATIONS, [
    query("equal", "enabled", [true]),
    query("orderAsc", "name"),
    query("limit", undefined, [500])
  ]);
  return { locations: result.documents.map(savedLocationView) };
}

// MINGALARPAR_SAVED_LOCATION_SETTINGS_MONITOR_V1
async function createSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const data = savedLocationData(body, actor);
  const documentId = stableId("saved-location", `${actor.$id}:${now()}:${data.name}:${data.latitude}:${data.longitude}`);
  const created = await api.create(SAVED_LOCATIONS, documentId, data);
  return savedLocationView(created);
}

async function updateSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const documentId = required(body.locationId, "locationId", 64);
  const existing = await api.get(SAVED_LOCATIONS, documentId);
  const updated = await api.update(SAVED_LOCATIONS, documentId, savedLocationData(body, actor, existing));
  return savedLocationView(updated);
}

async function deleteSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const documentId = required(body.locationId, "locationId", 64);
  await api.get(SAVED_LOCATIONS, documentId);
  await api.request(
    "DELETE",
    `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(SAVED_LOCATIONS)}/documents/${encodeURIComponent(documentId)}`
  );
  return { locationId: documentId, deleted: true };
}


// MINGALARPAR_PRIVATE_CHAT_SAVED_LOCATION_CREATOR_ONLY_V1
async function sendPrivateChatSavedLocation(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const locationId = required(body.locationId, "locationId", 64);

  const order = await api.get("RideOrder", orderId);
  if (!lifecycleCreatorAllowed(actor, order)) {
    throw new ClientError(
      "Only the Order Creator can send a Saved Location",
      403,
      "ORDER_CREATOR_ONLY"
    );
  }

  const status = normalized(order.status);
  if (new Set(["completed", "cancelled"]).has(status)) {
    throw new ClientError(
      "Private Chat is closed for this order",
      409,
      "PRIVATE_CHAT_CLOSED"
    );
  }

  const location = await api.get(SAVED_LOCATIONS, locationId);
  if (location.enabled === false) {
    throw new ClientError(
      "Saved Location is not available",
      404,
      "SAVED_LOCATION_NOT_AVAILABLE"
    );
  }

  const name = required(location.name, "Saved Location name", 128).trim();
  const latitude = Number(location.latitude);
  const longitude = Number(location.longitude);
  if (!Number.isFinite(latitude) || !Number.isFinite(longitude)) {
    throw new ClientError(
      "Saved Location coordinates are invalid",
      409,
      "SAVED_LOCATION_COORDINATES_INVALID"
    );
  }

  const mapLink = text(location.mapLink).trim() || savedLocationMapLink(latitude, longitude);
  const messageText = `📍 ${name}\n${mapLink}`;
  const timestamp = now();
  const documentId = stableId(
    "private-chat-saved-location",
    `${orderId}:${locationId}:${actor.$id}:${timestamp}`
  );

  const created = await api.create(CHATS, documentId, {
    customId: documentId,
    chatCategory: "private_messages",
    channelId: orderId,
    senderId: text(actor.userId),
    senderName: text(actor.name),
    senderPhone: text(actor.phone),
    senderRole: text(actor.role),
    text: messageText,
    message: messageText,
    imageBase64: "",
    audioBase64: "",
    timestamp,
    type: "saved_location",
    isRead: false
  });

  return {
    messageId: created.$id,
    orderId,
    locationId,
    name,
    latitude,
    longitude,
    mapLink,
    creatorOnly: true
  };
}

// MINGALARPAR_ORDER_RELAY_SETTINGS_AUTHORITY_V1
const MP_RELAY_COUNTERS = "SystemCounters";
const MP_DISTANCE_RELAY_DOC = "mp-order-relay-distance-v1";
const MP_GLOBAL_RELAY_DOC = "mp-order-relay-global-v1";
const MP_DISTANCE_RELAY_DEFAULT = 15;
const MP_GLOBAL_RELAY_DEFAULT = 30;

function mpRelaySecondsInput(value, label, minimum, maximum) {
  const numeric = Number(value);
  if (!Number.isFinite(numeric) || !Number.isInteger(numeric) || numeric < minimum || numeric > maximum) {
    throw new ClientError(`${label} must be an integer from ${minimum} to ${maximum} seconds`, 400, "ORDER_RELAY_SETTING_INVALID");
  }
  return numeric;
}

async function mpRelayCounterValue(api, documentId, fallback) {
  const row = await api.maybeGet(MP_RELAY_COUNTERS, documentId);
  if (!row) return fallback;
  const value = Number(row.count);
  return Number.isInteger(value) && value > 0 ? value : fallback;
}

async function getOrderRelaySettings(api, actor) {
  hasRole(actor, ["superadmin", "admin"]);
  const distanceRelaySeconds = Math.max(1, Math.min(30, await mpRelayCounterValue(api, MP_DISTANCE_RELAY_DOC, MP_DISTANCE_RELAY_DEFAULT)));
  const globalRelaySeconds = Math.max(1, Math.min(120, await mpRelayCounterValue(api, MP_GLOBAL_RELAY_DOC, MP_GLOBAL_RELAY_DEFAULT)));
  return { distanceRelaySeconds, globalRelaySeconds, distanceDefault: MP_DISTANCE_RELAY_DEFAULT, globalDefault: MP_GLOBAL_RELAY_DEFAULT };
}

async function updateOrderRelaySettings(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const distanceRelaySeconds = mpRelaySecondsInput(body.distanceRelaySeconds, "Distance relay", 1, 30);
  const globalRelaySeconds = mpRelaySecondsInput(body.globalRelaySeconds, "Global relay", 1, 120);
  const transaction = await api.createTransaction();
  const transactionId = transaction.$id;
  try {
    for (const [documentId, counterName, value] of [
      [MP_DISTANCE_RELAY_DOC, "ORDER_DISTANCE_RELAY_SECONDS", distanceRelaySeconds],
      [MP_GLOBAL_RELAY_DOC, "ORDER_GLOBAL_RELAY_SECONDS", globalRelaySeconds]
    ]) {
      const current = await api.maybeGet(MP_RELAY_COUNTERS, documentId, transactionId);
      if (current) await api.update(MP_RELAY_COUNTERS, documentId, { counterName, count: value }, transactionId);
      else await api.create(MP_RELAY_COUNTERS, documentId, { counterName, count: value }, transactionId);
    }
    await api.commit(transactionId);
  } catch (error) {
    try { await api.rollback(transactionId); } catch {}
    throw error;
  }
  return { distanceRelaySeconds, globalRelaySeconds };
}

function requireCapability(capabilities, key) {
  if (capabilities[key] !== true) {
    throw new ClientError(`${key} is not enabled`, 409, "FEATURE_DISABLED");
  }
}

function lifecycleNorm(value) { return text(value).trim().toLowerCase(); }
function lifecycleActorIdentities(actor) {
  return new Set([actor?.accountDocumentId, actor?.accountUserId, actor?.userId, actor?.publicUserId, actor?.phone, actor?.$id]
    .map(lifecycleNorm).filter(Boolean));
}
function lifecycleCreatorAllowed(actor, order) {
  const caller = lifecycleActorIdentities(actor);
  return [order?.creatorId, order?.creatorPublicUserId, order?.createdBy].map(lifecycleNorm).filter(Boolean).some(v => caller.has(v));
}

// MINGALARPAR_CALLME_ORDER_LOCK_PARITY_V1
async function setOrderLock(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get("RideOrder", orderId);
  if (!lifecycleCreatorAllowed(actor, order)) {
    throw new ClientError("Only the Order Creator can Lock/Unlock this order", 403, "ORDER_CREATOR_ONLY");
  }
  if (lifecycleNorm(order.status) !== "pending" || order.iceOrder === true) {
    throw new ClientError("Pending Order ကိုသာ Lock/Unlock လုပ်နိုင်ပါသည်။", 409, "ORDER_NOT_PENDING");
  }

  const locked = body.locked === true;
  await runTransaction(api, async () => [{
    action: "update",
    databaseId: DATABASE_ID,
    collectionId: "RideOrder",
    documentId: orderId,
    data: { isLocked: locked }
  }]);
  return { orderId, isLocked: locked };
}
async function reAlertOrder(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get("RideOrder", orderId);
  if (!lifecycleCreatorAllowed(actor, order)) throw new ClientError("Only the Order Creator can re-alert this order", 403, "ORDER_CREATOR_ONLY");
  if (lifecycleNorm(order.status) !== "pending" || order.iceOrder === true) throw new ClientError("Pending Order ကိုသာ ပြန်သတိပေးနိုင်ပါသည်။", 409, "ORDER_NOT_PENDING");
  // MINGALARPAR_REPEAT_ACTIVE_PENDING_V1
  if (order.isLocked === true) {
    throw new ClientError("Order Lock ကို Unlock လုပ်ပြီးမှ Repeat လုပ်ပါ။", 409, "ORDER_LOCKED");
  }
  const now = Date.now();
  const revision = Math.max(1, Number(order.alertRevision || 1)) + 1;
  await runTransaction(api, async () => [{
    action: "update",
    databaseId: DATABASE_ID,
    collectionId: "RideOrder",
    documentId: orderId,
    data: { alertRevision: revision, alertRequestedAt: now, alertExpiresAt: now + 120000 }
  }]);
  return { orderId, alertRevision: revision, alertExpiresAt: now + 120000 };
}


// MINGALARPAR_SMART_DISPATCH_OFFER_VISIBILITY_V2
async function dispatchMyOffers(api, actor, body) {
  const requested = new Set((Array.isArray(body.orderIds) ? body.orderIds : [])
    .map(value => text(value).trim()).filter(Boolean).slice(0, 100));
  if (requested.size === 0) return { offers: [] };
  // MINGALARPAR_DISPATCH_MY_OFFERS_ORDER_FILTER_V1
  // Filter requested order IDs in the database before the 500-row cap.
  // body.orderIds is already deduplicated/capped to 100 above, so this stays bounded.
  const page = await api.list(DISPATCH_OFFERS, [
    query("equal", "userId", [text(actor.userId)]),
    query("equal", "orderId", [...requested]),
    query("limit", undefined, [500])
  ]);
  const offers = [];
  for (const offer of page.documents || []) {
    const orderId = text(offer.orderId).trim();
    if (!requested.has(orderId)) continue;
    if (!["OFFERED", "CLAIMED"].includes(text(offer.status).toUpperCase())) continue;
    const order = await api.maybeGet(ORDERS, orderId);
    if (!order || Number(order.dispatchRevision || 0) !== 1) continue;
    if (!["pending", "available", "active", "new"].includes(text(order.status).toLowerCase())) continue;
    offers.push({
      orderId,
      dispatchType: text(order.dispatchType).toUpperCase(),
      wave: text(offer.wave).toUpperCase(),
      isVip: false,
      offeredAt: Number(offer.offeredAt || 0),
      acceptNotBefore: Number(offer.acceptNotBefore || 0),
      revealNotBefore: Number(offer.revealNotBefore || 0)
    });
  }
  return { offers };
}

// MINGALARPAR_ROLE_CREATOR_STAFF_FIRST_GLOBAL_V2
async function declineOrderOfferAuthoritatively(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get(ORDERS, orderId);
  if (order.customerPortalOrder === true) return declineCustomerStaffOffer(api, actor, body);

  if (order?.isAdminOrder !== true || sd1DispatchType(order) !== "GLOBAL") {
    throw new ClientError(
      "This order is not in role-priority staff review",
      409,
      "STAFF_GATE_NOT_APPLICABLE"
    );
  }
  if (text(order?.dispatchWave).trim().toUpperCase() !== "STAFF") {
    throw new ClientError("Staff review is no longer active", 409, "STAFF_GATE_CLOSED");
  }
  if (!lifecycleAcceptableStatus(order?.status) || order?.iceOrder === true) {
    throw new ClientError("Order is no longer available", 409, "ORDER_NOT_AVAILABLE");
  }

  const offer = await sd1OfferForActor(api, orderId, actor);
  if (!offer || text(offer.wave).trim().toUpperCase() !== "STAFF") {
    throw new ClientError("No staff offer was assigned to this account", 403, "STAFF_OFFER_NOT_FOUND");
  }

  const offerStatus = text(offer.status).trim().toUpperCase();
  if (offerStatus === "CLAIMED") {
    throw new ClientError("This offer is already claimed", 409, "STAFF_OFFER_CLAIMED");
  }
  if (offerStatus !== "DECLINED") {
    if (offerStatus !== "OFFERED") {
      throw new ClientError("This staff offer is no longer available", 409, "STAFF_OFFER_CLOSED");
    }
    await api.update(DISPATCH_OFFERS, offer.$id, { status: "DECLINED" });
  }

  const page = await api.list(DISPATCH_OFFERS, [
    query("equal", "orderId", [orderId]),
    query("limit", undefined, [500])
  ]);
  const staffOffers = (page.documents || []).filter(
    item => text(item.wave).trim().toUpperCase() === "STAFF"
  );

  const declined = staffOffers.filter(
    item => text(item.status).trim().toUpperCase() === "DECLINED"
  ).length;
  const claimed = staffOffers.filter(
    item => text(item.status).trim().toUpperCase() === "CLAIMED"
  ).length;
  const remaining = Math.max(0, staffOffers.length - declined - claimed);

  // One staff decline ends the exclusive review window immediately. The order
  // update drives the push function's idempotent GLOBAL_READY fanout; the
  // configured Global Relay timeout (default 30 seconds) remains the fallback when nobody declines.
  let released = false;
  if (roleStaffGateShouldRelease(staffOffers.length, claimed, declined)) {
    const fresh = await api.get(ORDERS, orderId);
    const activeClaim = await api.maybeGet(DISPATCH_CLAIMS, sd1ClaimId(orderId));
    if (
      lifecycleAcceptableStatus(fresh?.status) &&
      fresh?.isAdminOrder === true &&
      fresh?.dispatchHasClaim !== true &&
      !activeClaim &&
      text(fresh?.dispatchWave).trim().toUpperCase() === "STAFF"
    ) {
      await api.update(ORDERS, orderId, {
        dispatchWave: "GLOBAL_READY",
        dispatchStartedAt: now()
      });
      released = true;
    }
  }

  return {
    orderId,
    required: staffOffers.length,
    declined,
    remaining: released ? 0 : remaining,
    released,
    releaseReason: released ? "ANY_ROLE_STAFF_DECLINED" : "WAITING_ROLE_STAFF_OR_TIMEOUT"
  };
}

// MINGALARPAR_GET_ORDER_FOR_FINISH_V1
// Read-only authenticated exact RideOrder hydration for Meter Finish.
async function getOrderForFinish(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get("RideOrder", orderId);
  const caller = lifecycleActorIdentities(actor);
  const acceptedByCaller = [order?.acceptedById, order?.acceptedByPublicId, order?.acceptedBy]
    .map(lifecycleNorm).filter(Boolean).some(value => caller.has(value));
  if (!acceptedByCaller) throw new ClientError("Order belongs to another driver", 403, "ORDER_DRIVER_MISMATCH");
  const status = lifecycleNorm(order?.status);
  if (!new Set(["accepted", "assigned", "active", "started", "driving", "in_progress", "completed"]).has(status)) {
    throw new ClientError("Order is not in a finishable/recoverable state", 409, "ORDER_FINISH_STATE_INVALID");
  }
  return { order };
}

async function dispatch(api, action, body) {
  api=customerCompatibleApi(api);
  if (action === "PUBLIC_GUIDE_TERMS_GET") return publicGuideTerms(api);
  if (action === "PUBLIC_GUIDE_USAGE_LIST") return publicGuideUsageList(api, body);

  if (action === "ISSUE_SESSION") return issueSession(api, body);
  if(action === "PUBLIC_CUSTOMER_REGISTER") return publicCustomerRegister(api,body);

  // Lightweight authenticated presence path: avoids loading UserAccount/profile
  // on every foreground heartbeat while still validating the V39 session token.
  if (action === "ACTIVE_USERS") return activeUsers(api, body);

  const actor = await actorFromSession(api, body);
  if (action === "ANNOUNCEMENT_PUBLISH") return announcementPublish(api, actor, body);
  if (action === "ANNOUNCEMENT_REPEAT") return announcementRepeat(api, actor, body);
  if (action === "ANNOUNCEMENT_DELETE") return announcementDelete(api, actor, body);
  if (action === "ANNOUNCEMENT_LIST") return announcementList(api, actor, body);
  if (action === "SUPPORT_MARK_READ_V1") return markSupportMessagesRead(api, actor, body);
  if (action === "PRIVATE_MARK_READ_V1") return markPrivateMessagesRead(api, actor, body);
  if (action === "CHAT_BELL_V1") return chatBellV1(api, actor, body);
  if (action === "CUSTOMER_PRIVATE_CHAT_ACCESS") return customerPrivateChatAccess(api, actor, body);
  if (action === "CUSTOMER_RIDE_GPS") return customerRideGps(api, actor, body);
  if (action === "CUSTOMER_CANCEL_SEARCH") return customerSearchingCancel(api, actor, body);
  if (action === "CUSTOMER_ORDERS_PAGE") return customerOrdersPage(api, actor, body);
  if (action === "CUSTOMER_HOME_ORDERS") return customerHomeOrders(api, actor, body);
  if (action === "CUSTOMER_PROFILE_GET") return customerProfileGet(api, actor);
  if (action === "CUSTOMER_PROFILE_UPDATE") return customerProfileUpdate(api, actor, body);
  if (action === "CUSTOMER_RIDE_RECEIPT") return customerRideReceipt(api, actor, body);
  if (action === "CUSTOMER_RIDE_SOS") return customerRideSos(api, actor, body);
  if (action === "CUSTOMER_DRIVER_TRACKING") return customerDriverTracking(api, actor, body);
  if (action === "CUSTOMER_FARE_QUOTE") return customerFareQuote(api, actor, body);

  if (action === "LOGOUT_SESSION") return logoutSession(api, actor);
  if (action === "CAPABILITIES") return capabilityState(api);
  await mpVehicleRequireOperationalClass(api, actor, action);
  const capabilities = await capabilityState(api);
  if(action === "CUSTOMER_REVIEW_BANK_DEPOSIT") return customerReviewBankDeposit(api,actor,body);
  if(action === "CUSTOMER_FCM_TOKEN_SYNC") return customerFcmTokenSync(api,actor,body);
  if(action === "CUSTOMER_ADMIN_LIST") return customerAdminList(api,actor,body);
  if(action === "CUSTOMER_ADMIN_SET_BAN") return customerAdminSetBan(api,actor,body);
  if(action === "CUSTOMER_ADMIN_RESET_PASSWORD") return customerAdminResetPassword(api,actor,body);
  if(action === "CUSTOMER_ADMIN_DELETE") return customerAdminDelete(api,actor,body);
  if(action === "CUSTOMER_ADMIN_DIRECT_TOPUP") return customerAdminDirectTopup(api,actor,body);
  switch (action) {
    case "GUIDE_USAGE_SECTION_DELETE":
      return deleteGuideUsageSection(api, actor, body);

    case "GUIDE_USAGE_SECTION_MOVE":
      return moveGuideUsageSection(api, actor, body);

    case "GUIDE_USAGE_SECTION_UPDATE":
      return updateGuideUsageSection(api, actor, body);

    case "GUIDE_USAGE_SECTION_CREATE":
      return createGuideUsageSection(api, actor, body);

    case "GUIDE_TERMS_UPDATE":
      return updateGuideTerms(api, actor, body);

    case "DISPATCH_MY_OFFERS":
      return dispatchMyOffers(api, actor, body);
    case "DECLINE_ORDER_OFFER":
      return declineOrderOfferAuthoritatively(api, actor, body);
    case "CREATE_ORDER":
      requireCapability(capabilities, "orderIdV2Enabled");
      return createOrderAuthoritatively(api, actor, body);
    case "CHECK_ORDER_WALLET":
      return normalizedRole(actor.role)==="customer"?customerWalletStatus(api,actor):orderActionWalletStatus(api, actor);
    case "MANAGE_USER_ROLE":
      return manageUserRole(api, actor, body);
    case "CANCEL_ORDER":
      return cancelOrderAuthoritatively(api, actor, body);
    case "COMPLETE_ORDER":
      return completeOrderAuthoritatively(api, actor, body);
    case "FINISH_MANUAL_TRIP":
      return finishManualTripAuthoritatively(api, actor, body);
    case "SET_ORDER_FREEZE":
      return setOrderFreezeAuthoritatively(api, actor, body);
    case "MARK_ORDER_DISTANCE_THRESHOLD":
      return markOrderDistanceThresholdAuthoritatively(api, actor, body);
    case "DECLINE_ORDER_FOR_DRIVER":
      return declineOrderForDriverAuthoritatively(api, actor, body);
    case "DELETE_ARCHIVED_ORDER":
      return deleteArchivedOrderAuthoritatively(api, actor, body);
    case "SET_ORDER_STATUS_AUTHORIZED":
      return setOrderStatusAuthorized(api, actor, body);
    case "ACCEPT_ORDER":
      return acceptOrderAuthoritatively(api, actor, body);
    case "GET_CONNECTED_ORDER_STATE":
      return getConnectedOrderStateAuthoritatively(api, actor);
    case "CONNECT_ORDER_CUSTOMER":
      return connectOrderCustomerPersistenceV1(api, actor, body);
    case "START_ORDER":
      return startOrderAuthoritatively(api, actor, body);
    case "CREATE_MANUAL_TRIP":
      requireCapability(capabilities, "orderIdV2Enabled");
      return createManualTripAuthoritatively(api, actor, body);
    case "ALLOCATE_ORDER_ID":
    case "BIND_ORDER_ID":
      requireCapability(capabilities, "orderIdV2Enabled");
      return action === "ALLOCATE_ORDER_ID" ? allocateOrderId(api, actor, body) : bindOrderId(api, actor, body);
    case "COIN_STATUS":
      return coinStatus(api, actor);
    case "COIN_REDEEM":
      return coinRedeem(api, actor, body, false);
    case "COIN_ADMIN_STATUS":
      hasRole(actor,["superadmin","admin"]);
      return coinStatus(api, actor, body.userId);
    case "COIN_ADMIN_REDEEM":
      return coinRedeem(api, actor, body, true);
    case "CUSTOMER_BANK_DEPOSIT":
      return submitCustomerBankDeposit(api, actor, body);
    case "REVIEW_WALLET_DEPOSIT":
      return reviewWalletDeposit(api, actor, body);
    case "CUSTOMER_WALLET_HISTORY":
      return customerWalletHistory(api, actor, body);
    case "CUSTOMER_CANCEL_ORDER": {
      const customer = await requireCustomerAccount(api, actor);
      const order = await api.get(ORDERS, required(body.orderId, "orderId", 128));
      if (!customerOwnsOrder(customer, order)) throw new ClientError("Trip not found", 404, "NOT_FOUND");
      return cancelOrderAuthoritatively(api, customer, body);
    }
    case "CUSTOMER_TRIPS":
      return customerTrips(api, actor, body);
    case "CUSTOMER_TRIP_DETAIL":
      return customerTripDetail(api, actor, body);
    case "CUSTOMER_WALLET_STATUS":
      return customerWalletStatus(api, actor);
    case "CUSTOMER_WALLET_REDEEM_CODE":
      return customerWalletRedeemCanonical(api, actor, body);
    case "DIRECT_WITHDRAWAL":
    case "DIRECT_DEPOSIT":
    case "DIRECT_TRANSFER":
    case "LIST_DIRECT_TRANSFERS":
    case "GENERATE_REDEEM":
      requireCapability(capabilities, "financeV2Enabled");
      if (action === "DIRECT_WITHDRAWAL") return directTransfer(api, actor, { ...body, direction: body.direction || "withdraw" });
      if (action === "DIRECT_DEPOSIT") return directTransfer(api, actor, { ...body, direction: body.direction || "deposit" });
      if (action === "DIRECT_TRANSFER") return directTransfer(api, actor, body);
      if (action === "LIST_DIRECT_TRANSFERS") return listDirectTransfers(api, actor, body);
      return generateRedeem(api, actor, body);
    case "SUBMIT_CASH_WITHDRAWAL":
    case "LIST_CASH_WITHDRAWALS":
    case "REVIEW_CASH_WITHDRAWAL":
      requireCapability(capabilities, "cashWithdrawalEnabled");
      if (action === "SUBMIT_CASH_WITHDRAWAL") return submitWithdrawal(api, actor, body);
      if (action === "LIST_CASH_WITHDRAWALS") return listWithdrawals(api, actor, body);
      return reviewWithdrawal(api, actor, body);
    case "LOAD_ADMIN_COMMISSION":
    case "REQUEST_ADMIN_COMMISSION_CLEAR":
    case "APPROVE_ADMIN_COMMISSION_CLEAR":
      requireCapability(capabilities, "adminCommissionEnabled");
      if (action === "LOAD_ADMIN_COMMISSION") return loadAdminCommission(api, actor, body);
      if (action === "REQUEST_ADMIN_COMMISSION_CLEAR") return requestAdminClear(api, actor, body);
      return approveAdminClear(api, actor, body);
    case "GET_ORDER_FOR_FINISH":
      return getOrderForFinish(api, actor, body);
    case "SET_ORDER_LOCK":
      return setOrderLock(api, actor, body);
    case "RE_ALERT_ORDER":
      return reAlertOrder(api, actor, body);
    case "REPORT_SUMMARY":
      return reportSummary(api, actor, body);
    case "REPORT_TRIP_ANALYTICS":
      return reportTripAnalytics(api, actor, body);
    case "REPORT_DETAILS":
      return reportDetails(api, actor, body);
    case "MULTI_STOP_ARM":
    case "MULTI_STOP_ARRIVE":
    case "MULTI_STOP_DEPART":
      throw new ClientError(
        "Private Chat three-stop workflow has been removed",
        410,
        "MULTI_STOP_FEATURE_REMOVED"
      );
    case "PRIVATE_CHAT_SEND_SAVED_LOCATION":
      return sendPrivateChatSavedLocation(api, actor, body);
    case "PROFILE_VEHICLE_CLASS_STATE":
      return mpVehicleClassState(api, actor);
    case "PROFILE_VEHICLE_CLASS_SET_ONCE":
      return mpVehicleClassSetOnce(api, actor, body);
    case "PROFILE_VEHICLE_CLASS_UPDATE":
      return mpVehicleClassUpdate(api, actor, body);
    case "ORDER_RELAY_SETTINGS_GET":
      return getOrderRelaySettings(api, actor);
    case "ORDER_RELAY_SETTINGS_UPDATE":
      return updateOrderRelaySettings(api, actor, body);
    case "SAVED_LOCATION_LIST":
      return listSavedLocations(api, actor, body);
    case "SAVED_LOCATION_CREATE":
      return createSavedLocation(api, actor, body);
    case "SAVED_LOCATION_UPDATE":
      return updateSavedLocation(api, actor, body);
    case "SAVED_LOCATION_DELETE":
      return deleteSavedLocation(api, actor, body);
    default: throw new ClientError("Unsupported action", 400, "ACTION_UNSUPPORTED");
  }
}

/** CALLMETAXI_V39_REQUESTED_FEATURE_OPERATIONS_ONLY */
export default async ({ req, res, log, error }) => {
  try {
    const api = new Api(runtimeCredentials(req));
    const body = req.bodyJson && typeof req.bodyJson === "object" ? req.bodyJson : {};
    if (body.announcementHealthCheck === true) return res.json({ ok: true, announcementRuntimeV1: true });
    if (body.healthCheck === true) {
      const [capabilities, reportHealth] = await Promise.all([
        capabilityState(api),
        reportHealthState(api)
      ]);
      const transaction = await api.createTransaction();
      await api.rollback(transaction.$id);
      return res.json({
        ok: true,
        service: "callmetaxi-v39-business-ops-v1",
        orderLifecycleV1: true,
        version: "V41_COMPREHENSIVE_REPORTS",
        requestedFeaturesOnly: true,
        activeUsersReadOptimized: true,
        activeUsersSummaryTtlMs: ACTIVE_USER_SUMMARY_TTL_MS,
        atomicTransactions: true,
        coinRewardsV1: true,
        coinPerTrip: 100,
        coinRedeemThreshold: COIN_REDEEM_BLOCK,
        customerRoleV1: true,
        customerTripWalletV1: true,
        vehicleClassDispatchV1: true,
        vehicleClassAllRolesV1: true,
        vehicleClassProfileEditV140: true,
        manualMinimumWalletV140: 1500,
        customerEvFielderCombinedV2: true,
        customerAllPaymentMinimumWalletKs: 3000,
        orderAcceptMinimumWalletKs: ORDER_ACCEPT_MIN_WALLET_KS,
        driverOrderCommissionPresets: DRIVER_ORDER_COMMISSION_PRESETS,
        customerPortalDestinationMapV1: true,
        customerStaffFirstGlobalV1: true,
        customerJourneyV1: true, customerBankDepositV1: true, customerDepositType: "customer_deposit",
        customerStaffRejectOnlyV1: true, customerStaffTimeoutRelease: false,
        roleCreatorStaffFirstGlobalV2: true,
        roleCreatorStaffRoles: ["SuperAdmin", "Admin", "Monitor"],
        roleCreatorStaffExclusiveMs: 30000,
        roleCreatorIncludesOfflineNoTokenV1: true,
        roleCreatorAllDeclineEarlyReleaseV1: false,
        roleCreatorAnyDeclineImmediateReleaseV1: true,
        roleCreatorTimeoutReleaseV1: true,
        nonStaffGlobalDirectAllV1: true,
        globalUserIdVipPriorityRemovedV1: true,
        dispatchVipUsersEnabled: false,
        distanceDispatchRulesPreservedV1: true,
        distanceDispatchRadiiMetersV1: [1000, 2000, 3000, 4000],
        distanceDispatchWaveDelayMsV1: 5000,
        distanceDispatchFinalGlobalV1: true,
        orderAudioIndependentOfWalletV1: true,
        orderActionMinimumWalletKs: ORDER_ACTION_MIN_WALLET_KS,
        orderActionMinimumInclusiveV1: true,
        orderCreateWalletGateV1: true,
        directWithdrawalOnlyV1: false,
        directWalletAdjustmentV2: true,
        directWalletAdjustmentRoleAwareV2: true,
        directWalletAdjustmentHistoryV2: true,
        superAdminOperationalRole: "Admin",
        superAdminShadowIdentityV1: true,
        savedLocationsReady: true,
        connectedOrderAuthority: false,
        connectedOrderLockRemovedV1: true,
        connectedOrderAppOnly: false,
        connectedOrderManualBlockedUntilStart: false,
        connectedOrderReleaseOnStart: false,
        scheduledOrderConnectionLockExempt: true,
        scheduledOrderConnectedStateIsFree: true,
        smartDispatchSd1: true,
        smartDispatchOfferVisibilityV2: true,
        distanceIdPrefixV2: "Dis",
        privateChatExclusiveUntilStart: false,
        tripAnalyticsReportsReady: true,
        driverReportsReady: true,
        staffReportAllowedUserIds: ["0000", "0001"],
        adminConnectedOrderUnlockReady: false,
        exactAdminOnlyUnlock: false,
        privateChatSavedLocationCreatorOnly: true,
        multiStopPrivateChatV1: PRIVATE_CHAT_MULTI_STOP_ENABLED,
        threeStopStandardExtraV1: true,
        receiptLayoutUnchanged: true,
        capabilities,
        ...reportHealth
      });
    }
    const action = required(body.action, "action", 100).toUpperCase();
    const result = await dispatch(api, action, body);
    return res.json({ ok: true, action, result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    if ((exception instanceof ClientError || exception instanceof FareQuoteError)) {
      return res.json({ ok: false, code: exception.publicCode, message: exception.message }, exception.status);
    }
    if (exception instanceof AppwriteError) {
      log(`Appwrite error ${exception.status}: ${exception.message}`);
      const status = exception.status === 401 || exception.status === 403 ? 500 : exception.status === 409 ? 409 : 500;
      return res.json({ ok: false, code: "BACKEND_ERROR", message: exception.message }, status);
    }
    return res.json({ ok: false, code: "INTERNAL_ERROR", message: exception?.message || "Operation failed" }, 500);
  }
};

// MINGALARPAR_CUSTOMER_JOURNEY_V1
// New customer deposits are deliberately NOT legacy type=deposit. Old staff APKs
// cannot safely approve them: those APKs credit UserAccount.balance directly.
const CUSTOMER_DEPOSIT_TYPE = "customer_deposit";

function customerBankMethod(value) {
  const method = text(value).trim().toUpperCase().replace(/[\s_-]/g, "");
  if (["KPAY", "KBZPAY"].includes(method)) return "KBZPay";
  if (["WAVE", "WAVEPAY"].includes(method)) return "WavePay";
  throw new ClientError("Choose KPay or Wave Pay", 400, "PAYMENT_METHOD_INVALID");
}

async function requireCustomerAccount(api, actor) {
  if(normalizedRole(actor?.role)==="customer") return canonicalActorAccount(api,actor);
  const account = await orderActionActorAccount(api, actor);
  if (normalizedRole(account.role) !== "customer") {
    throw new ClientError("Customer account required", 403, "CUSTOMER_REQUIRED");
  }
  return account;
}

function customerRecordView(record) {
  return Object.fromEntries([
    "$id", "userId", "driverPhone", "amount", "paymentMethod", "slipUrl",
    "timestamp", "status", "type", "processedById", "referenceId", "balanceAfter", "description"
  ].filter(key => Object.hasOwn(record, key)).map(key => [key, record[key]]));
}

function sameCustomerDeposit(record, account, amount, method, slipUrl) {
  return text(record.userId) === text(account.userId) &&
    text(record.driverPhone) === text(account.phone) &&
    record.type === CUSTOMER_DEPOSIT_TYPE && Number(record.amount) === amount &&
    record.paymentMethod === method && record.slipUrl === slipUrl;
}

async function submitCustomerBankDeposit(api, actor, body) {
  const account = await requireCustomerAccount(api, actor);
  const amount = integer(body.amount, "amount", 5000);
  const method = customerBankMethod(body.paymentMethod);
  const fileId = required(body.fileId, "fileId", 36);
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,35}$/.test(fileId)) {
    throw new ClientError("Invalid receipt file", 400, "SLIP_INVALID");
  }
  const opHash = operationHash(actor, "CUSTOMER_BANK_DEPOSIT", body.operationKey);
  const requestId = stableId("customer-deposit", opHash);
  // Public image URL must not expose an internal Function API endpoint.
  const slipUrl = `https://sgp.cloud.appwrite.io/v1/storage/buckets/${encodeURIComponent(BUCKET_ID)}/files/${encodeURIComponent(fileId)}/view?project=${encodeURIComponent(api.project)}`;
  const existing = await api.maybeGet(TOPUPS, requestId);
  if (existing) {
    if (!sameCustomerDeposit(existing, account, amount, method, slipUrl)) {
      throw new ClientError("Retry does not match the original request", 409, "OPERATION_PAYLOAD_MISMATCH");
    }
    return { requestId, status: existing.status, duplicate: true };
  }
  const file = await api.storageFile(fileId);
  if (!["image/jpeg", "image/png", "image/webp"].includes(text(file.mimeType)) ||
      !Number.isFinite(Number(file.sizeOriginal)) || Number(file.sizeOriginal) < 1 || Number(file.sizeOriginal) > 8 * 1024 * 1024) {
    throw new ClientError("Receipt must be a JPG, PNG or WebP image up to 8 MB", 400, "SLIP_INVALID");
  }
  const tx = await api.createTransaction();
  try {
    const timestamp = now();
    const notice = chatDocument("system_notifications", "global", "", "money_sound").data;
    Object.assign(notice, {
      senderId: text(account.userId), senderPhone: text(account.phone),
      senderName: text(account.name || account.userId), senderRole: "Customer",
      text: `CUSTOMER · TRIP WALLET: ID ${text(account.userId)} — ${method} ${amount} Ks ငွေဖြည့်ရန် စစ်ဆေးပေးပါ။`,
      timestamp
    });
    await api.stage(tx.$id, [
      { action: "create", databaseId: DATABASE_ID, collectionId: TOPUPS, documentId: requestId,
        data: { customId: requestId, userId: text(account.userId), driverPhone: text(account.phone), amount,
          paymentMethod: method, slipUrl, timestamp, type: CUSTOMER_DEPOSIT_TYPE, status: "pending", processedById: "" } },
      { action: "create", databaseId: DATABASE_ID, collectionId: CHATS,
        documentId: stableId("customer-deposit-notice", requestId), data: notice }
    ]);
    await api.commit(tx.$id);
    return { requestId, status: "pending", duplicate: false };
  } catch (error) {
    try { await api.rollback(tx.$id); } catch {}
    // Resolve a concurrent retry OR an ambiguous commit response by durable ID.
    const committed = await api.maybeGet(TOPUPS, requestId);
    if (committed && sameCustomerDeposit(committed, account, amount, method, slipUrl)) {
      return { requestId, status: committed.status, duplicate: true };
    }
    throw error;
  }
}

async function reviewWalletDeposit(api, actor, body) {
  const reviewed=await api.get(TOPUPS,required(body.requestId||body.recordId,"requestId",128));
  if(reviewed.type===CUSTOMER_DEPOSIT_TYPE) return customerReviewBankDeposit(api,actor,{...body,recordId:reviewed.$id,approved:normalized(body.decision)==="approve",operationKey:body.operationKey||`deposit-review:${reviewed.$id}`});
  hasRole(actor, ["admin", "monitor"]);
  const requestId = required(body.requestId, "requestId", 128);
  const decision = normalized(body.decision);
  if (!["approve", "reject"].includes(decision)) throw new ClientError("Invalid decision", 400, "VALIDATION_ERROR");
  const operationId = stableId("deposit-review", requestId);
  for (let attempt = 0; attempt < MAX_TX_RETRIES; attempt += 1) {
    const tx = await api.createTransaction();
    try {
      const request = await api.get(TOPUPS, requestId, tx.$id);
      if (!["deposit", CUSTOMER_DEPOSIT_TYPE].includes(normalized(request.type))) {
        throw new ClientError("This is not a bank deposit", 409, "DEPOSIT_TYPE_INVALID");
      }
      customerBankMethod(request.paymentMethod); // Reject legacy direct-transfer markers.
      const status = normalized(request.status);
      if (["completed", "rejected"].includes(status)) {
        await api.rollback(tx.$id);
        return { requestId, status, duplicate: true };
      }
      if (status !== "pending") throw new ClientError("Deposit is not pending", 409, "DEPOSIT_NOT_PENDING");
      const targetIdentity = await exactlyOne(api, USERS, "userId", text(request.userId));
      let target = await api.get(USERS, targetIdentity.$id, tx.$id);
      if (text(request.driverPhone) !== text(target.phone)) {
        throw new ClientError("Deposit identity mismatch", 409, "DEPOSIT_IDENTITY_MISMATCH");
      }
      const customer = normalizedRole(target.role) === "customer";
      if (request.type === CUSTOMER_DEPOSIT_TYPE && !customer) {
        throw new ClientError("Customer account role changed; review the account before approving", 409, "DEPOSIT_ROLE_CHANGED");
      }
      const field = customer ? "customerTripBalance" : "balance";
      const amount = integer(request.amount, "amount", 1);
      const timestamp = now();
      const terminal = decision === "approve" ? "completed" : "rejected";
      await api.update(TOPUPS, requestId, {
        status: terminal, processedById: text(actor.userId),
        ...(customer ? { type: CUSTOMER_DEPOSIT_TYPE } : {})
      }, tx.$id);
      let balanceAfter = integer(target[field] || 0, field, 0);
      const operations = [];
      if (decision === "approve") {
        // Bound and increment server-side; no read-modify-write balance loss.
        await api.stage(tx.$id, [{ action: "increment", databaseId: DATABASE_ID, collectionId: USERS,
          documentId: target.$id, data: { attribute: field, value: amount, max: MAX_KS } }]);
        target = await api.get(USERS, target.$id, tx.$id);
        if ((normalizedRole(target.role) === "customer") !== customer) throw new ClientError("Account changed", 409, "DEPOSIT_ROLE_CHANGED");
        balanceAfter = integer(target[field], field, 0);
        operations.push(customer ? {
          action: "create", databaseId: DATABASE_ID, collectionId: CUSTOMER_WALLET_LEDGER,
          documentId: stableId("customer-bank-credit", requestId),
          data: { userId: text(target.userId), amount, type: "BANK_DEPOSIT", referenceId: requestId,
            balanceAfter, timestamp, description: `${customerBankMethod(request.paymentMethod)} approved by ${text(actor.userId)}` }
        } : {
          action: "create", databaseId: DATABASE_ID, collectionId: WALLET_HISTORY,
          documentId: stableId("bank-credit", requestId),
          data: { userId: text(target.userId), amount, type: "bank_deposit", timestamp }
        });
      }
      operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS,
        documentId: operationId, data: financeOperationData({
          operationKeyHash: hash(`deposit-review:${requestId}`), operationType: decision === "approve" ? "BANK_DEPOSIT_APPROVED" : "BANK_DEPOSIT_REJECTED",
          actor, target, amount, referenceId: requestId
        }) });
      const notice = chatDocument("support_chats", text(target.phone), "", decision === "approve" ? "money_sound" : "alert").data;
      Object.assign(notice, { senderId: "system", senderName: "System", senderPhone: "Admin", senderRole: "Admin",
        text: decision === "approve"
          ? `✅ ${customer ? "Customer Trip Wallet" : "Wallet"} သို့ ${amount} Ks ဖြည့်ပြီးပါပြီ။`
          : `❌ ${amount} Ks ငွေသွင်းလွှာကို ငြင်းပယ်ထားပါသည်။`, timestamp });
      operations.push({ action: "create", databaseId: DATABASE_ID, collectionId: CHATS,
        documentId: stableId("deposit-reviewed-notice", requestId), data: notice });
      await api.stage(tx.$id, operations);
      await api.commit(tx.$id);
      return { requestId, status: terminal, wallet: field, balanceAfter, duplicate: false };
    } catch (error) {
      try { await api.rollback(tx.$id); } catch {}
      const durable = await api.maybeGet(FINANCE_OPS, operationId);
      if (durable && normalized(durable.status) === "completed") {
        const request = await api.get(TOPUPS, requestId);
        return { requestId, status: normalized(request.status), duplicate: true };
      }
      if (!(error instanceof AppwriteError && error.status === 409) || attempt + 1 === MAX_TX_RETRIES) throw error;
    }
  }
  throw new ClientError("Deposit changed concurrently; retry", 409, "DEPOSIT_CONFLICT");
}

async function customerWalletHistory(api, actor, body) {
  const account = await requireCustomerAccount(api, actor);
  const kind = body.kind === "ledger" ? "ledger" : "deposits";
  const collection = kind === "ledger" ? CUSTOMER_WALLET_LEDGER : TOPUPS;
  const limit = integer(body.limit || 30, "limit", 1, 50);
  const cursor = text(body.cursor).trim();
  const queries = [query("equal", "userId", [text(account.userId)]), query("orderDesc", "timestamp"), query("limit", undefined, [limit + 1])];
  if (cursor) {
    const anchor = await api.get(collection, cursor);
    if (text(anchor.userId) !== text(account.userId)) throw new ClientError("Cursor not found", 404, "NOT_FOUND");
    queries.push(query("cursorAfter", undefined, [cursor]));
  }
  const page = await api.list(collection, queries);
  const rows = (page.documents || []).slice(0, limit);
  return { customerTripBalance: integer(account.customerTripBalance || 0, "customerTripBalance", 0),
    rows: rows.map(customerRecordView), nextCursor: page.documents.length > limit ? text(rows.at(-1)?.$id) : "" };
}

function customerOwnsOrder(account, order) {
  return normalizedRole(account.role) === "customer" && text(order.createdBy) === text(account.phone) &&
    text(order.creatorId) === text(account.userId) && order.isManualTrip !== true;
}

function customerOrderView(order) {
  return Object.fromEntries([
    "$id", "$updatedAt", "creatorId", "customerName", "customerPhone", "pickupAddress", "dropoffAddress",
    "pickupLat", "pickupLng", "dropoffLat", "dropoffLng",
    "status", "acceptedByName", "acceptedById", "acceptedBy", "carNo", "cost", "timestamp",
    "visibleOrderId", "orderDisplayIdV2", "dispatchWave", "dispatchHasClaim", "dispatchClaimRevealAt", "paymentMethod",
    "requestedVehicleClass", "customerPortalOrder", "customerNote", "isScheduled", "scheduledAt"
  ].filter(key => Object.hasOwn(order, key)).map(key => [key, order[key]]));
}

function customerJourneyStage(order, events = []) {
  const status = normalized(order.status);
  if (["cancelled", "canceled", "rejected", "expired"].includes(status)) return "CANCELLED";
  if (status === "completed") return "COMPLETED";
  if (["in_progress", "driving", "started"].includes(status)) return "IN_PROGRESS";
  const assigned = ["accepted", "assigned"].includes(status);
  if (assigned) {
    const driverEvents = events.filter(event => Number(event.timestamp || 0) >= Number(order.timestamp || 0) &&
      (text(event.senderId) === text(order.acceptedById) || text(event.senderPhone) === text(order.acceptedBy)));
    if (driverEvents.some(event => normalized(event.type) === "driver_arrived")) return "ARRIVED";
    if (driverEvents.some(event => normalized(event.type) === "customer_contacting")) return "CONTACTING";
    return "ACCEPTED";
  }
  if (order.dispatchHasClaim === true) return "ASSIGNING";
  if (order.customerPortalOrder === true && ["", "STAFF"].includes(text(order.dispatchWave).toUpperCase())) return "STAFF_REVIEW";
  return "FINDING_DRIVER";
}

async function customerTrips(api, actor, body) {
  const account = await requireCustomerAccount(api, actor);
  const limit = integer(body.limit || 30, "limit", 1, 50);
  const cursor = text(body.cursor).trim();
  const queries = [query("equal", "createdBy", [text(account.phone)]), query("orderDesc", "timestamp"), query("limit", undefined, [limit + 1])];
  if (cursor) {
    const anchor = await api.get(ORDERS, cursor);
    if (!customerOwnsOrder(account, anchor)) throw new ClientError("Cursor not found", 404, "NOT_FOUND");
    queries.push(query("cursorAfter", undefined, [cursor]));
  }
  const page = await api.list(ORDERS, queries);
  const rows = (page.documents || []).slice(0, limit);
  return { rows: rows.filter(order => customerOwnsOrder(account, order)).map(order => ({ ...customerOrderView(order), stage: customerJourneyStage(order) })),
    nextCursor: page.documents.length > limit ? text(rows.at(-1)?.$id) : "" };
}

async function customerAcceptedDriverView(api, order) {
  const phone = text(order?.acceptedBy).trim();
  const userId = text(order?.acceptedById).trim();
  if (!phone && !userId) return null;
  let profile = null;
  if (phone) {
    const page = await api.list(DRIVERS, [query("equal", "phone", [phone]), query("limit", undefined, [1])]);
    profile = page.documents?.[0] || null;
  }
  const rawBase64 = text(profile?.profilePicBase64).trim();
  return {
    phone,
    userId,
    name: text(order?.acceptedByName || profile?.name || userId).trim(),
    carNo: text(order?.carNo || profile?.carNo).trim(),
    profileImageUrl: text(profile?.profileImageUrl).trim().slice(0, 2000),
    // Avoid returning an unbounded legacy blob. Existing normal-size avatars still work.
    profilePicBase64: rawBase64.length <= 350000 ? rawBase64 : ""
  };
}

async function customerTripDetail(api, actor, body) {
  const account = await requireCustomerAccount(api, actor);
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get(ORDERS, orderId);
  if (!customerOwnsOrder(account, order)) throw new ClientError("Trip not found", 404, "NOT_FOUND");
  let events = [];
  if (["accepted", "assigned"].includes(normalized(order.status))) {
    const page = await api.list(CHATS, [query("equal", "channelId", [orderId]), query("orderDesc", "timestamp"), query("limit", undefined, [100])]);
    events = (page.documents || []).filter(event => event.chatCategory === "private_messages");
  }
  let trip = null;
  if (normalized(order.status) === "completed") {
    trip = await api.maybeGet(TRIPS, stableId("trip", orderId));
    if (!trip) {
      const page = await api.list(TRIPS, [query("equal", "customId", [orderId]), query("limit", undefined, [2])]);
      if (page.documents.length > 1) throw new ClientError("Duplicate trip records require staff review", 409, "TRIP_AMBIGUOUS");
      trip = page.documents[0] || null;
    }
    if (trip && (text(trip.customId) !== orderId || text(trip.driverId) !== text(order.acceptedById))) {
      throw new ClientError("Trip record linkage mismatch", 409, "TRIP_IDENTITY_MISMATCH");
    }
  }
  const paymentMethod = text(order.paymentMethod || "CASH").toUpperCase();
  let paymentStatus = trip ? "CASH_DUE_OR_COLLECTED" : "NOT_SETTLED";
  if (trip && paymentMethod === "WALLET") {
    const ledger = await api.maybeGet(CUSTOMER_WALLET_LEDGER, stableId("customer-trip-pay", orderId));
    paymentStatus = ledger && text(ledger.userId) === text(account.userId) && text(ledger.referenceId) === text(trip.$id) && Number(ledger.amount) === -Number(trip.cost)
      ? "PAID_BY_WALLET" : "PAYMENT_REVIEW_REQUIRED";
  }
  // TripRecord fields, not account/session documents, are returned after exact ownership checks.
  const safeTrip = trip ? Object.fromEntries(Object.entries(trip).filter(([key]) => !key.startsWith("$") || key === "$id")) : null;
  const driver = await customerAcceptedDriverView(api, order);
  return { order: customerOrderView(order), stage: customerJourneyStage(order, events), trip: safeTrip, driver,
    paymentMethod, paymentStatus, receiptReady: Boolean(trip),
    customerTripBalance: integer(account.customerTripBalance || 0, "customerTripBalance", 0) };
}

async function declineCustomerStaffOffer(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId = required(body.orderId, "orderId", 128);
  const tx = await api.createTransaction();
  try {
    const order = await api.get(ORDERS, orderId, tx.$id);
    const offer = await api.get(DISPATCH_OFFERS, sd1OfferId(orderId, text(actor.userId)), tx.$id);
    if (order.customerPortalOrder !== true || text(offer.wave).toUpperCase() !== "STAFF" || text(offer.userId) !== text(actor.userId)) {
      throw new ClientError("No Customer staff offer", 403, "STAFF_OFFER_NOT_FOUND");
    }
    if (offer.status === "DECLINED" && ["GLOBAL_READY", "GLOBAL"].includes(text(order.dispatchWave).toUpperCase())) {
      await api.rollback(tx.$id);
      return { orderId, released: true, duplicate: true, releaseReason: "CUSTOMER_STAFF_DECLINED" };
    }
    if (!lifecycleAcceptableStatus(order.status) || order.iceOrder === true || order.dispatchHasClaim === true ||
        text(order.dispatchWave).toUpperCase() !== "STAFF" || offer.status !== "OFFERED") {
      throw new ClientError("Staff review is no longer active", 409, "STAFF_GATE_CLOSED");
    }
    const claim = await api.maybeGet(DISPATCH_CLAIMS, sd1ClaimId(orderId));
    if (claim) throw new ClientError("Order already claimed", 409, "ORDER_CLAIMED");
    // Touch the same RideOrder as the acceptance transaction, so claim/decline
    // races conflict at commit rather than undoing a winner.
    await api.update(DISPATCH_OFFERS, offer.$id, { status: "DECLINED" }, tx.$id);
    await api.update(ORDERS, orderId, { dispatchWave: "GLOBAL_READY", dispatchStartedAt: now() }, tx.$id);
    await api.commit(tx.$id);
    return { orderId, released: true, remaining: 0, releaseReason: "CUSTOMER_STAFF_DECLINED" };
  } catch (error) {
    try { await api.rollback(tx.$id); } catch {}
    throw error;
  }
}

async function customerByPhoneMaybe(api, phone) {
  const result = await api.list(CUSTOMERS, [
    query("equal", "phone", [phone]),
    query("limit", undefined, [2])
  ]);
  if ((result.documents || []).length > 1) throw new ClientError("Customer phone is ambiguous", 409, "CUSTOMER_PHONE_AMBIGUOUS");
  return (result.documents || [])[0] || null;
}

async function canonicalAuthAccount(api, phone, passcodeProof) {
  const account = await customerByPhoneMaybe(api, phone);
  if (account) return account;
  // Pending registration has no UserAccount until staff approval succeeds.
  const page = await api.list(STRICT_ID_REGISTRATIONS, [
    query("equal", "phone", [phone]), query("limit", undefined, [2])
  ]);
  const requests = page.documents || [];
  if (requests.length > 1 || Number(page.total || requests.length) > requests.length)
    throw new ClientError("Customer registration records မတူညီနေပါ။ Admin ကို ဆက်သွယ်ပါ။", 409, "CUSTOMER_REQUEST_AMBIGUOUS");
  const request = requests[0];
  if (!request || normalizedRole(request.selectedRole) !== "customer" || text(request.passcode) !== passcodeProof)
    throw new ClientError("ဖုန်းနံပါတ် သို့မဟုတ် Passcode မမှန်ပါ။", 401, "AUTH_FAILED");
  const status = text(request.status).trim().toLowerCase();
  if (status === "pending")
    throw new ClientError("Customer အကောင့်ကို Admin approve ပေးရန် စောင့်ဆိုင်းနေပါသည်။", 403, "CUSTOMER_APPROVAL_PENDING");
  if (status === "declined" || status === "rejected")
    throw new ClientError("Customer အကောင့်ဖွင့်ရန် တောင်းဆိုမှုကို ငြင်းပယ်ထားပါသည်။ Admin ကို ဆက်သွယ်ပါ။", 403, "CUSTOMER_REGISTRATION_DECLINED");
  if (status === "approved" || status === "customer_created")
    throw new ClientError("Approve ပေးထားသော်လည်း Customer အကောင့် record မတွေ့ပါ။ Admin ကို ဆက်သွယ်ပါ။", 409, "CUSTOMER_APPROVED_ACCOUNT_MISSING");
  throw new ClientError("ဖုန်းနံပါတ် သို့မဟုတ် Passcode မမှန်ပါ။", 401, "AUTH_FAILED");
}

async function canonicalSessionAccount(api, session) {
  if (normalizedRole(session?.role) === "customer") return api.get(CUSTOMERS, text(session.accountDocumentId));
  return api.get(USERS, text(session.accountDocumentId));
}

async function canonicalActorAccount(api, actor) {
  const userId = required(actor?.userId, "actor userId", 32);
  if (normalizedRole(actor?.role) === "customer") return exactlyOne(api, CUSTOMERS, "userId", userId);
  return exactlyOne(api, USERS, "userId", userId);
}

function customerWalletValue(account) {
  return integer(account?.customerTripBalance ?? account?.walletBalance ?? 0, "walletBalance", 0);
}

function customerWalletStatusForAccount(account){
  if(normalizedRole(account?.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const {balance:walletBalance,minimumBalance:minimumKs}=customerOrderWalletStatusForAccount(account);
  return {walletBalance,customerTripBalance:walletBalance,minimumKs};
}

async function publicCustomerRegister(api, body) {
  // MINGALARPAR_CUSTOMER_APPROVAL_REQUIRED_V1
  // Account creation remains exclusively in the existing staff approval flow.
  const name = required(body.name, "name", 80).trim();
  const phone = required(body.phone, "phone", 20).trim();
  const passcodeProof = required(body.passcodeProof, "passcodeProof", 256).trim();
  if (!/^09\d{7,9}$/.test(phone)) throw new ClientError("Phone Number must start 09 and contain 9 to 11 digits",400,"PHONE_INVALID");
  if (passcodeProof.length < 32) throw new ClientError("Passcode proof is invalid",400,"PASSCODE_PROOF_INVALID");
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;
  try {
    const accounts = await api.list(USERS, [query("equal", "phone", [phone]), query("limit", undefined, [1])], false, transactionId);
    if ((accounts.documents || []).length) throw new ClientError("This phone already has an account",409,"PHONE_ALREADY_REGISTERED");
    const requests = await api.list(STRICT_ID_REGISTRATIONS, [query("equal", "phone", [phone]), query("limit", undefined, [2])], false, transactionId);
    if ((requests.documents || []).length > 1) throw new ClientError("Registration phone is ambiguous",409,"REGISTRATION_PHONE_AMBIGUOUS");
    const existing = (requests.documents || [])[0];
    if (existing && normalized(existing.status) !== "declined") {
      throw new ClientError(normalized(existing.status) === "pending" ? "အကောင့်အတည်ပြုရန် စောင့်ဆိုင်းနေပါသည်။" : "This phone already has a registration",409,"REGISTRATION_ALREADY_SUBMITTED");
    }
    const requestData = {
      phone, passcode: passcodeProof, name, licenseNo: "", carType: "Customer", carNo: "N/A", township: "N/A", hasCng: false,
      status: "pending", selectedRole: "Customer", initialWallet: 0, userId: "", requestedAt: Date.now(), reviewedAt: 0,
      reviewedBy: "", declineReason: "", vehicleClass: "OTHERS", fcmToken: ""
    };
    if (existing) await api.update(STRICT_ID_REGISTRATIONS, existing.$id, requestData, transactionId);
    else await api.create(STRICT_ID_REGISTRATIONS, stableId("customer-registration", phone), requestData, transactionId);
    await api.commit(transactionId); committed = true;
    return {role: "Customer", approvalRequired: true, active: false, status: "pending"};
  } catch (error) {
    if (!committed) { try { await api.rollback(transactionId); } catch {} }
    throw error;
  }
}

function customerAdminRole(actor){ return normalizedRole(actor?.role); }
function requireCustomerManager(actor){ hasRole(actor,["superadmin","admin","monitor"]); }

async function customerTarget(api,userId){
  const account=await exactlyOne(api,CUSTOMERS,"userId",required(userId,"userId",32));
  if(normalizedRole(account.role)!=="customer")throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED");
  return account;
}

async function customerAdminSetBan(api,actor,body){
  requireCustomerManager(actor);
  const target=await customerTarget(api,body?.userId);
  const bannedUntil=integer(Number(body?.bannedUntil||0),"bannedUntil",0,9007199254740991);
  await api.update(CUSTOMERS,target.$id,{bannedUntil});
  return {userId:text(target.userId),bannedUntil};
}

async function customerAdminResetPassword(api,actor,body){
  requireCustomerManager(actor);
  const target=await customerTarget(api,body?.userId);
  const passcodeProof=required(body?.passcodeProof,"passcodeProof",256).trim();
  if(passcodeProof.length<32) throw new ClientError("Passcode proof is invalid",400,"PASSCODE_PROOF_INVALID");
  await api.update(CUSTOMERS,target.$id,{passcode:passcodeProof});
  // V1 compatibility shadow until runtime-finalize.
  const shadow=await api.maybeGet(USERS,text(target.legacyUserAccountId)||target.$id);
  if(shadow && (USERS !== CUSTOMERS || shadow.$id !== target.$id)) await api.update(USERS,shadow.$id,{passcode:passcodeProof});
  return {userId:text(target.userId),reset:true};
}

async function customerAdminDelete(api,actor,body){
  requireCustomerAdmin(actor);
  const target=await customerTarget(api,body?.userId);
  const sessions = await api.list(SESSIONS, [query("equal","userId",[text(target.userId)]),query("limit",undefined,[100])]);
  const customerSessions = await api.list(CUSTOMER_SESSIONS, [query("equal","userId",[text(target.userId)]),query("limit",undefined,[100])]);
  for(const session of sessions.documents||[]){
    await api.update(SESSIONS,session.$id,{revoked:true});
  }
  for(const session of customerSessions.documents||[]){
    await api.update(CUSTOMER_SESSIONS,session.$id,{revoked:true});
  }
  const shadowId=text(target.legacyUserAccountId)||text(target.$id);
  const shadow=await api.maybeGet(USERS,shadowId);
  if(shadow && (USERS !== CUSTOMERS || shadow.$id !== target.$id)) await api.delete(USERS,shadow.$id);
  await api.delete(CUSTOMERS,target.$id);
  return {userId:text(target.userId),deleted:true,legacyShadowDelete:true,sessionsRevoked:(sessions.documents||[]).length};
}

async function customerAdminDirectTopup(api,actor,body){
  requireCustomerAdmin(actor);
  const target=await customerTarget(api,body?.userId);
  const amount=integer(Number(body?.amount),"amount",1,100000000);
  const operationKey=required(body?.operationKey,"operationKey",256);
  const opHash=operationHash(actor,"CUSTOMER_ADMIN_DIRECT_TOPUP",operationKey);
  const opId=stableId("customer-direct-topup",opHash);
  const prev=await completedOperation(api,opId);
  if(prev){
    const fresh=await api.get(CUSTOMERS,target.$id);
    const walletBalance=customerWalletValue(fresh);
    return {userId:text(target.userId),amount,walletBalance,duplicate:true};
  }
  const tx=await api.createTransaction(); const txId=required(tx?.$id,"transactionId",128); let committed=false;
  try{
    const fresh=await api.get(CUSTOMERS,target.$id,txId);
    const after=customerWalletValue(fresh)+amount;
    const ts=now();
    await api.stage(txId,[
      {action:"update",databaseId:DATABASE_ID,collectionId:CUSTOMERS,documentId:fresh.$id,data:{customerTripBalance:after}},
      {action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,documentId:stableId("customer-direct-ledger",opHash),
       data:{userId:text(fresh.userId),amount,type:"DIRECT_TOPUP",referenceId:opId,balanceAfter:after,timestamp:ts,description:`Staff direct top-up ${amount} Ks`}},
      {action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:opId,
       data:financeOperationData({operationKeyHash:opHash,operationType:"CUSTOMER_ADMIN_DIRECT_TOPUP",actor,target:fresh,amount,referenceId:fresh.$id})}
    ]);
    await api.commit(txId);committed=true;
    return {userId:text(fresh.userId),amount,walletBalance:after,duplicate:false};
  }catch(e){if(!committed)try{await api.rollback(txId)}catch{}throw e;}
}

async function customerReviewBankDeposit(api,actor,body){
  requireCustomerManager(actor);
  const recordId=required(body?.recordId,"recordId",128);
  const approved=body?.approved===true;
  const operationKey=required(body?.operationKey,"operationKey",256);
  const opHash=operationHash(actor,"CUSTOMER_REVIEW_BANK_DEPOSIT",operationKey);
  const opId=stableId("customer-bank-review",opHash);
  const previous=await completedOperation(api,opId);
  if(previous) return {recordId,approved,duplicate:true};

  const topup=await api.get(TOPUPS,recordId);
  if(text(topup.type).trim().toLowerCase()!=="customer_deposit")
    throw new ClientError("Customer deposit required",409,"CUSTOMER_DEPOSIT_REQUIRED");
  if(text(topup.status).trim().toLowerCase()!=="pending")
    return {recordId,approved:text(topup.status).trim().toLowerCase()==="completed",duplicate:true,status:text(topup.status)};

  const target=await customerTarget(api,text(topup.userId));
  if(text(target.phone).trim()!==text(topup.driverPhone).trim())
    throw new ClientError("Customer deposit identity mismatch",409,"CUSTOMER_DEPOSIT_IDENTITY_MISMATCH");
  const amount=integer(Number(topup.amount),"amount",1,100000000);

  const tx=await api.createTransaction();
  const txId=required(tx?.$id,"transactionId",128);
  let committed=false;
  try{
    const freshTopup=await api.get(TOPUPS,recordId,txId);
    if(text(freshTopup.status).trim().toLowerCase()!=="pending")
      throw new ClientError("Deposit already reviewed",409,"DEPOSIT_ALREADY_REVIEWED");
    const fresh=await api.get(CUSTOMERS,target.$id,txId);
    const before=customerWalletValue(fresh);
    const after=approved?before+amount:before;
    const ts=now();
    const writes=[
      {action:"update",databaseId:DATABASE_ID,collectionId:TOPUPS,documentId:freshTopup.$id,
        data:{status:approved?"completed":"rejected",processedById:text(actor.userId)}}
    ];
    if(approved){
      writes.push(
        {action:"update",databaseId:DATABASE_ID,collectionId:CUSTOMERS,documentId:fresh.$id,
          data:{walletBalance:after,updatedAt:ts}},
        {action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,
          documentId:stableId("customer-bank-ledger",opHash),
          data:{userId:text(fresh.userId),amount,type:"BANK_DEPOSIT",referenceId:freshTopup.$id,
            balanceAfter:after,timestamp:ts,description:`Bank deposit ${amount} Ks`}},
        {action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:opId,
          data:financeOperationData({operationKeyHash:opHash,operationType:"CUSTOMER_REVIEW_BANK_DEPOSIT",
            actor,target:fresh,amount,referenceId:freshTopup.$id})}
      );
    }
    await api.stage(txId,writes);
    await api.commit(txId);
    committed=true;
    return {recordId,approved,walletBalance:after,duplicate:false};
  }catch(error){
    if(!committed) try{await api.rollback(txId)}catch{}
    throw error;
  }
}

async function customerWalletRedeemCanonical(api,actor,body){
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const code=required(body?.code,"code",64).toUpperCase();
  const operationKey=required(body?.operationKey,"operationKey",256);
  const opHash=operationHash(actor,"CUSTOMER_WALLET_REDEEM_CODE",operationKey);
  const opId=stableId("customer-wallet-code",opHash);
  const prev=await completedOperation(api,opId);
  if(prev){const fresh=await api.get(CUSTOMERS,account.$id);const walletBalance=customerWalletValue(fresh);return {amount:integer(prev.amount||0,"amount",0),walletBalance,customerTripBalance:walletBalance,duplicate:true};}
  const page=await api.list(REDEEMS,[query("equal","code",[code]),query("limit",undefined,[2])]);
  if(page.documents.length!==1) throw new ClientError("Redeem Code မမှန်ပါ",404,"REDEEM_NOT_FOUND");
  const redeem=page.documents[0];
  const tx=await api.createTransaction();const txId=required(tx?.$id,"transactionId",128);let committed=false;
  try{
    const freshCode=await api.get(REDEEMS,redeem.$id,txId);
    if(normalized(freshCode.status)!=="active") throw new ClientError("Redeem Code အသုံးပြုပြီးပါပြီ",409,"REDEEM_USED");
    const fresh=await api.get(CUSTOMERS,account.$id,txId);
    const amount=integer(freshCode.amount,"amount",1);
    const after=customerWalletValue(fresh)+amount;
    const ts=now();
    await api.stage(txId,[
      {action:"update",databaseId:DATABASE_ID,collectionId:REDEEMS,documentId:freshCode.$id,data:{status:"used",usedBy:text(fresh.userId)}},
      {action:"update",databaseId:DATABASE_ID,collectionId:CUSTOMERS,documentId:fresh.$id,data:{walletBalance:after,updatedAt:ts}},
      {action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,documentId:stableId("customer-wallet-code",opHash),
       data:{userId:text(fresh.userId),amount,type:"REDEEM_CODE",referenceId:freshCode.$id,balanceAfter:after,timestamp:ts,description:`Redeem ${code}`}},
      {action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:opId,
       data:financeOperationData({operationKeyHash:opHash,operationType:"CUSTOMER_WALLET_REDEEM_CODE",actor,target:fresh,amount,referenceId:freshCode.$id})}
    ]);
    await api.commit(txId);committed=true;
    return {amount,walletBalance:after,customerTripBalance:after,duplicate:false};
  }catch(e){if(!committed)try{await api.rollback(txId)}catch{}throw e;}
}

async function customerFcmTokenSync(api,actor,body){
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const fcmToken=required(body?.fcmToken,"fcmToken",4096).trim();
  await api.update(CUSTOMERS,account.$id,{fcmToken,updatedAt:now()});
  return {updated:true};
}

async function upsertCustomerOrderProjection(api, actor, body, result) {
  if (normalizedRole(actor?.role) !== "customer") return "";

  const orderDocumentId = required(body?.orderDocumentId, "orderDocumentId", 128);
  const orderData = body?.orderData || {};
  // Recoveries must never replace the booked projection with retry coordinates.
  if (result?.recovered && await api.maybeGet(CUSTOMER_ORDERS, orderDocumentId)) return orderDocumentId;
  const ride = await api.maybeGet(ORDERS, orderDocumentId);

  const data = {
    rideOrderId: orderDocumentId,
    customerId: text(actor?.userId).slice(0, 32),
    customerPhone: text(actor?.phone).slice(0, 32),
    displayId: text(result?.displayId || ride?.customId || orderData?.customId).slice(0, 128),
    status: text(ride?.status || orderData?.status || "pending").slice(0, 64),
    pickupAddress: text(ride?.pickupAddress ?? orderData?.pickupAddress).slice(0, 1000),
    dropoffAddress: text(ride?.dropoffAddress ?? orderData?.dropoffAddress).slice(0, 1000),
    pickupLat: Number(orderData?.pickupLat || 0),
    pickupLng: Number(orderData?.pickupLng || 0),
    mapLink: text(orderData?.mapLink).slice(0, 2048),
    dropoffMapLink: text(orderData?.dropoffMapLink).slice(0, 2048),
    audioUrl: text(orderData?.audioBase64).slice(0, 4096),
    dispatchType: text(orderData?.dispatchType || ride?.dispatchType || "GLOBAL").slice(0, 32),
    dispatchCenterLat: Number(orderData?.dispatchCenterLat || 0),
    dispatchCenterLng: Number(orderData?.dispatchCenterLng || 0),
    paymentMethod: text(orderData?.paymentMethod || "CASH").slice(0, 16),
    customerNote: text(orderData?.customerNote).slice(0, 1000),
    requestedVehicleClass: text(orderData?.requestedVehicleClass || "OTHERS").slice(0, 16),
    createdAt: Number(orderData?.timestamp || ride?.timestamp || now()),
    updatedAt: now()
  };

  const existing = await api.maybeGet(CUSTOMER_ORDERS, orderDocumentId);
  if (existing) await api.update(CUSTOMER_ORDERS, orderDocumentId, data);
  else await api.create(CUSTOMER_ORDERS, orderDocumentId, data);

  return orderDocumentId;
}

function cancellationCompensationRequired(statusValue, explicitPreStartCompensation, driverArrivedProof = false) {
  const status = normalized(statusValue);
  return status === "in_progress" || driverArrivedProof === true ||
    (explicitPreStartCompensation === true && new Set(["accepted", "assigned", "active"]).has(status));
}

async function cancellationDriverArrivedProof(api, orderId, transactionId = "") {
  // Durable lifecycle truth: scan only this private-chat order channel.  Paginate
  // so a long conversation cannot hide an older driver_arrived system event.
  for (let offset = 0; offset < 5000; offset += 100) {
    const result = await api.list(
      CHATS,
      [
        query("equal", "channelId", [orderId]),
        query("limit", undefined, [100]),
        query("offset", undefined, [offset])
      ],
      false,
      transactionId
    );
    const rows = result.documents || [];
    if (rows.some((row) => normalized(row.type) === "driver_arrived")) return true;
    if (rows.length < 100) return false;
  }
  return false;
}

function callmeBellIdentitySet(actor) {
  return new Set([text(actor?.userId), text(actor?.phone)].map(v => normalized(v)).filter(Boolean));
}

function callmeBellOwnMessage(actor, message) {
  const ids = callmeBellIdentitySet(actor);
  return ids.has(normalized(message?.senderId)) || ids.has(normalized(message?.senderPhone));
}

function callmeBellHuman(message) {
  return text(message?.senderId) !== "system" && normalized(message?.type) !== "chat_bell";
}

function callmePrivateParticipant(order, actor) {
  const ids = callmeBellIdentitySet(actor);
  return [order?.creatorId, order?.creatorPublicUserId, order?.createdBy,
          order?.acceptedById, order?.acceptedByPublicId, order?.acceptedBy]
    .map(v => normalized(v)).filter(Boolean).some(v => ids.has(v));
}

async function markPrivateMessagesRead(api, actor, body) {
  const channelId = required(body.channelId, "channelId", 100);
  if (!Array.isArray(body.documentIds) || body.documentIds.length < 1 || body.documentIds.length > 50)
    throw new ClientError("Expected 1..50 visible message document IDs", 400, "PRIVATE_READ_IDS_INVALID");
  const order = await api.get("RideOrder", channelId);
  if (!callmePrivateParticipant(order, actor))
    throw new ClientError("This Private conversation is not yours", 403, "PRIVATE_READ_FORBIDDEN");
  const ids = [...new Set(body.documentIds.map(id => required(id, "documentId", 128)))];
  const loaded = [];
  for (let offset = 0; offset < ids.length; offset += 10) {
    loaded.push(...await Promise.all(ids.slice(offset, offset + 10).map(id => api.maybeGet(CHATS, id))));
  }
  for (const message of loaded.filter(Boolean)) {
    if (message.chatCategory !== "private_messages" || text(message.channelId) !== channelId)
      throw new ClientError("Message belongs to another conversation", 403, "PRIVATE_READ_MESSAGE_FORBIDDEN");
  }
  const changes = loaded.filter(message => message && callmeBellHuman(message) &&
    !callmeBellOwnMessage(actor, message) && message.isRead !== true);
  for (let offset = 0; offset < changes.length; offset += 10) {
    await Promise.all(changes.slice(offset, offset + 10).map(message =>
      api.update(CHATS, message.$id, { isRead: true })));
  }
  return { privateReadReceiptV1: true, acknowledgedDocumentIds: ids, changed: changes.length, moneyWrites: 0 };
}

async function chatBellV1(api, actor, body) {
  const category = required(body.chatCategory, "chatCategory", 40);
  const channelId = required(body.channelId, "channelId", 100);
  if (!new Set(["support_chats", "private_messages"]).has(category))
    throw new ClientError("Bell is allowed only in Support or Private Chat", 400, "CHAT_BELL_CATEGORY_INVALID");

  // CALLMETAXI_CHAT_BELL_MANUAL_NUDGE_V1
  // Explicit manual nudge: no unread/read-state query or dependency.
  const staff = supportReadStaff(actor.role);
  if (category === "support_chats") {
    if (!staff && text(actor.phone) !== channelId)
      throw new ClientError("This Support conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");
  } else {
    const order = await api.get("RideOrder", channelId);
    if (!callmePrivateParticipant(order, actor))
      throw new ClientError("This Private conversation is not yours", 403, "CHAT_BELL_FORBIDDEN");
  }

  const timestamp = now();
  const nonce = Math.random().toString(36).slice(2, 10);
  const documentId = stableId("chat-bell", `${category}:${channelId}:${actor.$id}:${timestamp}:${nonce}`);
  await api.create(CHATS, documentId, {
    customId: documentId,
    chatCategory: category,
    channelId,
    senderId: text(actor.userId),
    senderName: text(actor.name).trim() || "Call Me Taxi",
    senderPhone: text(actor.phone),
    senderRole: text(actor.role),
    text: "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
    message: "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
    imageBase64: "",
    audioBase64: "",
    timestamp,
    type: "chat_bell",
    isRead: false
  });
  return {
    chatBellV1: true,
    chatBellManualNudgeV1: true,
    duplicate: false,
    bellId: documentId,
    readStateChecked: false
  };
}

function supportReadStaff(value) {
  return new Set(["admin", "superadmin", "monitor", "moderator"]).has(normalized(value).replace(/[ _-]/g, ""));
}

function supportReadCustomer(message) {
  const role = normalized(message.senderRole).replace(/[ _-]/g, "");
  const phone = normalized(message.senderPhone).replace(/[ _-]/g, "");
  return text(message.senderId) !== "system" && !supportReadStaff(role) && role !== "staff" &&
    !new Set(["admin", "superadmin", "staff"]).has(phone);
}

async function markSupportMessagesRead(api, actor, body) {
  const channelId = required(body.channelId, "channelId", 100);
  if (!Array.isArray(body.documentIds) || body.documentIds.length < 1 || body.documentIds.length > 50)
    throw new ClientError("Expected 1..50 visible message document IDs", 400, "SUPPORT_READ_IDS_INVALID");
  const ids = [...new Set(body.documentIds.map(id => required(id, "documentId", 128)))];
  const staff = supportReadStaff(actor.role);
  if (!staff && text(actor.phone) !== channelId)
    throw new ClientError("This Support conversation is not yours", 403, "SUPPORT_READ_FORBIDDEN");
  let lastError;
  for (let attempt = 0; attempt < MAX_TX_RETRIES; attempt++) {
    const transaction = await api.createTransaction();
    const tx = required(transaction?.$id, "transactionId", 128);
    try {
      // Revalidate the exact captured session in the transaction; never use a supplied UI role.
      const session = await api.get(SESSIONS, actor.sessionDocumentId, tx);
      const account = await api.get(USERS, actor.$id, tx);
      if (session.revoked === true || Number(session.expiresAt || 0) <= now() ||
          text(session.accountDocumentId) !== actor.$id || text(session.phone) !== text(account.phone) ||
          text(session.userId) !== text(account.userId) ||
          normalizedRole(session.role) !== normalizedRole(account.role) ||
          (text(session.deviceIdHash) && text(account.currentDeviceId) && hash(account.currentDeviceId) !== session.deviceIdHash))
        throw new ClientError("Session closed or changed", 401, "SESSION_STALE");
      if (Number(account.bannedUntil || 0) > now())
        throw new ClientError("Account is suspended", 403, "ACCOUNT_BANNED");
      if (text(account.phone) !== text(actor.phone) || supportReadStaff(account.role) !== staff)
        throw new ClientError("Account changed", 401, "SESSION_ROLE_CHANGED");
      const loaded = [];
      for (let offset = 0; offset < ids.length; offset += 10) {
        loaded.push(...await Promise.all(ids.slice(offset, offset + 10).map(id => api.maybeGet(CHATS, id, tx))));
      }
      for (const message of loaded.filter(Boolean)) {
        if (message.chatCategory !== "support_chats" || text(message.channelId) !== channelId)
          throw new ClientError("Message belongs to another conversation", 403, "SUPPORT_READ_MESSAGE_FORBIDDEN");
      }
      const eligible = loaded.filter(message => message &&
        (staff ? supportReadCustomer(message) : !supportReadCustomer(message)) &&
        text(message.senderId) !== text(actor.userId) && text(message.senderPhone) !== text(actor.phone));
      const changes = eligible.filter(message => message.isRead !== true);
      for (let offset = 0; offset < changes.length; offset += 10) {
        await Promise.all(changes.slice(offset, offset + 10).map(message => api.update(CHATS, message.$id, { isRead: true }, tx)));
      }
      if (changes.length) await api.commit(tx); else await api.rollback(tx);
      return { supportSharedReadV1: true, direction: staff ? "STAFF_INBOX" : "OWNER_INBOX",
        acknowledgedDocumentIds: ids, changed: changes.length, moneyWrites: 0 };
    } catch (error) {
      lastError = error;
      try { await api.rollback(tx); } catch { }
      if (!(error instanceof AppwriteError) || error.status !== 409 || attempt + 1 >= MAX_TX_RETRIES) throw error;
    }
  }
  throw lastError;
}

function customerTrackingCoordinate(lat, lng) {
  return typeof lat === "number" && typeof lng === "number" &&
    Number.isFinite(lat) && Number.isFinite(lng) && lat >= -90 && lat <= 90 &&
    lng >= -180 && lng <= 180 && !(lat === 0 && lng === 0);
}

function customerRouteNearest(points, driver) {
  const scale = Math.max(0.000001, Math.cos(driver.lat * Math.PI / 180));
  let best = { distance: Infinity, index: 0, point: null };
  for (let i = 0; i < points.length - 1; i++) {
    const a = points[i], b = points[i + 1];
    const ax = (a[1] - driver.lng) * scale * 111320, ay = (a[0] - driver.lat) * 111320;
    const bx = (b[1] - driver.lng) * scale * 111320, by = (b[0] - driver.lat) * 111320;
    const dx = bx - ax, dy = by - ay, denom = dx * dx + dy * dy;
    const t = denom ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / denom)) : 0;
    const distance = Math.hypot(ax + t * dx, ay + t * dy);
    if (distance < best.distance) best = { distance, index: i, point: [a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])] };
  }
  return best;
}

function customerRouteEncode(points) {
  let lat = 0, lng = 0, encoded = "";
  const delta = value => {
    let n = value < 0 ? -value * 2 - 1 : value * 2, out = "";
    while (n >= 32) { out += String.fromCharCode((n % 32) + 95); n = Math.floor(n / 32); }
    return out + String.fromCharCode(n + 63);
  };
  for (const p of points) {
    const a = Math.round(p[0] * 100000), b = Math.round(p[1] * 100000);
    encoded += delta(a - lat) + delta(b - lng); lat = a; lng = b;
  }
  return encoded;
}

function customerRouteDecode(encoded) {
  if (typeof encoded !== "string" || encoded.length > 100000) return [];
  let index = 0, lat = 0, lng = 0; const points = [];
  const delta = () => {
    let result = 0, shift = 0, byte;
    do {
      if (index >= encoded.length || shift > 30) throw Error("Invalid route");
      byte = encoded.charCodeAt(index++) - 63;
      if (byte < 0 || byte > 63) throw Error("Invalid route");
      result += (byte & 31) * 2 ** shift; shift += 5;
    } while (byte >= 32);
    return result % 2 ? -(result + 1) / 2 : result / 2;
  };
  try {
    while (index < encoded.length) {
      lat += delta(); lng += delta();
      if (points.length >= 10000 || !customerTrackingCoordinate(lat / 100000, lng / 100000)) return [];
      points.push([lat / 100000, lng / 100000]);
    }
  } catch (_) { return []; }
  return points;
}

function customerRouteForDriver(cached, driver) {
  if (!cached.route.available || cached.points.length < 2) return cached.route;
  const nearest = customerRouteNearest(cached.points, driver);
  if (nearest.distance > 50) return cached.route;
  const remaining = [nearest.point, ...cached.points.slice(nearest.index + 1)];
  return { ...cached.route, encodedPolyline: customerRouteEncode(remaining) };
}

function customerCoordinateLink(lat,lng) { return `https://maps.google.com/?q=${lat},${lng}`; }

function customerCoordinateFromLink(link) {
  const match = /[?&]q=(-?[\d.]+),(-?[\d.]+)/.exec(text(link));
  if (!match || !customerTrackingCoordinate(Number(match[1]),Number(match[2]))) return null;
  return {lat:Number(match[1]),lng:Number(match[2])};
}

async function customerFareQuote(api,actor,body) {
  await customerWriteIdentity(api,actor);
  const existing = await api.maybeGet(ORDERS,text(body.orderDocumentId));
  if (existing) throw new ClientError("Booking already exists",409,"CUSTOMER_QUOTE_ALREADY_BOOKED");
  return issueCustomerFareQuote(api,actor,body,customerRouteEncode);
}

async function customerPickupRoadRoute(api,order,driver) {
  const cacheKey=`ors:${order.$id}:${driver.phone}:${order.pickupLat}:${order.pickupLng}`;
  const cached=customerRouteCache.get(cacheKey),time=now();
  if(cached){
    const offRoad=customerRouteNearest(cached.points,driver).distance>75;
    const moved=multiStopDistanceMeters(cached.driver.lat,cached.driver.lng,driver.lat,driver.lng)>100;
    if ((cached.route.available && (!offRoad || !moved || time-cached.at<30000)) || (!cached.route.available && time-cached.at<60000))
      return customerRouteForDriver(cached,driver);
  }
  if(customerRouteInflight.has(cacheKey))return customerRouteInflight.get(cacheKey);
  if(customerRouteCache.size>=128)customerRouteCache.delete(customerRouteCache.keys().next().value);
  const task=(async()=>{
    let route,points=[];
    try {route=await fetchCustomerRoadRoute(api,text(order.creatorId),order.$id,driver,{lat:order.pickupLat,lng:order.pickupLng},customerRouteEncode);points=customerRouteDecode(route.encodedPolyline);}
    catch(error){route={available:false,reason:error.publicCode||"CUSTOMER_ROUTE_UNAVAILABLE",message:error.message};}
    const entry={at:now(),route,points,driver:{lat:driver.lat,lng:driver.lng}};
    customerRouteCache.set(cacheKey,entry);return customerRouteForDriver(entry,driver);
  })();
  customerRouteInflight.set(cacheKey,task);
  try{return await task;}finally{customerRouteInflight.delete(cacheKey);}
}

async function customerAuthorizedOrder(api, actor, body) {
  const account = await canonicalActorAccount(api, actor);
  if (normalizedRole(account.role) !== "customer")
    throw new ClientError("Customer account required", 403, "CUSTOMER_REQUIRED");
  const order = await api.get(ORDERS, required(body.orderId, "orderId", 128));
  const ownsOrder = text(account.userId).trim() !== "" && text(order.creatorId).trim() === text(account.userId).trim();
  if (order.customerPortalOrder !== true || !ownsOrder)
    throw new ClientError("Customer order required", 403, "CUSTOMER_ORDER_FORBIDDEN");
  return order;
}

async function customerPrivateChatAccess(api, actor, body) {
  const order = await customerAuthorizedOrder(api, actor, body);
  if (!text(order.acceptedBy).trim())
    throw new ClientError("This Customer order has no accepted driver", 403, "CUSTOMER_CHAT_NOT_ACCEPTED");
  const status = normalized(order.status).replaceAll("_", "");
  const readOnly = order.iceOrder === true || new Set(["completed", "complete", "cancelled", "canceled", "frozen", "archived", "deleted", "expired", "rejected"]).has(status);
  return { orderId: order.$id, allowed: true, readOnly };
}

function customerRideClosed(order) {
  return order.iceOrder === true || new Set(["completed", "complete", "cancelled", "canceled", "frozen", "archived", "deleted", "expired", "rejected"]).has(normalized(order.status).replaceAll("_", ""));
}

async function customerRideGps(api, actor, body) {
  const account = await canonicalActorAccount(api, actor);
  const order = await api.get(ORDERS, required(body.orderId, "orderId", 128));
  const phone = text(account.phone).trim();
  if (order.customerPortalOrder !== true || !phone || phone !== text(actor.phone).trim() ||
      phone !== text(order.acceptedBy).trim() || text(account.userId).trim() !== text(order.acceptedById).trim() ||
      !new Set(["driver", "admin", "superadmin", "monitor"]).has(normalizedRole(account.role)))
    throw new ClientError("Assigned driver required", 403, "ASSIGNED_DRIVER_REQUIRED");
  if (customerRideClosed(order)) throw new ClientError("Customer ride closed", 409, "CUSTOMER_RIDE_CLOSED");
  const lat = Number(body.lat), lng = Number(body.lng), fixAt = Number(body.fixAt), accuracy = Number(body.accuracy);
  const age = now() - fixAt;
  if (!customerTrackingCoordinate(lat, lng) || !Number.isSafeInteger(fixAt) || age < -30000 || age > 120000 ||
      !Number.isFinite(accuracy) || accuracy < 0 || accuracy > 500)
    throw new ClientError("Fresh real GPS required", 400, "RIDE_GPS_INVALID");
  const rows = await api.list(ACTIVE_LOCATIONS, [query("equal", "phone", [phone]), query("orderDesc", "lastUpdated"), query("limit", undefined, [1])]);
  const row = rows.documents?.[0];
  if (row && Number(row.lastUpdated) > fixAt) return { orderId: order.$id, published: false, newerFixExists: true };
  const data = { phone, role: text(account.role), lat, lng, bearing: Number.isFinite(Number(body.bearing)) ? Number(body.bearing) : 0,
    lastUpdated: fixAt, isTracking: normalized(order.status) === "in_progress" || order.distanceOver100m === true };
  if (row) await api.update(ACTIVE_LOCATIONS, row.$id, data);
  else {
    const id = stableId("customer-driver-gps", phone);
    try { await api.create(ACTIVE_LOCATIONS, id, data); }
    catch (error) {
      if (!(error instanceof AppwriteError) || error.status !== 409) throw error;
      // Another in-flight first fix won; the next 5s real fix updates it. Never
      // overwrite an unknown newer fix on a create conflict.
      return { orderId: order.$id, published: false, retry: true };
    }
  }
  return { orderId: order.$id, published: true, fixAt };
}

async function customerRideStage(api, order) {
  if (customerRideClosed(order)) return normalized(order.status) === "completed" ? "completed" : "closed";
  if (order.distanceOver100m === true) return "departed";
  if (!text(order.acceptedBy).trim()) return "searching";
  const id = "sys_" + hash(`${order.$id}|arrived`).slice(0, 28);
  const arrived = await api.maybeGet(CHATS, id);
  if (arrived && arrived.channelId === order.$id && normalized(arrived.type) === "driver_arrived" && arrived.senderId === "system") return "arrived";
  return "approaching";
}

async function customerRidePublicDriver(api, order) {
  const phone = text(order.acceptedBy).trim();
  if (!phone) return null;
  const profiles = await api.list(DRIVERS, [query("equal", "phone", [phone]), query("limit", undefined, [2])]);
  const profile = profiles.documents?.length === 1 && text(profiles.documents[0].phone).trim() === phone ? profiles.documents[0] : null;
  return { userId: text(order.acceptedById), name: text(profile?.name || order.acceptedByName),
    carNo: text(profile?.carNo || order.carNo), profileImageUrl: text(profile?.profileImageUrl), profilePicBase64: text(profile?.profilePicBase64) };
}

async function customerRideReceipt(api, actor, body) {
  const order = await customerAuthorizedOrder(api, actor, body);
  if (normalized(order.status) !== "completed") throw new ClientError("Ride not completed", 409, "CUSTOMER_RECEIPT_NOT_READY");
  // The settlement service creates SHA256(trip:exact-order-id). No display-ID
  // search, customer-supplied trip ID, or unrelated driver's fare can leak.
  const trip = await api.maybeGet(TRIPS, stableId("trip", order.$id));
  if (!trip) return { orderId: order.$id, ready: false, receipt: null };
  if (text(trip.driverPhone).trim() !== text(order.acceptedBy).trim() || text(trip.driverId).trim() !== text(order.acceptedById).trim())
    throw new ClientError("Receipt identity mismatch", 409, "CUSTOMER_RECEIPT_MISMATCH");
  const fields = ["driverName", "driverPhone", "driverId", "carNo", "startPoint", "endPoint", "distance", "cost", "date", "timestamp", "startTime", "endTime", "waitingFare", "distanceFare", "isDongOrder", "dongPrice", "visibleOrderId", "orderDisplayIdV2", "demandFare", "totalExtraChargesFare", "extraChargesMap", "extraChargesRemovedMap", "fareAuditJson", "startLat", "startLng", "endLat", "endLng", "routePath", "locations", "minusStops", "minusDemandFare", "serviceFee", "customServiceFee", "appCommission", "isAdminOrder", "adminOrderCommission", "domeFee", "isManualTrip", "settlementVersion", "orderIdSchemeVersion"];
  const receipt = { id: trip.$id };
  for (const field of fields) if (trip[field] !== undefined) receipt[field] = trip[field];
  return { orderId: order.$id, ready: true, receipt };
}

function customerProfileView(account) {
  return {userId:text(account.userId),name:text(account.name),phone:text(account.phone),profileImageUrl:text(account.profileImageUrl)};
}

async function customerProfileGet(api,actor) {
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer")throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED");
  return {profile:customerProfileView(account)};
}

async function customerWriteIdentity(api,actor,tx) {
  const canonical=await canonicalActorAccount(api,actor);
  const account=await api.get(CUSTOMERS,canonical.$id,tx);
  if(normalizedRole(account.role)!=="customer"||account.userId!==actor.userId||account.phone!==actor.phone)
    throw new ClientError("Account changed",401,"SESSION_STALE");
  const collection=text(actor.sessionCollection);
  if(![CUSTOMER_SESSIONS,SESSIONS].includes(collection)||!actor.sessionDocumentId)
    throw new ClientError("Session required",401,"SESSION_INVALID");
  const session=await api.get(collection,actor.sessionDocumentId,tx);
  if(session.revoked===true||Number(session.expiresAt)<=now()||session.accountDocumentId!==account.$id||
     session.userId!==account.userId||session.phone!==account.phone||normalizedRole(session.role)!=="customer"||
     (session.deviceIdHash&&hash(text(account.currentDeviceId))!==session.deviceIdHash)||Number(account.bannedUntil||0)>now())
    throw new ClientError("Session changed",401,"SESSION_STALE");
  return account;
}

async function customerPhoneMutex(api,phone,tx) {
  const id=stableId("customer-phone-mutex",phone);
  const old=await api.maybeGet(STRICT_ID_COUNTERS,id,tx);
  const data={counterName:"customer-phone-mutex",count:Number(old?.count||0)+1};
  if(old)await api.update(STRICT_ID_COUNTERS,id,data,tx);else await api.create(STRICT_ID_COUNTERS,id,data,tx);
}

async function customerProfileUpdate(api,actor,body) {
  const name=required(body.name,"name",80).trim();
  const phone=required(body.phone,"phone",20).trim();
  if(!/^09\d{7,9}$/.test(phone))throw new ClientError("Phone must start 09 and contain 9 to 11 digits",400,"PHONE_INVALID");
  const transaction=await api.createTransaction(),tx=required(transaction.$id,"transactionId",128);
  let committed=false;
  try {
    const account=await customerWriteIdentity(api,actor,tx),phoneChanged=phone!==account.phone;
    if(phoneChanged){
      await customerPhoneMutex(api,phone,tx);
      for(const collection of [CUSTOMERS,USERS]){
        const page=await api.list(collection,[query("equal","phone",[phone]),query("limit",undefined,[2])],false,tx);
        if((page.documents||[]).some(r=>text(r.phone)===phone&&(collection!==CUSTOMERS||r.$id!==account.$id)))
          throw new ClientError("Phone already registered",409,"PHONE_ALREADY_REGISTERED");
      }
      for(let offset=0;;offset+=100){
        if(offset>=10000)throw new ClientError("Too many orders; contact support before phone edit",409,"CUSTOMER_PHONE_HISTORY_LIMIT");
        const rides=await api.list(ORDERS,[query("equal","creatorId",[account.userId]),query("orderAsc","$id"),query("offset",undefined,[offset]),query("limit",undefined,[100])],false,tx);
        const rows=rides.documents||[];
        if(rows.some(r=>r.customerPortalOrder===true&&!customerRideClosed(r)))
          throw new ClientError("Complete or cancel the current ride before changing phone",409,"CUSTOMER_PHONE_ACTIVE_RIDE");
        if(rows.length<100)break;
      }
    }
    const data={name,phone,updatedAt:now()};
    if(body.photoFileId!==undefined){
      const fileId=required(body.photoFileId,"photoFileId",36);
      const prefix="cpf_"+text(account.userId).replace(/[^A-Za-z0-9]/g,"")+"_";
      if(!fileId.startsWith(prefix)||!/^[A-Za-z0-9_-]{1,36}$/.test(fileId))
        throw new ClientError("Invalid owned profile photo",400,"CUSTOMER_PROFILE_PHOTO_INVALID");
      data.profileImageUrl=`${text(api.endpoint).replace(/\/$/,"")}/storage/buckets/${encodeURIComponent(BUCKET_ID)}/files/${encodeURIComponent(fileId)}/view?project=${encodeURIComponent(api.project)}`;
    }
    await api.update(CUSTOMERS,account.$id,data,tx);
    const shadowId=text(account.legacyUserAccountId).trim();
    if(shadowId){
      const shadow=await api.maybeGet(USERS,shadowId,tx);
      if(shadow&&normalizedRole(shadow.role)==="customer"&&shadow.userId===account.userId&&shadow.phone===account.phone)
        await api.update(USERS,shadow.$id,{name,phone},tx);
    }
    if(phoneChanged){
      for(const collection of [CUSTOMER_SESSIONS,SESSIONS]){
        for(let offset=0;;offset+=100){
          if(offset>=10000)throw new ClientError("Too many sessions",409,"CUSTOMER_SESSION_LIMIT");
          const sessions=await api.list(collection,[query("equal","userId",[account.userId]),query("orderAsc","$id"),query("offset",undefined,[offset]),query("limit",undefined,[100])],false,tx);
          for(const session of sessions.documents||[]){
            if(collection===actor.sessionCollection&&session.$id===actor.sessionDocumentId)continue;
            await api.update(collection,session.$id,{revoked:true},tx);
          }
          if((sessions.documents||[]).length<100)break;
        }
      }
      // Keep the responding device's token valid until its immediate local logout.
      // Android then revokes it and signs in using the updated phone; CID/wallet stay unchanged.
      await api.update(actor.sessionCollection,actor.sessionDocumentId,{phone},tx);
    }
    await api.commit(tx);committed=true;
    return {profile:customerProfileView({...account,...data}),reloginRequired:phoneChanged};
  } finally {if(!committed){try{await api.rollback(tx);}catch{}}}
}

async function customerSearchingCancel(api,actor,body) {
  const id=required(body.orderId,"orderId",128),transaction=await api.createTransaction(),tx=required(transaction.$id,"transactionId",128);
  let committed=false;
  try {
    let account=await customerWriteIdentity(api,actor,tx),order=await api.get(ORDERS,id,tx);
    if(order.customerPortalOrder!==true||text(order.creatorId)!==text(account.userId)||text(order.createdBy).trim()!==text(account.phone).trim())
      throw new ClientError("Not your order",403,"CUSTOMER_ORDER_FORBIDDEN");
    if(normalized(order.status)==="cancelled")return {orderId:id,cancelled:true,duplicate:true};
    // Appwrite versions staged documents rather than all read documents. These
    // immutable no-op guards fence account/session/order changes without
    // overwriting balances, revocation, device binding or lifecycle state.
    await api.update(CUSTOMERS,account.$id,{userId:text(account.userId)},tx);
    await api.update(text(actor.sessionCollection),text(actor.sessionDocumentId),{userId:text(account.userId)},tx);
    await api.update(ORDERS,id,{customerPortalOrder:true},tx);
    account=await customerWriteIdentity(api,actor,tx);
    order=await api.get(ORDERS,id,tx);
    if(order.customerPortalOrder!==true||text(order.creatorId)!==text(account.userId)||text(order.createdBy).trim()!==text(account.phone).trim())
      throw new ClientError("Not your order",403,"CUSTOMER_ORDER_FORBIDDEN");
    if(normalized(order.status)==="cancelled")return {orderId:id,cancelled:true,duplicate:true};
    const status=normalized(order.status),driverId=text(order.acceptedById).trim(),driverPhone=text(order.acceptedBy).trim();
    if(order.iceOrder===true||order.distanceOver100m===true||!["pending","available","new","accepted","assigned"].includes(status))
      throw new ClientError("Cancellation is unavailable after arrival or departure",409,"CUSTOMER_CANCEL_STATE_INVALID");
    // Normal Driver arrival first starts this RideOrder (in_progress). The
    // staged order guard fences that lifecycle change; chat reads detect
    // already-arrived rides, including durable legacy arrival notices.
    const arrivalId="sys_"+hash(`${id}|arrived`).slice(0,28);
    const arrived=await api.maybeGet(CHATS,arrivalId,tx);
    if((arrived&&arrived.channelId===id&&normalized(arrived.type)==="driver_arrived"&&arrived.senderId==="system")||
       await cancellationDriverArrivedProof(api,id,tx))
      throw new ClientError("Driver has already arrived",409,"CUSTOMER_CANCEL_ALREADY_ARRIVED");
    const claim=await api.maybeGet(DISPATCH_CLAIMS,sd1ClaimId(id),tx);
    const searching=["pending","available","new"].includes(status)&&!driverId&&!driverPhone;
    if(searching){
      if(order.dispatchHasClaim===true||claim)
        throw new ClientError("Acceptance is being finalized; retry after Driver is confirmed",409,"CUSTOMER_CANCEL_ACCEPTANCE_PENDING");
      await api.update(ORDERS,id,{status:"cancelled",iceOrder:false},tx);
      await api.commit(tx);committed=true;
      return {orderId:id,cancelled:true};
    }
    if(!["accepted","assigned"].includes(status)||!driverId||!driverPhone)
      throw new ClientError("Acceptance is being finalized; retry after Driver is confirmed",409,"CUSTOMER_CANCEL_ACCEPTANCE_PENDING");
    if(body.allowDriverCompensation!==true)
      throw new ClientError("Confirm the 2000 Ks Driver cancellation compensation",409,"CUSTOMER_CANCEL_FEE_CONFIRMATION_REQUIRED");
    if(text(body.expectedDriverId).trim()!==driverId)
      throw new ClientError("Assigned Driver changed; confirm cancellation again",409,"CUSTOMER_CANCEL_DRIVER_CHANGED");
    // Resolved-dispatch cleanup deletes a published claim after canonical
    // acceptance, while dispatchHasClaim remains true on RideOrder. Accepted
    // identity remains authoritative; any surviving claim must still match.
    if(claim&&(claim.published!==true||text(claim.winnerUserId).trim()!==driverId||text(claim.winnerPhone).trim()!==driverPhone||text(claim.orderId)!==id))
      throw new ClientError("Acceptance is being finalized; retry after Driver is confirmed",409,"CUSTOMER_CANCEL_ACCEPTANCE_PENDING");
    const drivers=await api.list(USERS,[query("equal","userId",[driverId]),query("limit",undefined,[2])],false,tx);
    const phones=await api.list(USERS,[query("equal","phone",[driverPhone]),query("limit",undefined,[2])],false,tx);
    if((drivers.documents||[]).length!==1||(phones.documents||[]).length!==1||drivers.documents[0].$id!==phones.documents[0].$id)
      throw new ClientError("Assigned Driver identity is missing or ambiguous",409,"CUSTOMER_CANCEL_DRIVER_INVALID");
    await api.update(USERS,drivers.documents[0].$id,{userId:driverId},tx);
    const driver=await api.get(USERS,drivers.documents[0].$id,tx);
    if(text(driver.userId).trim()!==driverId||text(driver.phone).trim()!==driverPhone||driverId===text(account.userId).trim()||
       !["driver","admin","monitor","superadmin"].includes(normalizedRole(driver.role)))
      throw new ClientError("Assigned Driver identity changed",409,"CUSTOMER_CANCEL_DRIVER_INVALID");
    const before=customerWalletValue(account),fee=2000;
    if(before<fee)throw new ClientError("Customer Wallet needs 2000 Ks to cancel this accepted ride",409,"CUSTOMER_CANCEL_INSUFFICIENT_WALLET");
    const after=before-fee,driverAfter=integer(Number(driver.balance??0)+fee,"Driver Wallet balance",0);
    // Validate the existing Driver wallet before adding; never mask a negative
    // or malformed balance with the compensation credit.
    integer(Number(driver.balance??0),"Driver Wallet balance",0);
    const timestamp=now(),ledgerTimestamp=integer(Math.floor(timestamp/1000),"ledger timestamp",0,2147483647);
    const display=text(order.orderDisplayIdV2)||text(order.visibleOrderId)||id;
    await api.update(CUSTOMERS,account.$id,{walletBalance:after,updatedAt:timestamp},tx);
    await api.update(USERS,driver.$id,{balance:driverAfter,connectedOrderId:text(driver.connectedOrderId).trim()===id?"":text(driver.connectedOrderId).trim()},tx);
    await api.create(CUSTOMER_WALLET_LEDGER,stableId("customer-cancel-debit",id),
      {userId:text(account.userId),amount:-fee,type:"CANCEL_FEE_DEDUCT",referenceId:id,balanceAfter:after,timestamp:ledgerTimestamp,description:`Cancellation ${display}: Driver compensation 2000 Ks`},tx);
    await api.create(WALLET_HISTORY,stableId("customer-cancel-driver-credit",id),
      {userId:driverId,amount:fee,type:"cancel_fee_credit",timestamp,description:`Customer cancellation ${display}: Driver compensation 2000 Ks`},tx);
    await api.update(ORDERS,id,{status:"cancelled",iceOrder:false},tx);
    await api.commit(tx);committed=true;
    return {orderId:id,cancelled:true,feeCredited:true,creditedUserId:driverId,compensationKs:fee,walletBalance:after,customerTripBalance:after};
  } finally {if(!committed){try{await api.rollback(tx);}catch{}}}
}

// MINGALAR_CUSTOMER_AUTHORIZED_HOME_SEARCH_V1
async function customerHomeOrders(api,actor,body) {
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer")throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED");
  const page=await api.list(ORDERS,[query("equal","creatorId",[account.userId]),query("orderDesc","timestamp"),query("limit",undefined,[30])]);
  const rows=(page.documents||[]).filter(r=>r.customerPortalOrder===true&&text(r.creatorId)===text(account.userId));
  // Fetch the tracked order even if more recent completed bookings filled the page.
  let removedOrderId="";
  if(body.orderId){
    const id=required(body.orderId,"orderId",128);
    const exact=await api.maybeGet(ORDERS,id);
    if(!exact || exact.customerPortalOrder!==true || text(exact.creatorId)!==text(account.userId))removedOrderId=id;
    else if(!rows.some(r=>r.$id===exact.$id))rows.push(exact);
  }
  const fields=["customerName","customerPhone","pickupAddress","dropoffAddress","mapLink","pickupMapLink","dropoffMapLink","pickupLat","pickupLng","dropoffLat","dropoffLng","status","acceptedBy","acceptedById","acceptedByName","createdBy","creatorId","cost","timestamp","visibleOrderId","orderDisplayIdV2","orderIdSchemeVersion","isDongOrder","dongPrice","adminOrderCommission","distanceOver100m","customerPortalOrder","carNo","customerNote","paymentMethod","dispatchRevision","dispatchType","iceOrder"];
  const items=rows.map(r=>{const out={id:r.$id};for(const key of fields)if(r[key]!==undefined)out[key]=r[key];return out;});
  return {items,removedOrderId};
}

async function customerOrdersPage(api,actor,body) {
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer")throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED");
  const view=text(body.view||"CURRENT").toUpperCase();
  if(!["CURRENT","HISTORY"].includes(view))throw new ClientError("Invalid view",400,"CUSTOMER_ORDER_VIEW_INVALID");
  const offset=integer(Number(body.offset||0),"offset",0,1000000),limit=30;
  let rows,scanAll=body.scanAll===true;
  const queries=[query("orderDesc","$createdAt"),query("offset",undefined,[offset]),query("limit",undefined,[limit])];
  if(!scanAll){
    try{rows=await api.list(ORDERS,[query("equal","creatorId",[account.userId]),...queries]);}
    catch(e){if(!(e instanceof AppwriteError)||e.status!==400)throw e;scanAll=true;}
  }
  if(scanAll)rows=await api.list(ORDERS,queries);
  const page=rows.documents||[];
  const fields=["customerName","customerPhone","pickupAddress","dropoffAddress","mapLink","pickupMapLink","dropoffMapLink","pickupLat","pickupLng","status","acceptedBy","acceptedById","acceptedByName","createdBy","creatorId","cost","timestamp","visibleOrderId","orderDisplayIdV2","orderIdSchemeVersion","isDongOrder","dongPrice","adminOrderCommission","distanceOver100m","customerPortalOrder","carNo","customerNote","paymentMethod","dispatchRevision","dispatchType","iceOrder"];
  const items=page.filter(r=>r.customerPortalOrder===true&&text(r.creatorId)===text(account.userId))
    .filter(r=>view==="HISTORY"?normalized(r.status)==="completed":!customerRideClosed(r))
    .map(r=>{const out={id:r.$id};for(const key of fields)if(r[key]!==undefined)out[key]=r[key];return out;});
  return {items,nextOffset:offset+page.length,hasMore:page.length===limit,scanAll};
}

async function customerRideSos(api, actor, body) {
  const order = await customerAuthorizedOrder(api, actor, body);
  if (customerRideClosed(order) || order.distanceOver100m !== true)
    throw new ClientError("SOS requires an active departed ride", 409, "CUSTOMER_SOS_STATE_INVALID");
  const account = await canonicalActorAccount(api, actor);
  const key = required(body.operationKey, "operationKey", 128);
  const id = stableId("customer-sos", `${account.userId}:${order.$id}:${key}`);
  const existing = await api.maybeGet(CHATS, id);
  if (existing) return { orderId: order.$id, sent: true, duplicate: true };
  const rows = await api.list(ACTIVE_LOCATIONS, [query("equal", "phone", [text(order.acceptedBy)]), query("orderDesc", "lastUpdated"), query("limit", undefined, [1])]);
  const gps = rows.documents?.[0];
  const fresh = gps && text(gps.phone).trim() === text(order.acceptedBy).trim() && customerTrackingCoordinate(gps.lat, gps.lng) && now() - Number(gps.lastUpdated) >= 0 && now() - Number(gps.lastUpdated) <= 180000;
  const location = fresh ? `Driver live location (GPS fix ${gps.lastUpdated}): https://maps.google.com/?q=${gps.lat},${gps.lng}` : "Driver live location unavailable";
  const content = `SOS — အရေးပေါ် အကူအညီလိုအပ်ပါသည်\nOrder ${text(order.orderDisplayIdV2 || order.visibleOrderId)}\nOrder ID: ${order.$id}\nDriver ID: ${text(order.acceptedById)}\n${location}`;
  const data = { customId: id, chatCategory: "support_chats", channelId: text(account.phone), senderId: text(account.userId),
    senderName: text(account.name || account.driverName || account.userId), senderPhone: text(account.phone), senderRole: "Customer",
    text: content, message: content, imageBase64: "", audioBase64: "", timestamp: now(), type: "text", isRead: false };
  try { await api.create(CHATS, id, data); }
  catch (error) { if (!(error instanceof AppwriteError) || error.status !== 409) throw error; }
  return { orderId: order.$id, sent: true, duplicate: false };
}

async function customerDriverTracking(api, actor, body) {
  const order = await customerAuthorizedOrder(api, actor, body);
  const status = normalized(order.status).replaceAll("_", "");
  const terminal = new Set(["completed", "complete", "cancelled", "canceled", "frozen", "archived", "deleted", "expired", "rejected"]);
  const phone = text(order.acceptedBy).trim();
  // RideOrder does not persist pickupLat/pickupLng on this production schema.
  // Resolve the exact CustomerOrder projection only after authorizing its RideOrder.
  let pickup = customerTrackingCoordinate(order.pickupLat, order.pickupLng)
    ? { lat: order.pickupLat, lng: order.pickupLng } : null;
  if (!pickup) {
    const projection = await api.maybeGet(CUSTOMER_ORDERS, order.$id);
    if (projection && text(projection.rideOrderId).trim() === text(order.$id).trim() &&
        customerTrackingCoordinate(projection.pickupLat, projection.pickupLng))
      pickup = { lat: projection.pickupLat, lng: projection.pickupLng };
  }
  const result = { orderId: order.$id, status: text(order.status), pickup, driver: null, route: null, driverLocationState: "not_accepted",
    rideStage: await customerRideStage(api, order), driverInfo: body.includeDriverInfo === false ? null : await customerRidePublicDriver(api, order) };
  if (!phone || terminal.has(status) || order.iceOrder === true) {
    if (terminal.has(status) || order.iceOrder === true) result.driverLocationState = "closed";
    return result;
  }
  const locations = await api.list(ACTIVE_LOCATIONS, [
    query("equal", "phone", [phone]), query("orderDesc", "lastUpdated"), query("limit", undefined, [1])
  ]);
  const location = locations.documents?.[0];
  const age = now() - Number(location?.lastUpdated);
  if (!location) { result.driverLocationState = "missing"; return result; }
  if (text(location.phone).trim() !== phone || !Number.isFinite(age) || age < 0 ||
      !customerTrackingCoordinate(location.lat, location.lng)) {
    result.driverLocationState = "invalid"; return result;
  }
  if (age > 180000) { result.driverLocationState = "stale"; return result; }
  result.driverLocationState = "fresh";
  result.driver = { phone, lat: location.lat, lng: location.lng,
    bearing: Number(location.bearing) || 0, lastUpdated: Number(location.lastUpdated) };
  const inTrip = result.rideStage === "departed";
  if (body.includeRoute !== false && !inTrip && pickup)
    result.route = await customerPickupRoadRoute(api,{ ...order, pickupLat: pickup.lat, pickupLng: pickup.lng }, result.driver);
  return result;
}

async function createOrderAuthoritativelyRideProjection(api, actor, body) {
  const orderDocumentId = required(body.orderDocumentId, "orderDocumentId", 128);
  const operationKey = required(body.operationKey, "operationKey", 256);
  const supplied =
    body.orderData && typeof body.orderData === "object" && !Array.isArray(body.orderData)
      ? body.orderData
      : {};

  // CALLMETAXI_WALLET_CREATE_ACCEPT_ONLY_V1
  // A retry of an already-created order may recover even if the wallet changed;
  // a genuinely new App/Distance order requires a fresh >= 2,000 Ks balance.
  const existingBeforeCreateGate = await api.maybeGet(ORDERS, orderDocumentId);
  const actorAccount = await orderActionActorAccount(api, actor);
  const customerPortalOrder = normalizedRole(actorAccount?.role) === "customer";
  if (!existingBeforeCreateGate) {
    if (customerPortalOrder) customerWalletStatusForAccount(actorAccount);
    else await requireOrderActionWallet(api, actor);
  }

  // Customer retries recover only their authoritative original order, even after quote expiry.
  if (existingBeforeCreateGate && customerPortalOrder) {
    if (existingBeforeCreateGate.customerPortalOrder !== true || text(existingBeforeCreateGate.creatorId) !== text(actor.userId) || existingBeforeCreateGate.isManualTrip === true)
      throw new ClientError("Order document conflict",409,"ORDER_DOCUMENT_CONFLICT");
    return {orderId:orderDocumentId,displayId:text(existingBeforeCreateGate.orderDisplayIdV2||existingBeforeCreateGate.visibleOrderId),status:normalized(existingBeforeCreateGate.status),recovered:true};
  }
  let customerPricing = null, customerFare = null, customerPoints = null;
  if (customerPortalOrder) {
    await customerWriteIdentity(api,actor);
    customerPoints = customerQuotePoints({orderDocumentId,dispatchType:supplied.dispatchType ?? "GLOBAL",pickupLat:supplied.pickupLat,pickupLng:supplied.pickupLng,dropoffLat:supplied.dropoffLat,dropoffLng:supplied.dropoffLng,requestedVehicleClass:supplied.requestedVehicleClass});
    customerPricing = await customerTariff(api);
    const snapshot = verifyCustomerQuote(body.quoteToken,actor,customerPoints,customerPricing.tariff);
    if (customerPoints.dropoffLat !== undefined) customerFare = snapshot;
  }
  const isDongOrder = customerPortalOrder ? !!customerFare : supplied.isDongOrder === true;
  const dispatchRevision=customerPortalOrder || Number(supplied.dispatchRevision||0)===1 ? 1 : 0;
  const dispatchType=customerPortalOrder ? "DISTANCE" : dispatchRevision===1 ? required(supplied.dispatchType||"GLOBAL","dispatchType",16).toUpperCase() : "LEGACY";
  if(dispatchRevision===1 && !new Set(["GLOBAL","DISTANCE"]).has(dispatchType))
    throw new ClientError("dispatchType is invalid",400,"DISPATCH_TYPE_INVALID");
  if(dispatchType==="DISTANCE"){
    const lat=customerPortalOrder ? customerPoints.pickupLat : Number(supplied.dispatchCenterLat),lng=customerPortalOrder ? customerPoints.pickupLng : Number(supplied.dispatchCenterLng);
    if(!Number.isFinite(lat)||!Number.isFinite(lng)||lat < -90||lat > 90||lng < -180||lng > 180)
      throw new ClientError("Distance center is invalid",400,"DISPATCH_CENTER_INVALID");
  }
  const allocation = await allocateOrderId(api, actor, {
    source: customerPortalOrder ? "customer" : (dispatchType === "DISTANCE" ? "distance" : "app"),
    mode: isDongOrder ? "dong" : "meter",
    dispatchType,
    operationKey
  });
  const displayId = required(allocation?.displayId, "displayId", 64);
  const reservationId = required(allocation?.reservationId, "reservationId", 128);

  const existing = existingBeforeCreateGate;
  if (existing) {
    if (!lifecycleCreatorAllowed(actor, existing) || existing?.isManualTrip === true) {
      throw new ClientError("Order document conflict", 409, "ORDER_DOCUMENT_CONFLICT");
    }
    await bindOrderId(api, actor, { reservationId, orderDocumentId });
    return {
      orderId: orderDocumentId,
      displayId: text(existing?.orderDisplayIdV2) || text(existing?.visibleOrderId) || displayId,
      status: normalized(existing?.status),
      recovered: true
    };
  }

  const isStaff = lifecycleStaffActor(actor);
  const creatorName =
    text(actorAccount?.name).trim() ||
    text(actor?.name).trim() ||
    text(actor?.userId).trim() ||
    "Driver";
  const rawTimestamp = Number(supplied.timestamp || now());
  const scheduled = supplied.isScheduled === true;

  const data = {
    customId: orderDocumentId,
    customerPhone: customerPortalOrder ? text(actorAccount?.phone) : text(supplied.customerPhone),
    customerName: customerPortalOrder ? "" : text(supplied.customerName),
    pickupAddress: text(supplied.pickupAddress),
    dropoffAddress: text(supplied.dropoffAddress),
    mapLink: text(supplied.mapLink),
    // CALLMETAXI_G2B_HIDDEN_RIDEORDER_LINKS_V1
    pickupMapLink: customerPortalOrder ? customerCoordinateLink(customerPoints.pickupLat,customerPoints.pickupLng) : text(supplied.pickupMapLink).slice(0, 1000),
    dropoffMapLink: customerPortalOrder && customerFare ? customerCoordinateLink(customerPoints.dropoffLat,customerPoints.dropoffLng) : text(supplied.dropoffMapLink).slice(0, 1000),
    pickupLat:customerPoints?.pickupLat||0,pickupLng:customerPoints?.pickupLng||0,dropoffLat:customerPoints?.dropoffLat||0,dropoffLng:customerPoints?.dropoffLng||0,
    audioBase64: text(supplied.audioBase64),
    status: f5e1cInitialOrderStatus(supplied.status),
    createdBy: text(actor?.phone),
    creatorId: text(actor?.userId),
    creatorName,
    acceptedBy: "",
    acceptedByName: "",
    acceptedById: "",
    carNo: "",
    iceOrder: false,
    timestamp: Number.isFinite(rawTimestamp) && rawTimestamp > 0 ? Math.trunc(rawTimestamp) : now(),
    visibleOrderId: displayId,
    isManualTrip: false,
    isDongOrder,
    dongPrice: customerPortalOrder ? (customerFare?.baseFareKs || 0) : isDongOrder ? f5e1cNonnegativeInt(supplied.dongPrice, "dongPrice") : 0,
    distanceOver100m: false,
    appCommission: customerPortalOrder ? integer(customerPricing.settings.appCommission ?? 0,"appCommission") : f5e1cNonnegativeInt(supplied.appCommission, "appCommission"),
    adminOrderCommission: customerPortalOrder ? customerPricing.tariff.adminCommissionKs : isStaff
      ? f5e1cNonnegativeInt(supplied.adminOrderCommission, "adminOrderCommission")
      : 0,
    serviceFee: isStaff || customerPortalOrder ? 0 : f5e1cNonnegativeInt(supplied.serviceFee, "serviceFee"),
    customServiceFee: isStaff || customerPortalOrder ? 0 : f5e1cNonnegativeInt(supplied.customServiceFee, "customServiceFee"),
    domeFee: customerPortalOrder ? 0 : f5e1cNonnegativeInt(supplied.domeFee, "domeFee"),
    isAdminOrder: customerPortalOrder ? false : isStaff,
    excludedDriverIds: f5e1cExcluded(supplied.excludedDriverIds),
    isLocked: false,
    isScheduled: scheduled,
    scheduledAt: scheduled ? f5e1cTimestampMs(supplied.scheduledAt, "scheduledAt") : 0,
    alertRevision: Math.max(1, f5e1cNonnegativeInt(supplied.alertRevision || 1, "alertRevision")),
    // MINGALARPAR_ORDER_ALERT_SERVER_CLOCK_V1: the 120 s alert window starts on the server clock,
    // not on the creator's phone clock (receivers with a different clock dropped the push).
    alertRequestedAt: now(),
    alertExpiresAt: now() + 120000,
    scheduledReminderSentAt: f5e1cTimestampMs(supplied.scheduledReminderSentAt, "scheduledReminderSentAt"),
    dispatchRevision,
    dispatchType,
    dispatchCenterLat: dispatchType==="DISTANCE" ? (customerPortalOrder ? customerPoints.pickupLat : Number(supplied.dispatchCenterLat)) : 0,
    dispatchCenterLng: dispatchType==="DISTANCE" ? (customerPortalOrder ? customerPoints.pickupLng : Number(supplied.dispatchCenterLng)) : 0,
    dispatchCenterName:text(customerPortalOrder ? supplied.pickupAddress : supplied.dispatchCenterName).slice(0,255),
    dispatchCenterSource:customerPortalOrder ? "CUSTOMER_PICKUP" : text(supplied.dispatchCenterSource).slice(0,32),
    dispatchCenterRef:customerPortalOrder ? customerCoordinateLink(customerPoints.pickupLat,customerPoints.pickupLng) : text(supplied.dispatchCenterRef).slice(0,1000),
    dispatchStartedAt:customerPortalOrder ? now() : dispatchRevision===1 ? f5e1cTimestampMs(supplied.dispatchStartedAt||rawTimestamp,"dispatchStartedAt") : 0,
    dispatchWave:customerPortalOrder ? "D1" : "",
    dispatchHasClaim:false,
    customerPortalOrder,
    paymentMethod:customerPortalOrder ? (text(supplied.paymentMethod||"CASH").toUpperCase()==="WALLET" ? "WALLET" : "CASH") : "CASH",
    customerNote:customerPortalOrder ? text(supplied.customerNote).trim().slice(0,1000) : "",
    requestedVehicleClass:customerPortalOrder ? normalizeCustomerRequestedVehicleClass(supplied.requestedVehicleClass) : "OTHERS",
    dispatchClaimRevealAt:0,
    audioDurationMs:dispatchRevision===1 ? integer(Number(supplied.audioDurationMs||0),"audioDurationMs",0,120000) : 0,
    orderDisplayIdV2: displayId,
    orderIdSchemeVersion: 2
  };

  try {
    if (customerPortalOrder) {
      const tx = await api.createTransaction();
      try {
        customerWalletStatusForAccount(await customerWriteIdentity(api,actor,tx.$id));
        const latest = await customerTariff(api,now(),tx.$id);
        verifyCustomerQuote(body.quoteToken,actor,customerPoints,latest.tariff);
        data.appCommission = integer(latest.settings.appCommission ?? 0,"appCommission");
        await api.create(ORDERS,orderDocumentId,data,tx.$id);
        await api.commit(tx.$id);
      } catch (error) { try { await api.rollback(tx.$id); } catch {} throw error; }
    } else await api.create(ORDERS, orderDocumentId, data);
  } catch (exception) {
    if (!(exception instanceof AppwriteError && exception.status === 409)) throw exception;
    const raced = await api.get(ORDERS, orderDocumentId);
    if (!lifecycleCreatorAllowed(actor, raced) || raced?.isManualTrip === true) {
      throw new ClientError("Order document conflict", 409, "ORDER_DOCUMENT_CONFLICT");
    }
  }

  await bindOrderId(api, actor, { reservationId, orderDocumentId });
  const finalOrder = await api.get(ORDERS, orderDocumentId);
  return {
    orderId: orderDocumentId,
    displayId: text(finalOrder?.orderDisplayIdV2) || text(finalOrder?.visibleOrderId) || displayId,
    status: normalized(finalOrder?.status),
    recovered: false
  };
}

async function createOrderAuthoritatively(api, actor, body) {
  if (normalizedRole(actor?.role) !== "customer") return createOperatorOrderAuthoritatively(api,actor,body);
  const result = await createOrderAuthoritativelyRideProjection(api, actor, body);
  let projectionBody = body;
  if (normalizedRole(actor?.role) === "customer") {
    const booked = await api.get(ORDERS, body.orderDocumentId);
    const point = customerCoordinateFromLink(booked.pickupMapLink);
    projectionBody = { ...body, orderData: { ...body.orderData,
      pickupLat: point?.lat ?? body.orderData?.pickupLat, pickupLng: point?.lng ?? body.orderData?.pickupLng,
      pickupMapLink: booked.pickupMapLink, mapLink: booked.mapLink, dropoffMapLink: booked.dropoffMapLink,
      dispatchType: booked.dispatchType, dispatchCenterLat: booked.dispatchCenterLat,
      dispatchCenterLng: booked.dispatchCenterLng, paymentMethod: booked.paymentMethod,
      customerNote: booked.customerNote, requestedVehicleClass: booked.requestedVehicleClass,
      audioBase64: booked.audioBase64, timestamp: booked.timestamp } };
  }
  const customerOrderId = await upsertCustomerOrderProjection(api, actor, projectionBody, result);
  return customerOrderId
    ? { ...result, customerOrderId, customerOrderCollection: CUSTOMER_ORDERS }
    : result;
}

function strictIdentifierNumber(raw, kind) {
  const value = text(raw).trim();
  if (kind === "customer") {
    const match = value.match(/^CID-(\d{3})$/);
    if (!match) return 0;
    const n = Number(match[1]);
    return Number.isInteger(n) && n >= 1 && n <= STRICT_CUSTOMER_MAX ? n : 0;
  }
  if (!/^\d{1,4}$/.test(value)) return 0;
  const n = Number(value);
  return Number.isInteger(n) && n >= 1 && n <= STRICT_NUMERIC_MAX ? n : 0;
}

function strictFormatIdentifier(n, kind) {
  return kind === "customer" ? `CID-${String(n).padStart(3, "0")}` : String(n).padStart(4, "0");
}

function strictReservationId(n, kind) {
  return kind === "customer" ? `cid_${String(n).padStart(3, "0")}` : `uid_${String(n).padStart(4, "0")}`;
}

function strictLeaseName(kind) { return kind === "customer" ? "customerIdLeaseV1" : "strictUserIdLeaseV1"; }

function strictLeaseFresh(document) {
  const created = Date.parse(text(document?.$createdAt));
  return Number.isFinite(created) && Date.now() - created >= 0 && Date.now() - created < STRICT_ID_LEASE_MS;
}

async function strictDeleteReservation(api, documentId) {
  try {
    await api.request("DELETE", `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(STRICT_ID_COUNTERS)}/documents/${encodeURIComponent(documentId)}`);
  } catch (exception) {
    if (!(exception instanceof AppwriteError) || exception.status !== 404) throw exception;
  }
}

async function strictUsedIdentifierNumbers(api, kind) {
  const used = new Set();
  let offset = 0;
  const pageSize = 100;
  for (let pageIndex = 0; pageIndex < 200; pageIndex += 1) {
    const page = await api.list(kind === "customer" ? CUSTOMERS : USERS, [query("limit", undefined, [pageSize]), query("offset", undefined, [offset])]);
    for (const document of page.documents || []) {
      const n = strictIdentifierNumber(document.userId, kind);
      if (n > 0) used.add(n);
    }
    const count = (page.documents || []).length;
    if (count < pageSize) return used;
    offset += count;
  }
  throw new ClientError("User ID scan limit exceeded", 409, "USER_ID_SCAN_LIMIT");
}

async function strictFirstAvailableIdentifier(api, kind, reserve) {
  const maximum = kind === "customer" ? STRICT_CUSTOMER_MAX : STRICT_NUMERIC_MAX;
  const used = await strictUsedIdentifierNumbers(api, kind);
  for (let candidate = 1; candidate <= maximum; candidate += 1) {
    if (used.has(candidate)) continue;
    const reservationId = strictReservationId(candidate, kind);
    const existing = await api.maybeGet(STRICT_ID_COUNTERS, reservationId);
    if (existing && strictLeaseFresh(existing)) continue;
    if (!reserve) return { userId: strictFormatIdentifier(candidate, kind), number: candidate, namespace: kind };
    if (existing) await strictDeleteReservation(api, reservationId);
    try {
      await api.create(STRICT_ID_COUNTERS, reservationId, {counterName: strictLeaseName(kind), count: candidate});
      return {userId: strictFormatIdentifier(candidate, kind), number: candidate, namespace: kind, reservationId};
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) continue;
      throw exception;
    }
  }
  throw new ClientError(kind === "customer" ? "Customer ID CID-001..CID-999 exhausted" : "User ID 0001..9999 exhausted", 409, kind === "customer" ? "CUSTOMER_ID_EXHAUSTED" : "USER_ID_EXHAUSTED");
}

function customerCompatibleApi(api) {
  const customerIds=new Set();
  const view=d=>{if(d&&normalizedRole(d.role)==="customer"){customerIds.add(d.$id);return {...d,walletBalance:customerWalletValue(d)};}return d;};
  const data=(collection,d,id)=>{
    if(collection!==CUSTOMERS||!d)return d;
    if(!Object.hasOwn(d,"walletBalance")&&!customerIds.has(id)&&normalizedRole(d.role)!=="customer")return d;
    const copy={...d};
    if(Object.hasOwn(copy,"walletBalance")){copy.customerTripBalance=copy.walletBalance;delete copy.walletBalance;}
    for(const k of ["customerId","legacyUserAccountId","updatedAt","createdAt"])delete copy[k];
    return copy;
  };
  return new Proxy(api,{get(target,key){const fn=target[key];if(typeof fn!=="function")return fn;
    if(!["get","maybeGet","create","update","list","stage"].includes(key))return fn.bind(target);
    return async(...args)=>{
      if(["create","update"].includes(key))args[2]=data(args[0],args[2],args[1]);
      if(key==="stage")args[1]=args[1].map(op=>({...op,data:data(op.collectionId,op.data,op.documentId)}));
      const result=await fn.apply(target,args);
      if(["get","maybeGet","create","update"].includes(key)&&args[0]===CUSTOMERS)return view(result);
      if(key==="list"&&args[0]===CUSTOMERS)return {...result,documents:(result.documents||[]).map(view)};
      return result;
    };
  }});
}

const customerRouteCache=new Map();
const customerRouteInflight=new Map();

function requireCustomerAdmin(actor){ hasRole(actor,["superadmin","admin"]); }

async function customerAdminList(api,actor,body){
  requireCustomerManager(actor);
  const search=text(body?.search).trim().toLowerCase();
  const limit=Math.max(1,Math.min(100,integer(Number(body?.limit||100),"limit",1,100)));
  const offset=Math.max(0,integer(Number(body?.offset||0),"offset",0,1000000));
  const page=await api.list(CUSTOMERS,[query("equal","role",["Customer"]),query("limit",undefined,[limit]),query("offset",undefined,[offset])]);
  const items=(page.documents||[]).map(d=>({
    documentId:text(d.$id),userId:text(d.userId),name:text(d.name),phone:text(d.phone),
    walletBalance:customerWalletValue(d),bannedUntil:Number(d.bannedUntil||0)
  })).filter(x=>!search||[x.userId,x.name,x.phone].some(v=>text(v).toLowerCase().includes(search)));
  return {items,total:Number(page.total||items.length),limit,offset};
}
function multiStopDistanceMeters(lat1, lng1, lat2, lng2) {
  const rad = Math.PI / 180;
  const p1 = lat1 * rad, p2 = lat2 * rad;
  const dp = (lat2 - lat1) * rad, dl = (lng2 - lng1) * rad;
  const a = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  return 6371000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
}

async function publishCustomerAcceptanceGps(api, actor, order, location, body = {}) {
  if (order.customerPortalOrder !== true || !location || location.source === "CLIENT_FALLBACK") return;
  await customerRideGps(api, actor, { orderId: order.$id, lat: location.lat, lng: location.lng,
    fixAt: location.capturedAt, accuracy: body.acceptanceAccuracy === undefined ? 500 : body.acceptanceAccuracy,
    bearing: body.acceptanceBearing || 0 });
}

async function issueOperatorSession(api, body) {
  const phone = required(body.phone, "phone", 32);
  const passcodeProof = required(body.passcodeProof, "passcodeProof", 256);
  const deviceId = required(body.deviceId, "deviceId", 512);
  const account = await exactlyOne(api, USERS, "phone", phone);
  if (text(account.passcode) !== passcodeProof) throw new ClientError("Login proof is invalid", 401, "AUTH_FAILED");
  // CALLMETAXI_SESSION_STALE_DEVICE_SELF_HEAL_V1
  // Only a live, unrevoked, unexpired session owned by the authoritative
  // old device may block. A stale currentDeviceId is rebound after auth proof.
  const currentDeviceId = text(account.currentDeviceId).trim();
  let bindCurrentDevice = !currentDeviceId;
  if (currentDeviceId && currentDeviceId !== deviceId) {
    const activeSessionPage = await api.list(SESSIONS, [
      query("equal", "accountDocumentId", [account.$id]),
      query("equal", "revoked", [false]),
      query("limit", undefined, [500])
    ], true);
    const activeSessions = activeSessionPage.documents || [];
    if (Number(activeSessionPage.total || activeSessions.length) > activeSessions.length) {
      throw new ClientError("Session state is too large to verify safely", 409, "SESSION_STATE_AMBIGUOUS");
    }
    const authoritativeDeviceHash = hash(currentDeviceId);
    const currentDeviceStillActive = activeSessions.some((session) =>
      session.revoked !== true &&
      Number(session.expiresAt || 0) > now() &&
      text(session.deviceIdHash).trim() === authoritativeDeviceHash
    );
    if (currentDeviceStillActive) {
      throw new ClientError("This account is active on another device", 409, "DEVICE_MISMATCH");
    }
    bindCurrentDevice = true;
  }
  if (Number(account.bannedUntil || 0) > now()) throw new ClientError("Account is temporarily suspended", 403, "ACCOUNT_BANNED");

  const token = randomToken();
  const tokenHash = hash(token);
  const issuedAt = now();
  const expiresAt = issuedAt + SESSION_TTL_MS;
  const documentId = stableId("session", tokenHash);
    const sessionData = {
    tokenHash,
    accountDocumentId: account.$id,
    userId: text(account.userId),
    phone: text(account.phone),
    role: text(account.role),
    deviceIdHash: hash(deviceId),
    issuedAt,
    expiresAt,
    revoked: false
  };
  const sessionOperations = [];
  if (bindCurrentDevice) {
    sessionOperations.push({
      action: "update",
      databaseId: DATABASE_ID,
      collectionId: USERS,
      documentId: account.$id,
      data: { currentDeviceId: deviceId }
    });
  }
  sessionOperations.push({
    action: "create",
    databaseId: DATABASE_ID,
    collectionId: SESSIONS,
    documentId,
    data: sessionData
  });
  await runTransaction(api, async () => sessionOperations);
  return {
    sessionToken: token,
    expiresAt,
    account: {
      accountDocumentId: account.$id,
      userId: text(account.userId),
      phone: text(account.phone),
      role: text(account.role),
      name: await profileName(api, account)
    }
  };
}

async function finalFreezeDeleteExpiredSessionsForAccount(api,id){
 for(const collection of [CUSTOMER_SESSIONS,SESSIONS])try{
  const rows=await api.list(collection,[query("equal","accountDocumentId",[id]),query("lessThan","expiresAt",[now()]),query("limit",undefined,[50])]);
  for(const row of rows.documents||[])try{await api.delete(collection,row.$id);}catch{}
 }catch{}
}

const ANNOUNCEMENTS = "AnnouncementV1";
// CALLMETAXI_ANNOUNCEMENT_V1_BEGIN
// CALLMETAXI_ANNOUNCEMENT_MONITOR_MANAGEMENT_V1
function announcementData(document) {
  return {
    ...document,
    announcementId: text(document.$id),
    audioFileId: text(document.audioFileId),
    audioUrl: text(document.audioUrl),
    audioDurationMs: Number(document.audioDurationMs || 0),
    audioMimeType: text(document.audioMimeType),
    audioSha256: text(document.audioSha256),
    text: text(document.text),
    createdById: text(document.createdById),
    createdByName: text(document.createdByName),
    createdByRole: text(document.createdByRole),
    createdAt: Number(document.createdAt || 0),
    broadcastRevision: Number(document.broadcastRevision || 1),
    broadcastSequence: Number(document.broadcastSequence || 0),
    lastBroadcastAt: Number(document.lastBroadcastAt || 0),
    repeatCount: Number(document.repeatCount || 0),
    status: text(document.status || "ACTIVE"),
    deletedAt: Number(document.deletedAt || 0)
  };
}

async function announcementPublish(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const audioFileId = required(body.audioFileId, "audioFileId", 128);
  const audioDurationMs = integer(body.audioDurationMs, "audioDurationMs", 1, Number.MAX_SAFE_INTEGER);
  const audioMimeType = required(body.audioMimeType || "audio/mp4", "audioMimeType", 64);
  const audioSha256 = required(body.audioSha256, "audioSha256", 64).toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(audioSha256)) throw new ClientError("audioSha256 is invalid", 400, "VALIDATION_ERROR");
  const bodyText = text(body.text).trim();
  if (bodyText.length > 5000) throw new ClientError("text is too long", 400, "VALIDATION_ERROR");
  await api.storageFile(audioFileId);
  const timestamp = now();
  const documentId = stableId("announcement", `${actor.userId}:${timestamp}:${crypto.randomBytes(8).toString("hex")}`);
  const data = {
    audioFileId,
    audioUrl: api.publicFileView(BUCKET_ID, audioFileId),
    audioDurationMs,
    audioMimeType,
    audioSha256,
    text: bodyText,
    createdById: text(actor.userId),
    createdByName: text(actor.name || actor.driverName || actor.userId),
    createdByRole: text(actor.role),
    createdAt: timestamp,
    broadcastRevision: 1,
    broadcastSequence: timestamp,
    lastBroadcastAt: timestamp,
    repeatCount: 0,
    status: "ACTIVE",
    deletedAt: 0
  };
  return announcementData(await api.create(ANNOUNCEMENTS, documentId, data));
}

async function announcementRepeat(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const id = required(body.announcementId, "announcementId", 128);
  const current = await api.get(ANNOUNCEMENTS, id);
  if (normalized(current.status) !== "active") throw new ClientError("Announcement is deleted", 409, "ANNOUNCEMENT_DELETED");
  const timestamp = now();
  return announcementData(await api.update(ANNOUNCEMENTS, id, {
    broadcastRevision: Number(current.broadcastRevision || 1) + 1,
    broadcastSequence: timestamp,
    lastBroadcastAt: timestamp,
    repeatCount: Number(current.repeatCount || 0) + 1
  }));
}

async function announcementDelete(api, actor, body) {
  hasRole(actor, ["admin", "superadmin", "monitor"]);
  const id = required(body.announcementId, "announcementId", 128);
  const current = await api.get(ANNOUNCEMENTS, id);
  if (normalized(current.status) === "deleted") return announcementData(current);
  const timestamp = now();
  const updated = await api.update(ANNOUNCEMENTS, id, {
    status: "DELETED",
    deletedAt: timestamp,
    broadcastRevision: Number(current.broadcastRevision || 1) + 1,
    broadcastSequence: timestamp,
    lastBroadcastAt: timestamp
  });
  try { await api.deleteFile(BUCKET_ID, text(current.audioFileId)); } catch (_) {}
  return announcementData(updated);
}

async function announcementList(api, actor, body) {
  const limit = integer(body.limit ?? 50, "limit", 1, 50);
  const rows = await api.list(ANNOUNCEMENTS, [
    query("equal", "status", ["ACTIVE"]),
    query("orderDesc", "lastBroadcastAt"),
    query("limit", undefined, [limit])
  ]);
  return { announcements: rows.documents.map(announcementData) };
}
// CALLMETAXI_ANNOUNCEMENT_V1_END
