import {createCustomerFlow} from './customer-flow-v1.js';
import {withReportArchive,personalCarryReport,enabled as reportCarryEnabled} from './report-carry-v1.js';
import {customerBookingHasDetails} from "./customer-booking-requirements-v2.js";
import {captureStartPricing,parseStartPricing} from './special-price-capture-v1.js';
import {specialPriceAt,validateCustomerOfferTimeout} from './special-price-policy-v1.js';
import {SpecialPriceError} from './special-price-policy-v1.js';
import {readSpecialSettings,readSpecialSettingsInternal,mutateSpecialSettings} from './special-price-settings-v1.js';
import crypto from "node:crypto";
import { FareQuoteError, activeCustomerTariff, customerQuotePoints, customerTariff, verifyCustomerQuote, issueCustomerFareQuote, fetchCustomerRoadRoute, reserveCustomerRouteAttempt } from "./customer-fare-quote-v1.js";
// CALLMETAXI_CUSTOMER_BOOKING_CONTRACT_ROOTFIX_V1_3_V39
// CALLMETAXI_CUSTOMER_DEDICATED_RUNTIME_CUTOVER_V1_2

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "callmetaxi";
const BUCKET_ID = process.env.CALLMETAXI_BUCKET_ID || "pickup_media_bucket";
const USERS = "UserAccount";
const CUSTOMERS = "Customer";
const DRIVERS = "DriverProfile";
const SETTINGS = "AppSettings";
const REDEEMS = "RedeemCode";
const CHATS = "ChatMessage";
const SESSIONS = "LegacySessionV2";
const CUSTOMER_SESSIONS = "CustomerSession";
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
const CUSTOMER_ORDERS = "CustomerOrder";
const ACTIVE_LOCATIONS = "ActiveDriverLocation";
const SAVED_LOCATIONS = "SavedLocation";
const DISPATCH_VIPS = "DispatchVip";
const DISPATCH_OFFERS = "DispatchOffer";
const DISPATCH_CLAIMS = "DispatchClaim";
const PUSH_DELIVERY_STATE = "PushDeliveryState";
// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
const CUSTOMER_WALLET_LEDGER = "CustomerWalletLedger";
const ADMIN_LEDGER = "AdminCommissionLedgerV2";
const GUIDE_CONTENT = "AppGuideContentV1";
const GUIDE_USAGE_SECTIONS = "AppGuideUsageSectionV2";
const GUIDE_USAGE_IMAGES = "AppGuideUsageImageV1";
const ANNOUNCEMENTS = "AnnouncementV1";
const MAX_KS = 100_000_000;
const SESSION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
// CALLMETAXI_FINAL_FREEZE_SCHEDULED_RETENTION_V1
const FINAL_FREEZE_SESSION_REVOKED_GRACE_MS = 24 * 60 * 60 * 1000;
const FINAL_FREEZE_RESERVATION_RETENTION_MS = 30 * 24 * 60 * 60 * 1000;
const FINAL_FREEZE_PUSH_STATE_RETENTION_MS = 14 * 24 * 60 * 60 * 1000;
const FINAL_FREEZE_RETENTION_BATCH = 50;
const FINAL_FREEZE_DISPATCH_SCAN_BATCH = 20;
const FINAL_FREEZE_DISPATCH_OFFER_BATCH = 100;
const TX_TTL_SECONDS = 300;
const MAX_TX_RETRIES = 5;

const text = (value) => (value == null ? "" : String(value));
const normalized = (value) => text(value).trim().toLowerCase();
const normalizedRole = (value) => normalized(value).replaceAll(" ", "");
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

  list(collectionId, queries = [], total = false, transactionId = "") {
    const params = queries.map((item) => ["queries[]", item]);
    params.push(["total", total ? "true" : "false"], ["ttl", "0"]);
    if (transactionId) params.push(["transactionId", transactionId]);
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

  async maybeGet(collectionId, documentId, transactionId = "") {
    try { return await this.get(collectionId, documentId, transactionId); }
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
}

async function exactlyOne(api, collectionId, field, value) {
  const result = await api.list(collectionId, [query("equal", field, [value]), query("limit", undefined, [2])]);
  if (result.documents.length !== 1) {
    throw new ClientError(`${collectionId}.${field} must identify one record`, 409, "IDENTITY_AMBIGUOUS");
  }
  return result.documents[0];
}

async function profileName(api, account) {
  const direct = text(account.driverName).trim();
  if (direct) return direct;
  const result = await api.list(DRIVERS, [query("equal", "phone", [text(account.phone)]), query("limit", undefined, [1])]);
  return text(result.documents[0]?.name).trim() || text(account.userId) || "User";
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
  hasRole(actor, ["admin", "superadmin"]);
  const section = guideSection(body.section);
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
  hasRole(actor, ["admin", "superadmin"]);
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
  hasRole(actor, ["admin", "superadmin"]);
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
  hasRole(actor, ["admin", "superadmin"]);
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
  hasRole(actor, ["admin", "superadmin"]);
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

async function finalFreezeDeleteRows(api, collectionId, rows, log, label) {
  let deleted = 0;
  for (const row of rows || []) {
    try {
      await api.delete(collectionId, row.$id);
      deleted += 1;
    } catch (exception) {
      log?.(`Final freeze ${label} delete failed ${row.$id}: ${text(exception?.message || exception)}`);
    }
  }
  return deleted;
}

function finalFreezeOrderResolved(order) {
  if (!order) return true;
  const status = normalized(order.status);
  if (order.iceOrder === true) return true;
  return !["", "pending", "available", "active", "new"].includes(status);
}

async function finalFreezeScheduledMaintenance(api, log) {
  const timestamp = now();
  const summary = {
    expiredSessionsDeleted: 0,
    revokedSessionsDeleted: 0,
    oldReservationsDeleted: 0,
    oldPushStatesDeleted: 0,
    resolvedDispatchClaimsDeleted: 0,
    resolvedDispatchOffersDeleted: 0
  };

  // Global expired-session pruning uses the final-freeze expiresAt index added by
  // the cloud closure script. Per-account cleanup remains as a second safety net.
  try {
    const page = await api.list(
      SESSIONS,
      [
        query("greaterThan", "expiresAt", [0]),
        query("lessThan", "expiresAt", [timestamp]),
        query("orderAsc", "expiresAt"),
        query("limit", undefined, [FINAL_FREEZE_RETENTION_BATCH])
      ],
      false
    );
    summary.expiredSessionsDeleted = await finalFreezeDeleteRows(
      api, SESSIONS, page.documents, log, "expired session"
    );
  } catch (exception) {
    log?.(`Final freeze expired-session maintenance skipped: ${text(exception?.message || exception)}`);
  }

  try {
    const revokedCutoffIso = new Date(
      timestamp - FINAL_FREEZE_SESSION_REVOKED_GRACE_MS
    ).toISOString();
    const page = await api.list(
      SESSIONS,
      [
        query("equal", "revoked", [true]),
        query("lessThan", "$updatedAt", [revokedCutoffIso]),
        query("orderDesc", "$updatedAt"),
        query("limit", undefined, [FINAL_FREEZE_RETENTION_BATCH])
      ],
      false
    );
    summary.revokedSessionsDeleted = await finalFreezeDeleteRows(
      api, SESSIONS, page.documents, log, "revoked session"
    );
  } catch (exception) {
    log?.(`Final freeze revoked-session maintenance skipped: ${text(exception?.message || exception)}`);
  }

  try {
    const cutoff = timestamp - FINAL_FREEZE_RESERVATION_RETENTION_MS;
    const page = await api.list(
      ORDER_RESERVATIONS,
      [
        query("lessThan", "createdAt", [cutoff]),
        query("orderDesc", "createdAt"),
        query("limit", undefined, [FINAL_FREEZE_RETENTION_BATCH])
      ],
      false
    );
    const bound = (page.documents || []).filter(
      (row) => text(row.orderDocumentId).trim() || text(row.tripDocumentId).trim()
    );
    summary.oldReservationsDeleted = await finalFreezeDeleteRows(
      api, ORDER_RESERVATIONS, bound, log, "bound reservation"
    );
  } catch (exception) {
    log?.(`Final freeze reservation maintenance skipped: ${text(exception?.message || exception)}`);
  }

  try {
    const cutoff = timestamp - FINAL_FREEZE_PUSH_STATE_RETENTION_MS;
    const page = await api.list(
      PUSH_DELIVERY_STATE,
      [
        query("lessThan", "updatedAt", [cutoff]),
        query("orderDesc", "updatedAt"),
        query("limit", undefined, [FINAL_FREEZE_RETENTION_BATCH])
      ],
      false
    );
    summary.oldPushStatesDeleted = await finalFreezeDeleteRows(
      api, PUSH_DELIVERY_STATE, page.documents, log, "push delivery state"
    );
  } catch (exception) {
    log?.(`Final freeze push-state maintenance skipped: ${text(exception?.message || exception)}`);
  }

  // Historical dispatch cleanup is deliberately small and proof-based:
  // published claim + resolved/missing RideOrder + durable acceptance notice.
  try {
    const claims = await api.list(
      DISPATCH_CLAIMS,
      [
        query("equal", "published", [true]),
        query("limit", undefined, [FINAL_FREEZE_DISPATCH_SCAN_BATCH])
      ],
      false
    );
    for (const claim of claims.documents || []) {
      const orderId = text(claim.orderId).trim();
      if (!orderId) continue;
      const order = await api.maybeGet(ORDERS, orderId);
      if (!finalFreezeOrderResolved(order)) continue;
      const notice = await api.maybeGet(CHATS, acceptanceNoticeDocumentId(orderId));
      if (!notice) continue;

      try {
        const offers = await api.list(
          DISPATCH_OFFERS,
          [
            query("equal", "orderId", [orderId]),
            query("limit", undefined, [FINAL_FREEZE_DISPATCH_OFFER_BATCH])
          ],
          false
        );
        summary.resolvedDispatchOffersDeleted += await finalFreezeDeleteRows(
          api, DISPATCH_OFFERS, offers.documents, log, "resolved dispatch offer"
        );

        // If a full offer page was deleted, more may remain. Keep the published
        // claim as the durable proof/maintenance cursor and continue next hour.
        // This caps one scheduled execution to a small, predictable amount of work.
        if ((offers.documents || []).length < FINAL_FREEZE_DISPATCH_OFFER_BATCH) {
          await api.delete(DISPATCH_CLAIMS, claim.$id);
          summary.resolvedDispatchClaimsDeleted += 1;
        }
        break;
      } catch (exception) {
        log?.(`Final freeze dispatch cleanup skipped ${orderId}: ${text(exception?.message || exception)}`);
      }
    }
  } catch (exception) {
    log?.(`Final freeze historical dispatch maintenance skipped: ${text(exception?.message || exception)}`);
  }

  return summary;
}

async function finalFreezeDeleteExpiredSessionsForAccount(api, accountDocumentId) {
  const timestamp = now();
  try {
    const page = await api.list(
      SESSIONS,
      [
        query("equal", "accountDocumentId", [accountDocumentId]),
        query("lessThan", "expiresAt", [timestamp]),
        query("limit", undefined, [FINAL_FREEZE_RETENTION_BATCH])
      ],
      false
    );
    for (const session of page.documents || []) {
      try { await api.delete(SESSIONS, session.$id); } catch {}
    }
  } catch {}
}

// CALLMETAXI_STAFF_SETTINGS_ACTIVE_USER_V1_V39
const CALLME_ACTIVE_USER_BOOST_MAX = 9999;

async function callmeActiveUserSettingsRow(api) {
  const result = await api.list(SETTINGS, [query("limit", undefined, [2])]);
  if (!result.documents || result.documents.length !== 1) {
    throw new ClientError("AppSettings must contain exactly one document", 409, "APP_SETTINGS_AMBIGUOUS");
  }
  return result.documents[0];
}

function callmeActiveUserSettingsView(row) {
  const raw = Number(row?.activeUserBoostAmount ?? 0);
  const amount = Number.isInteger(raw) ? Math.max(0, Math.min(CALLME_ACTIVE_USER_BOOST_MAX, raw)) : 0;
  return { enabled: row?.activeUserBoostEnabled === true, amount };
}

async function getActiveUserSettings(api, actor) {
  // Any authenticated role may read so updated Driver clients can render the headline.
  return callmeActiveUserSettingsView(await callmeActiveUserSettingsRow(api));
}

async function updateActiveUserSettings(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const enabled = body.enabled === true;
  const amount = Number(body.amount);
  if (!Number.isInteger(amount) || amount < 0 || amount > CALLME_ACTIVE_USER_BOOST_MAX) {
    throw new ClientError("Active User amount must be an integer from 0 to 9999", 400, "ACTIVE_USER_AMOUNT_INVALID");
  }
  const row = await callmeActiveUserSettingsRow(api);
  const updated = await api.update(SETTINGS, row.$id, {
    activeUserBoostEnabled: enabled,
    activeUserBoostAmount: amount
  });
  return callmeActiveUserSettingsView(updated);
}

// CALLMETAXI_CUSTOMER_ACCOUNT_SEPARATION_ROOTFIX_V1
async function customerByPhoneMaybe(api, phone) {
  const result = await api.list(CUSTOMERS, [
    query("equal", "phone", [phone]),
    query("limit", undefined, [2])
  ]);
  if ((result.documents || []).length > 1) throw new ClientError("Customer phone is ambiguous", 409, "CUSTOMER_PHONE_AMBIGUOUS");
  return (result.documents || [])[0] || null;
}
async function canonicalAuthAccount(api, phone) {
  const customer = await customerByPhoneMaybe(api, phone);
  if (customer) return customer;
  return exactlyOne(api, USERS, "phone", phone);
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
  return integer(account?.walletBalance || 0, "walletBalance", 0);
}

async function issueSession(api, body) {
  const phone = required(body.phone, "phone", 32);
  const passcodeProof = required(body.passcodeProof, "passcodeProof", 256);
  const deviceId = required(body.deviceId, "deviceId", 512);
  // CALLMETAXI_CUSTOMER_MANUAL_NEW_LOGIN_WINS_V1_SERVER
  const allowDeviceTakeover = body.allowDeviceTakeover === true;
  const account = await canonicalAuthAccount(api, phone);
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
  // CALLME_UID_SESSION_COMPAT_V8_IMMUTABLE_ACCOUNT_DOC
  // Visible User ID can be renumbered; session is bound to immutable account document ID.
  // Preserve phone, device, role, expiry, revoke, and ban checks unchanged.
  if (text(account.$id) !== text(session.accountDocumentId) || text(account.phone) !== text(session.phone)) {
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
  return { ...account, name: await profileName(api, account), sessionDocumentId: session.$id, sessionCollection };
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
  // Touch $updatedAt without ever writing revoked=false: an in-flight heartbeat
  // must not resurrect a token that LOGOUT_SESSION has just revoked.
  await api.update(SESSIONS, session.$id, { issuedAt: Number(session.issuedAt || 0) });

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

function prefixFor(source, mode, dispatchType = "GLOBAL") {
  const sourceKey = normalized(source);
  const modeKey = normalized(mode);
  const customer = sourceKey === "customer" || sourceKey === "c";
  const app = sourceKey === "app";
  const distance = sourceKey === "distance" || sourceKey === "d";
  const manual = sourceKey === "manual" || sourceKey === "man";
  const meter = modeKey === "meter" || modeKey === "m";
  const dong = modeKey === "dong" || modeKey === "fixed" || modeKey === "d";
  if ((!customer && !app && !distance && !manual) || (!meter && !dong)) throw new ClientError("Order ID source/mode is invalid", 400, "ORDER_ID_TYPE_INVALID");
  if (customer) {
    const dispatch = text(dispatchType).trim().toUpperCase();
    if (!new Set(["GLOBAL", "DISTANCE", "LEGACY"]).has(dispatch))
      throw new ClientError("Customer dispatch is invalid", 400, "DISPATCH_TYPE_INVALID");
    return dong ? "CS-D" : "CS-M";
  }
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
  const prefix = prefixFor(body.source, body.mode, body.dispatchType);
  const sourceKey = normalized(body.source);
  const dayKey = yangonDayKey();
  const counterKey = `${dayKey}:${prefix}`;
  const operationKeyHash = hash(`${actor.$id}:ALLOCATE_ORDER_ID:${required(body.operationKey, "operationKey", 256)}`);
  const reservationId = orderReservationDocumentId(operationKeyHash);
  const existing = await api.maybeGet(ORDER_RESERVATIONS, reservationId);
  if (existing) return { reservationId: existing.$id, displayId: existing.displayId, number: existing.number, duplicate: true };

  // CALLMETAXI_WALLET_CREATE_ACCEPT_ONLY_V1
  // App/Distance allocation is the first mutation in real-order creation.
  // Gate new allocations, while allowing an idempotent existing reservation
  // and manual settlement recovery to complete.
  if (sourceKey === "customer" || sourceKey === "c") {
    customerWalletStatusForAccount(await orderActionActorAccount(api,actor));
  } else if (sourceKey === "app" || sourceKey === "distance" || sourceKey === "d") {
    await requireOrderActionWallet(api, actor);
  }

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
      senderName: "CallMeTaxi System",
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

async function directTransfer(api, actor, body) {
  hasRole(actor, ["superadmin"]);
  const targetUserId = required(body.targetUserId, "targetUserId", 32);
  const amount = integer(body.amount, "amount", 1);
  const direction = normalized(body.direction) === "withdraw" ? "WITHDRAW" : normalized(body.direction) === "deposit" ? "DEPOSIT" : "";
  if (!direction) throw new ClientError("direction must be deposit or withdraw", 400, "DIRECTION_INVALID");
  const opHash = operationHash(actor, "DIRECT_TRANSFER", body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) return { transferId: previous.referenceId, duplicate: true };

  let result;
  await runTransaction(api, async () => {
    const target = await exactlyOne(api, USERS, "userId", targetUserId);
    const currentBalance = integer(target.balance || 0, "target balance");
    if (direction === "WITHDRAW" && currentBalance < amount) throw new ClientError("Driver Wallet balance is insufficient", 409, "INSUFFICIENT_DRIVER_WALLET");
    const newBalance = direction === "DEPOSIT" ? currentBalance + amount : currentBalance - amount;
    if (newBalance > MAX_KS) throw new ClientError("Driver Wallet balance exceeds the supported limit", 409, "BALANCE_LIMIT");
    const transferId = stableId("direct-transfer", opHash);
    const timestamp = now();
    const targetName = await profileName(api, target);
    const transferData = {
      targetAccountId: target.$id,
      targetUserId: text(target.userId),
      targetName,
      targetPhone: text(target.phone),
      amount,
      direction,
      walletType: "DRIVER_WALLET",
      processedByAccountId: actor.$id,
      processedById: text(actor.userId),
      processedByName: actor.name,
      timestamp,
      operationKeyHash: opHash
    };
    // CALLMETAXI_C2_DIRECT_TRANSFER_NOTIFICATION_SUPPRESSED_V1
    result = { transferId, newBalance, duplicate: false };
    return [
      { action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: target.$id, data: { balance: newBalance } },
      { action: "create", databaseId: DATABASE_ID, collectionId: DIRECT_TRANSFERS, documentId: transferId, data: transferData },
      { action: "create", databaseId: DATABASE_ID, collectionId: FINANCE_OPS, documentId: operationId, data: financeOperationData({ operationKeyHash: opHash, operationType: "DIRECT_TRANSFER", actor, target, amount, referenceId: transferId }) },
    ];
  });
  return result;
}

async function listDirectTransfers(api, actor, body) {
  hasRole(actor, ["superadmin"]);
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

function normalizeKpay(value) {
  const number = text(value).replace(/\D/g, "");
  if (!/^09\d{7,9}$/.test(number)) throw new ClientError("KPay number must start with 09 and contain 9 to 11 digits", 400, "KPAY_INVALID");
  return number;
}

async function submitWithdrawal(api, actor, body) {
  const amount = integer(body.amount, "amount", 1);
  // CALLMETAXI_CASH_WITHDRAW_MIN_5000_V1
  if (amount < 5000) {
    throw new ClientError("Cash Wallet withdrawal minimum is 5000 Ks", 400, "CASH_WITHDRAWAL_MIN_5000");
  }
  const kpayNumber = normalizeKpay(body.kpayNumber);
  const opHash = operationHash(actor, "SUBMIT_WITHDRAWAL", body.operationKey);
  const operationId = stableId("finance-operation", opHash);
  const previous = await completedOperation(api, operationId);
  if (previous) return { requestId: previous.referenceId, duplicate: true };

  let result;
  await runTransaction(api, async () => {
    const latest = await api.get(USERS, actor.$id);
    const currentCash = integer(latest.cashWallet || 0, "Cash Wallet balance");
    if (currentCash < amount) throw new ClientError("Cash Wallet balance is insufficient", 409, "INSUFFICIENT_CASH_WALLET");
    const requestId = stableId("cash-withdrawal", opHash);
    const requestedAt = now();
    const chat = chatDocument("system_notifications", "global", `${actor.name} (${text(actor.userId)}) မှ Cash Wallet ${amount.toLocaleString()} Ks ငွေထုတ် request တင်ထားပါသည်။`, "money_sound");
    result = { requestId, reservedBalance: currentCash - amount, duplicate: false };
    return [
      { action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: actor.$id, data: { cashWallet: currentCash - amount } },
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

// CALLMETAXI_MY_FINANCE_OVERVIEW_V1_BEGIN
function financeDepositStatus(value) {
  const status = normalized(value);
  if (["approved", "completed", "complete"].includes(status)) return "APPROVED";
  if (["rejected", "reject", "cancelled", "canceled"].includes(status)) return "REJECTED";
  return "PENDING";
}

async function myFinanceOverview(api, actor, body) {
  api = withReportArchive(api);
  const limit = integer(body.limit ?? 250, "limit", 1, 500);
  const latestAccount = await api.get(USERS, actor.$id);
  const actorUserId = text(latestAccount.userId).trim();
  const actorPhone = text(latestAccount.phone).trim();

  // TopUpRecord.idx_user_time already indexes userId + timestamp. Use that
  // authoritative owner key so Finance opens in O(own history), not O(all users).
  const ownTopups = actorUserId
    ? await api.list(TOPUPS, [
        query("equal", "userId", [actorUserId]),
        query("orderDesc", "timestamp"),
        query("limit", undefined, [limit])
      ])
    : { documents: [] };
  const deposits = ownTopups.documents
    .filter((row) => {
      const type = normalized(row.type);
      const payment = normalized(row.paymentMethod);
      return type === "deposit" || payment.includes("kbz");
    })
    .map((row) => ({
      $id: text(row.$id),
      amount: integer(row.amount || 0, "deposit amount", 0),
      paymentMethod: text(row.paymentMethod).trim() || "KBZPay",
      status: financeDepositStatus(row.status),
      rawStatus: text(row.status),
      timestamp: integer(row.timestamp || 0, "deposit timestamp", 0, Number.MAX_SAFE_INTEGER)
    }));

  return {
    financeOverviewV1: true,
    scope: "OWN",
    accountDocumentId: text(latestAccount.$id),
    userId: actorUserId,
    cashWallet: integer(latestAccount.cashWallet || 0, "Cash Wallet balance"),
    driverWallet: integer(latestAccount.balance || 0, "Driver Wallet balance"),
    deposits
  };
}
// CALLMETAXI_MY_FINANCE_OVERVIEW_V1_END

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
      const currentCash = integer(requester.cashWallet || 0, "Cash Wallet balance");
      const refunded = currentCash + integer(latestRequest.amount, "withdrawal amount", 1);
      if (refunded > MAX_KS) throw new ClientError("Refund exceeds the supported balance limit", 409, "BALANCE_LIMIT");
      operations.push({ action: "update", databaseId: DATABASE_ID, collectionId: USERS, documentId: requester.$id, data: { cashWallet: refunded } });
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
      ? `Cash Wallet ငွေထုတ် request ${integer(latestRequest.amount, "amount", 1).toLocaleString()} Ks ကို အတည်ပြုပြီး KPay သို့လွှဲပေးပြီးပါပြီ။`
      : `Cash Wallet ငွေထုတ် request ကို ပယ်ချခဲ့ပြီး ${integer(latestRequest.amount, "amount", 1).toLocaleString()} Ks ကို Cash Wallet သို့ ပြန်ထည့်ပြီးပါပြီ။`;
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

function reportRange(body) {
  const startAt = integer(body.startAt, "startAt", 0, Number.MAX_SAFE_INTEGER);
  const endAt = integer(body.endAt, "endAt", 0, Number.MAX_SAFE_INTEGER);
  if (endAt < startAt) throw new ClientError("Report end date must not be before start date", 400, "REPORT_RANGE_INVALID");
  if (endAt - startAt > REPORT_MAX_RANGE_MS && !reportCarryEnabled()) {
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

// CALLMETAXI_REPORT_RANGE_QUERY_SPINNER_FIX_V1
// CALLMETAXI_REPORT_RANGE_CACHE_V1_8
const REPORT_RANGE_PAGE_SIZE = 500;
const REPORT_SUMMARY_CACHE_TTL_MS = 60_000;
const reportSummaryCache = new Map();
const reportSummaryInflight = new Map();

// CALLMETAXI_REPORTS_NO_APK_ROOTFIX_V1
function reportTimestamp(value) {
  const n = Number(value || 0);
  if (!Number.isFinite(n) || n <= 0) return 0;
  return n < 100_000_000_000 ? n * 1000 : n;
}
function reportAppDebit(row) {
  try {
    const extras = typeof row.extraChargesMap === "string" ? JSON.parse(row.extraChargesMap || "{}") : row.extraChargesMap;
    const debit = extras?.__callmetaxiFareAuditV13?.financialAppCommissionDebit;
    if (Number.isSafeInteger(debit) && debit >= 0) return debit;
  } catch {}
  return amountOf(row.appCommission);
}
function cancellationAppRows(walletHistory) {
  const result = [];
  for (const row of walletHistory) {
    if (normalized(row.type) !== "commission_deduct") continue;
    const matched = /^App Commission (\d+) Ks \+ Admin Commission (\d+) Ks for cancelled Order (.+)$/.exec(text(row.description));
    if (!matched) continue;
    const app = Number(matched[1]), admin = Number(matched[2]);
    if (!Number.isSafeInteger(app) || !Number.isSafeInteger(admin) || Number(row.amount) !== -(app + admin)) {
      throw new ClientError("Cancellation commission evidence is inconsistent", 409, "REPORT_COMMISSION_EVIDENCE_INVALID");
    }
    result.push({ ...row, timestamp: reportTimestamp(row.timestamp), appCommission: app, cancelledVisibleId: matched[3] });
  }
  return result;
}
async function listReportRange(api, collectionId, timestampField, range) {
  const documents = new Map();
  for (const window of [[range.startAt, range.endAt], [Math.floor(range.startAt / 1000), Math.ceil(range.endAt / 1000)]]) {
    let cursor = "";
    const seen = new Set();
    while (true) {
      const queries = [
        query("greaterThanEqual", timestampField, [window[0]]),
        query("lessThanEqual", timestampField, [window[1]]),
        query("orderDesc", timestampField),
        query("limit", undefined, [REPORT_RANGE_PAGE_SIZE])
      ];
      if (cursor) queries.push(query("cursorAfter", undefined, [cursor]));
      const page = await api.list(collectionId, queries);
      for (const row of page.documents) {
        const timestamp = reportTimestamp(row[timestampField]);
        if (timestamp >= range.startAt && timestamp <= range.endAt) {
          documents.set(row.$id, { ...row, [timestampField]: timestamp });
        }
      }
      if (documents.size > REPORT_MAX_DOCUMENTS_PER_COLLECTION) {
        throw new ClientError(`${collectionId} report source is too large`, 409, "REPORT_DATA_TOO_LARGE");
      }
      if (page.documents.length < REPORT_RANGE_PAGE_SIZE) break;
      cursor = text(page.documents.at(-1)?.$id).trim();
      if (!cursor || seen.has(cursor)) throw new ClientError("Report pagination did not advance", 409, "REPORT_PAGE_INVALID");
      seen.add(cursor);
    }
  }
  return [...documents.values()];
}

const inRange = (value, range) => {
  const timestamp = reportTimestamp(value);
  return Number.isFinite(timestamp) && timestamp > 0 && timestamp >= range.startAt && timestamp <= range.endAt;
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
    // Current settlement charges App and Admin commissions separately. Admin is payable,
    // so retained commission income equals actual App debit after excluding that payable.
    grossCommissionGenerated: appCommissionGenerated + adminCommissionPayable,
    retainedBusinessIncome: appCommissionGenerated,
    adminCommissionPayable,
    adminCommissionPaid: amountOf(adminCleared)
  };
}

function reportBucketKey(timestamp, range) {
  const span = range.endAt - range.startAt;
  const date = new Date(reportTimestamp(timestamp) + (6 * 60 + 30) * 60 * 1000);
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
    current.amount += reportAppDebit(row);
    grouped.set(key, current);
  }
  return [...grouped.values()]
    .sort((a, b) => b.total - a.total || b.amount - a.amount || a.name.localeCompare(b.name))
    .slice(0, 5);
}

async function loadReportSources(api, includeDirectTransfers, range) {
  api = withReportArchive(api);
  const [topups, walletHistory, withdrawals, redeems, trips, adminLedger, adminClears, orders, adminAccount, directTransfers] = await Promise.all([
    listReportRange(api, TOPUPS, "timestamp", range),
    listReportRange(api, WALLET_HISTORY, "timestamp", range),
    listAll(api, WITHDRAWALS),
    listReportRange(api, REDEEMS, "timestamp", range),
    listReportRange(api, TRIPS, "timestamp", range),
    listReportRange(api, ADMIN_LEDGER, "timestamp", range),
    listAll(api, ADMIN_CLEARS),
    listReportRange(api, ORDERS, "timestamp", range),
    api.maybeGet(ADMIN_ACCOUNT, "global"),
    includeDirectTransfers ? listReportRange(api, DIRECT_TRANSFERS, "timestamp", range) : Promise.resolve([])
  ]);
  if (reportCarryEnabled() && !adminAccount) throw new ClientError("Current commission balance state must be migrated before reports are activated", 409, "REPORT_BALANCE_STATE_REQUIRED");
  return { topups, walletHistory, withdrawals, redeems, trips, adminLedger, adminClears, orders, adminAccount, directTransfers };
}

async function reportSummaryUncached(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const range = reportRange(body);
  const isSuperAdmin = normalizedRole(actor.role) === "superadmin";
  const source = await loadReportSources(api, isSuperAdmin, range);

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
  const cancellationCommissionRows = cancellationAppRows(source.walletHistory).filter(row => inRange(row.timestamp, range));
  const appCommissionEarned = periodTrips.reduce((sum, row) => sum + reportAppDebit(row), 0) + cancellationCommissionRows.reduce((sum, row) => sum + row.appCommission, 0);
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
  for (const row of periodTrips) addTimeline(timelineMap, row.timestamp || row.endTime, range, { appCommission: reportAppDebit(row), trips: 1 });
  for (const row of cancellationCommissionRows) addTimeline(timelineMap, row.timestamp, range, { appCommission: row.appCommission });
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
    appOrderDrivers: callmeAllAppOrderDriverRows(periodTrips),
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


// CALLMETAXI_REPORT_DRIVER_ORDER_COUNTS_V1
// Pure aggregation over REPORT_SUMMARY already range-bounded periodTrips.
// Adds ZERO database reads. Manual trips are intentionally excluded.
function callmeAllAppOrderDriverRows(periodTrips) {
  const grouped = new Map();
  for (const row of periodTrips) {
    if (row?.isManualTrip === true) continue;
    const driverId = text(row?.driverId).trim();
    const driverPhone = text(row?.driverPhone).trim();
    const driverName = text(row?.driverName).trim();
    const key = driverId || driverPhone || driverName;
    if (!key) continue;
    const current = grouped.get(key) || {
      key,
      name: driverName || driverId || driverPhone,
      secondary: [driverId, driverPhone].filter(Boolean).filter((v, i, a) => a.indexOf(v) === i).join(" • "),
      total: 0,
      appCount: 0,
      manualCount: 0,
      amount: 0
    };
    current.total += 1;
    current.appCount += 1;
    current.amount += amountOf(row?.cost);
    grouped.set(key, current);
  }
  return [...grouped.values()].sort((a, b) =>
    b.total - a.total ||
    text(a.name).localeCompare(text(b.name)) ||
    text(a.key).localeCompare(text(b.key))
  );
}

async function reportSummary(api, actor, body) {
  const range = reportRange(body);
  const role = normalizedRole(actor?.role);
  const actorKey = text(actor?.userId || actor?.$id || actor?.phone).trim();
  const key = `${role}|${actorKey}|${range.startAt}|${range.endAt}`;
  const now = Date.now();
  const cached = reportSummaryCache.get(key);
  if (cached && cached.expiresAt > now) return cached.result;
  if (cached) reportSummaryCache.delete(key);

  const running = reportSummaryInflight.get(key);
  if (running) return running;

  const task = reportSummaryUncached(api, actor, body)
    .then((result) => {
      reportSummaryCache.set(key, {
        expiresAt: Date.now() + REPORT_SUMMARY_CACHE_TTL_MS,
        result
      });
      while (reportSummaryCache.size > 24) {
        reportSummaryCache.delete(reportSummaryCache.keys().next().value);
      }
      return result;
    })
    .finally(() => reportSummaryInflight.delete(key));
  reportSummaryInflight.set(key, task);
  return task;
}


function detailRow({ id, title, subtitle, amount, direction, status, timestamp, imageUrl = "", note = "" }) {
  return {
    id: text(id),
    title: text(title),
    subtitle: text(subtitle),
    amount: amountOf(amount),
    direction: text(direction),
    status: text(status),
    timestamp: reportTimestamp(timestamp),
    imageUrl: text(imageUrl),
    note: text(note)
  };
}


// MINGALARPAR_REPORT_TRIP_ANALYTICS_V1
async function reportTripAnalytics(api, actor, body) {
  api = withReportArchive(api);
  hasRole(actor, ["superadmin", "admin", "monitor"]);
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

async function loadReportDetailSources(api, category, range) {
  api = withReportArchive(api);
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
      return { ...empty, topups: await listReportRange(api, TOPUPS, "timestamp", range) };
    case "WITHDRAWALS":
      return { ...empty, withdrawals: await listAll(api, WITHDRAWALS) };
    case "REDEEM_CODES":
      return { ...empty, redeems: await listReportRange(api, REDEEMS, "timestamp", range) };
    case "REDEEM_USAGE":
      return { ...empty, walletHistory: await listReportRange(api, WALLET_HISTORY, "timestamp", range) };
    case "APP_COMMISSION":
      return { ...empty, trips: await listReportRange(api, TRIPS, "timestamp", range), walletHistory: await listReportRange(api, WALLET_HISTORY, "timestamp", range) };
    case "ADMIN_COMMISSION_EARNED":
      return { ...empty, adminLedger: await listReportRange(api, ADMIN_LEDGER, "timestamp", range) };
    case "ADMIN_COMMISSION_CLEARED":
      return { ...empty, adminClears: await listAll(api, ADMIN_CLEARS) };
    case "DIRECT_TRANSFERS": {
      const [directTransfers, topups] = await Promise.all([
        listReportRange(api, DIRECT_TRANSFERS, "timestamp", range),
        listReportRange(api, TOPUPS, "timestamp", range)
      ]);
      return { ...empty, directTransfers, topups };
    }
    default:
      throw new ClientError("Unsupported report category", 400, "REPORT_CATEGORY_INVALID");
  }
}

async function reportDetails(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const range = reportRange(body);
  const category = required(body.category, "category", 64).toUpperCase();
  const limit = integer(body.limit ?? 100, "limit", 20, 200);
  const offset = text(body.cursor).trim() ? integer(body.cursor, "cursor", 0, 1_000_000) : 0;
  const isSuperAdmin = normalizedRole(actor.role) === "superadmin";
  if (category === "DIRECT_TRANSFERS" && !isSuperAdmin) {
    throw new ClientError("Direct Transfer reports are SuperAdmin only", 403, "ROLE_FORBIDDEN");
  }
  const source = await loadReportDetailSources(api, category, range);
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
        .filter((row) => inRange(row.timestamp || row.endTime, range) && reportAppDebit(row) > 0)
        .map((row) => detailRow({
          id: row.$id || row.customId,
          title: `${text(row.orderDisplayIdV2) || text(row.visibleOrderId) || text(row.customId) || "Trip"} • ${text(row.driverName)}`,
          subtitle: `Driver ID ${text(row.driverId)} • Fare ${amountOf(row.cost).toLocaleString()} Ks`,
          amount: reportAppDebit(row),
          direction: "IN",
          status: "EARNED",
          timestamp: reportTimestamp(row.timestamp || row.endTime)
        }));
      rows.push(...cancellationAppRows(source.walletHistory).filter(row => inRange(row.timestamp, range) && row.appCommission > 0).map(row => detailRow({
        id: row.$id, title: `${row.cancelledVisibleId} • Cancellation App Commission`,
        subtitle: `Driver ID ${text(row.userId)}`, amount: row.appCommission, direction: "IN", status: "EARNED", timestamp: row.timestamp
      })));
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
          title: `${text(row.targetName) || text(row.targetUserId)} • Driver Wallet`,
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
          title: `${text(row.userId) || "User"} • Driver Wallet`,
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

// MINGALARPAR_PRIVATE_CHAT_MULTI_STOP_V1
const MULTI_STOP_MAX_STOPS = 6;
const MULTI_STOP_DEPARTURE_METERS = 100;
const MULTI_STOP_MAX_ACCURACY_METERS = 50;

function multiStopChargeUnits(completedStops) {
  return Math.floor(integer(Number(completedStops || 0), "completedStops", 0, MULTI_STOP_MAX_STOPS) / 3);
}

function multiStopOrdinal(stop) {
  return ["", "ပထမ", "ဒုတိယ", "တတိယ", "စတုတ္ထ", "ပဉ္စမ", "ဆဋ္ဌမ"][integer(stop, "stop", 1, 6)];
}

function multiStopFinite(value, name, min, max) {
  const parsed = Number(value);
  if (!Number.isFinite(parsed) || parsed < min || parsed > max) {
    throw new ClientError(`${name} is invalid`, 400, "VALIDATION_ERROR");
  }
  return parsed;
}

function multiStopDistanceMeters(lat1, lng1, lat2, lng2) {
  const rad = Math.PI / 180;
  const p1 = lat1 * rad, p2 = lat2 * rad;
  const dp = (lat2 - lat1) * rad, dl = (lng2 - lng1) * rad;
  const a = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  return 6371000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
}

// CALLMETAXI_STAFF_CANCEL_FINANCE_V1
// CALLME_STAFF_CANCEL_NO_FEE_V1
const STAFF_CANCEL_NO_FEE = "NO_FEE";
const STAFF_CANCEL_COMPENSATE = "COMPENSATE_2000";
const STAFF_CANCEL_DEDUCT = "DEDUCT_COMMISSIONS";
const STAFF_CANCEL_COMPENSATION_KS = 2000;
const STAFF_CANCEL_ACTIVE_STATES = new Set(["accepted", "assigned", "active", "in_progress"]);

function staffCancellationChoice(value) {
  const choice = text(value).trim().toUpperCase();
  if (![STAFF_CANCEL_COMPENSATE, STAFF_CANCEL_DEDUCT, STAFF_CANCEL_NO_FEE].includes(choice)) {
    throw new ClientError("Staff cancellation finance choice is invalid", 400, "STAFF_CANCEL_CHOICE_INVALID");
  }
  return choice;
}

function staffCancellationCommissionPlan(settings) {
  const appCommission = integer(Number(settings?.appCommission ?? 0), "appCommission");
  const adminCommission = integer(
    Number(settings?.adminOrderFee ?? settings?.adminOrderCommission ?? 0),
    "adminCommission"
  );
  const deductionAmount = appCommission + adminCommission;
  if (!Number.isSafeInteger(deductionAmount) || deductionAmount > MAX_KS) {
    throw new ClientError("Configured commission total is invalid", 409, "STAFF_CANCEL_COMMISSION_INVALID");
  }
  return { appCommission, adminCommission, deductionAmount };
}

function staffCancellationEligibleOrder(order) {
  return order?.isManualTrip !== true &&
    STAFF_CANCEL_ACTIVE_STATES.has(normalized(order?.status)) &&
    Boolean(text(order?.acceptedById).trim() || text(order?.acceptedBy).trim());
}

function staffCancellationRequiresFinance(actor, order) {
  return ["superadmin", "admin", "monitor"].includes(normalizedRole(actor?.role)) &&
    staffCancellationEligibleOrder(order);
}

function staffCancellationDisplayId(order, orderId) {
  return text(order?.orderDisplayIdV2).trim() ||
    text(order?.visibleOrderId).trim() ||
    text(orderId).trim();
}

function staffCancellationAppId(displayId) {
  const value = text(displayId).trim();
  return value.toLowerCase().startsWith("app-") ? `AppID-${value.slice(4)}` : `AppID-${value}`;
}

function staffCancellationDriverMessage(choice, displayId) {
  const mode = staffCancellationChoice(choice);
  if (mode === STAFF_CANCEL_NO_FEE) {
    return `OrderID ${text(displayId).trim()} ကို အခကြေးငွေမယူဘဲ ပယ်ဖျက်လိုက်ပါသည်။ ငွေပေါင်းထည့်ခြင်း၊ ဖြတ်တောက်ခြင်း မရှိပါ။`;
  }
  if (mode === STAFF_CANCEL_COMPENSATE) {
    return `OrderID ${text(displayId).trim()} ကိုဖျက်သိမ်းလိုက်ပါသဖြင့် နစ်နာကြေး ၂၀၀၀ ပေါင်းထည့်ပေးထားပါသည်`;
  }
  return `${staffCancellationAppId(displayId)} အား လက်ခံပြီး ခိုင်လုံသည့်အကြောင်းတစ်စုံတစ်ရာမရှိဘဲ ပြီးဆုံးသည့်တိုင် ပို့ဆောင်ခြင်းမရှိသည့်အတွက် အသင်းမှ ခရီးစဉ်တစ်ကြောင်းစာ ဖြတ်တောက်ပါသည်။`;
}

function staffCancellationOperationIdentity(orderId) {
  const referenceId = required(orderId, "orderId", 128);
  const operationKeyHash = hash(`STAFF_CANCEL_FINANCE:${referenceId}`);
  return {
    operationKeyHash,
    operationId: stableId("staff-cancel-finance", operationKeyHash)
  };
}

export const testHooks = Object.freeze({
  dispatch, captureSpecialStart, startOrderAuthoritatively, createManualTripAuthoritatively,
  customerPrivateChatAccess, customerPlaceLookup, customerTripComplaint, announcementList,
  acceptOrderAuthoritatively, dispatchMyOffers, sd1MaxRevealAt,
  createOrderAuthoritatively, completeOrderAuthoritatively, customerFareQuote, customerWriteIdentity,
  activeCustomerTariff, customerQuotePoints, verifyCustomerQuote, reserveCustomerRouteAttempt,
  customerPickupRoadRoute, customerRouteEncode,
  staffUpdateOrderRoute, releaseCustomerStaffOrder,
  supportReadStaff,
  supportReadCustomer,
  markSupportMessagesRead,
  prefixFor,
  customerSearchingCancel, customerOrdersPage, customerProfileUpdate, customerProfileGet,
  publishCustomerAcceptanceGps, customerRideGps, customerRideReceipt, customerRideSos, customerRideStage,
  customerDriverTracking,
  customerPrivateChatAccess,
  yangonDayKey,
  normalizeKpay,
  redeemCodeFor,
  stableId,
  operationHash: (actorId, action, operationKey) => hash(`${actorId}:${action}:${operationKey}`),
  sessionTtlMs: SESSION_TTL_MS,
  finalFreezeScheduledMaintenanceV1: true,
  sessionRetentionTtlMs: SESSION_TTL_MS,
  pushStateRetentionDays: 14,
  boundReservationRetentionDays: 30,
  txTtlSeconds: TX_TTL_SECONDS,
  reportRange,
  reportSummaryUncached, reportTripAnalytics, reportDetails, personalCarryReport,
  reportAccounting,
  reportBucketKey,
  isDirectTransferRecord,
  multiStopChargeUnits,
  multiStopDistanceMeters,
  actorFromSession,
  logoutSession,
  activeUsers,
  staffCancellationChoice,
  staffCancellationCommissionPlan,
  staffCancellationEligibleOrder,
  staffCancellationRequiresFinance,
  staffCancellationDriverMessage,
  staffCancellationOperationIdentity,
  walletAllowsCreateOrAccept,
  previewStaffCancellationFinance,
  cancelOrderWithStaffFinance,
  guideSection,
  guideContentInput,
  guideContentView,
  guideUsageText,
  guideUsageImageMode,
  guideUsageImageInput,
  jpegDimensions,
  financeDepositStatus,
  myFinanceOverview,
  cancellationCompensationRequired,
  cancellationDriverArrivedProof,
});

// CALLMETAXI_WALLET_CREATE_ACCEPT_ONLY_V1
const ORDER_CREATE_ACCEPT_MIN_WALLET_INCLUSIVE = 2000;

function walletAllowsCreateOrAccept(balance) {
  const value = Number(balance);
  return Number.isSafeInteger(value) && value >= ORDER_CREATE_ACCEPT_MIN_WALLET_INCLUSIVE;
}

async function orderActionActorAccount(api, actor) {
  const userId = required(actor?.userId, "actor userId", 32);
  return canonicalActorAccount(api, actor);
}

// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
function customerWalletOrderMinimumKs(){ return 0; }
function normalizeCustomerRequestedVehicleClass(value){
  const v=text(value).trim().toUpperCase();
  if(v==="EV"||v==="FIELDER"||v==="OTHERS")return v;
  throw new ClientError("Vehicle class is invalid",400,"VEHICLE_CLASS_INVALID");
}
function customerWalletStatusForAccount(account){
  if(normalizedRole(account?.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const walletBalance=customerWalletValue(account);
  return {walletBalance,customerTripBalance:walletBalance,minimumKs:0};
}
async function customerWalletStatus(api,actor){
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer") throw new ClientError("Customer account required",403,"CUSTOMER_REQUIRED");
  const walletBalance=customerWalletValue(account);
  return {userId:text(account.userId),walletBalance,customerTripBalance:walletBalance,minimumKs:0};
}

// CALLMETAXI_STRICT_IDS_CUSTOMER_AUTO_V1
const STRICT_ID_COUNTERS = "SystemCounters";
const STRICT_ID_REGISTRATIONS = "RegistrationRequest";
const STRICT_ID_LEASE_MS = 120000;
const STRICT_NUMERIC_MAX = 9998; // 9999 reserved; CALLME_UID_ALLOCATOR_V7_CURSOR_RESERVED_9999
const STRICT_CUSTOMER_MAX = 999;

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
  // CALLME_UID_ALLOCATOR_V7_CURSOR_RESERVED_9999
  // Cursor by immutable $id; never rely on Appwrite's capped `total=5000`.
  const used = new Set();
  const seenDocumentIds = new Set();
  const pageSize = 100;
  let cursor = "";
  for (let pageIndex = 0; pageIndex < 200; pageIndex += 1) {
    const queries = [query("limit", undefined, [pageSize]), query("orderAsc", "$id")];
    if (cursor) queries.push(query("cursorAfter", undefined, [cursor]));
    const page = await api.list(kind === "customer" ? CUSTOMERS : USERS, queries);
    if (!Array.isArray(page?.documents))
      throw new ClientError("User ID scan response malformed", 409, "USER_ID_SCAN_INVALID");
    const documents = page.documents;
    if (documents.length > pageSize)
      throw new ClientError("User ID scan response exceeds page size", 409, "USER_ID_SCAN_INVALID");
    for (const document of documents) {
      const documentId = text(document?.$id).trim();
      if (!documentId || seenDocumentIds.has(documentId))
        throw new ClientError("User ID cursor scan repeated/missing document ID", 409, "USER_ID_SCAN_DUPLICATE");
      seenDocumentIds.add(documentId);
      const n = strictIdentifierNumber(document.userId, kind);
      if (n > 0) used.add(n);
    }
    if (documents.length < pageSize) return used;
    const nextCursor = text(documents.at(-1)?.$id).trim();
    if (!nextCursor || nextCursor === cursor)
      throw new ClientError("User ID cursor did not advance", 409, "USER_ID_SCAN_STALLED");
    cursor = nextCursor;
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
async function strictNumericUserId(api, actor, reserve) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  return strictFirstAvailableIdentifier(api, "numeric", reserve);
}
async function publicCustomerRegister(api, body) {
  const name = required(body.name, "name", 80).trim();
  const phone = required(body.phone, "phone", 20).trim();
  const passcodeProof = required(body.passcodeProof, "passcodeProof", 256).trim();
  if (!/^09\d{7,9}$/.test(phone)) throw new ClientError("Phone Number must start 09 and contain 9 to 11 digits",400,"PHONE_INVALID");
  if (passcodeProof.length < 32) throw new ClientError("Passcode proof is invalid",400,"PASSCODE_PROOF_INVALID");

  for (let attempt=0; attempt<12; attempt+=1) {
    const existingUser = await api.list(USERS,[query("equal","phone",[phone]),query("limit",undefined,[1])]);
    const existingCustomer = await api.list(CUSTOMERS,[query("equal","phone",[phone]),query("limit",undefined,[1])]);
    if (existingCustomer.documents.length>0) throw new ClientError("This phone already has a Customer account",409,"PHONE_ALREADY_REGISTERED");
    if (existingUser.documents.length>0) throw new ClientError("This phone already has an account",409,"PHONE_ALREADY_REGISTERED");

    const allocation=await strictFirstAvailableIdentifier(api,"customer",true);
    const userId=allocation.userId;
    const reservationId=allocation.reservationId;
    const timestamp=Date.now();
    const existingRequest=await api.list(STRICT_ID_REGISTRATIONS,[query("equal","phone",[phone]),query("limit",undefined,[1])]);
    const transaction=await api.createTransaction();
    const transactionId=required(transaction?.$id,"transactionId",128);
    let committed=false;
    try {
      await customerPhoneMutex(api,phone,transactionId);
      const phoneAccounts=await api.list(CUSTOMERS,[query("equal","phone",[phone]),query("limit",undefined,[1])],false,transactionId);
      if((phoneAccounts.documents||[]).length)throw new ClientError("Phone already registered",409,"PHONE_ALREADY_REGISTERED");
      const staffPhone=await api.list(USERS,[query("equal","phone",[phone]),query("limit",undefined,[1])],false,transactionId);
      if((staffPhone.documents||[]).length)throw new ClientError("Phone already registered",409,"PHONE_ALREADY_REGISTERED");
      const originalId=stableId("customer-account",phone);
      const oldIdRow=await api.maybeGet(CUSTOMERS,originalId,transactionId);
      const accountDocumentId=oldIdRow ? stableId("customer-account-reuse",`${phone}:${userId}`) : originalId;
      // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — CUSTOMERACCOUNT_ONLY_REGISTER
      // New Customers are canonical Customer rows only.
      
      await api.create(CUSTOMERS,accountDocumentId,{
        phone,passcode:passcodeProof,role:"Customer",userId,customerId:userId,name,currentDeviceId:"",fcmToken:"",
        bannedUntil:0,walletBalance:0,createdAt:timestamp,updatedAt:timestamp,legacyUserAccountId:""
      },transactionId);
      const requestData={phone,passcode:passcodeProof,name,licenseNo:"",carType:"",carNo:"",township:"",hasCng:false,status:"customer_created",selectedRole:"Customer",userId,requestedAt:timestamp,reviewedAt:timestamp,reviewedBy:"SYSTEM",declineReason:""};
      if (existingRequest.documents.length>0) await api.update(STRICT_ID_REGISTRATIONS,existingRequest.documents[0].$id,requestData,transactionId);
      else await api.create(STRICT_ID_REGISTRATIONS,stableId("customer-registration",phone),requestData,transactionId);
      await api.commit(transactionId); committed=true;
      await strictDeleteReservation(api,reservationId);
      return {userId,role:"Customer",approvalRequired:false,active:true};
    } catch (exception) {
      if (!committed) { try { await api.rollback(transactionId); } catch {} }
      try { await strictDeleteReservation(api,reservationId); } catch {}
      if (exception instanceof AppwriteError && exception.status === 409) continue;
      throw exception;
    }
  }
  throw new ClientError("Customer account allocation is busy; retry",409,"CUSTOMER_ID_RETRY_EXHAUSTED");
}

// CALLMETAXI_CUSTOMER_ACCOUNT_SEPARATION_ROOTFIX_V1
function customerAdminRole(actor){ return normalizedRole(actor?.role); }
function requireCustomerManager(actor){ hasRole(actor,["superadmin","admin","monitor"]); }
function requireCustomerAdmin(actor){ hasRole(actor,["superadmin","admin"]); }

async function customerAdminList(api,actor,body){
  requireCustomerManager(actor);
  const search=text(body?.search).trim().toLowerCase();
  const limit=Math.max(1,Math.min(100,integer(Number(body?.limit||100),"limit",1,100)));
  const offset=Math.max(0,integer(Number(body?.offset||0),"offset",0,1000000));
  const page=await api.list(CUSTOMERS,[query("limit",undefined,[limit]),query("offset",undefined,[offset])]);
  const items=(page.documents||[]).map(d=>({
    documentId:text(d.$id),userId:text(d.userId),name:text(d.name),phone:text(d.phone),
    walletBalance:customerWalletValue(d),bannedUntil:Number(d.bannedUntil||0)
  })).filter(x=>!search||[x.userId,x.name,x.phone].some(v=>text(v).toLowerCase().includes(search)));
  return {items,total:Number(page.total||items.length),limit,offset};
}

async function customerTarget(api,userId){
  return exactlyOne(api,CUSTOMERS,"userId",required(userId,"userId",32));
}

async function customerAdminSetBan(api,actor,body){
  requireCustomerManager(actor);
  const target=await customerTarget(api,body?.userId);
  const bannedUntil=integer(Number(body?.bannedUntil||0),"bannedUntil",0,9007199254740991);
  await api.update(CUSTOMERS,target.$id,{bannedUntil,updatedAt:now()});
  return {userId:text(target.userId),bannedUntil};
}

async function customerAdminResetPassword(api,actor,body){
  requireCustomerManager(actor);
  const target=await customerTarget(api,body?.userId);
  const passcodeProof=required(body?.passcodeProof,"passcodeProof",256).trim();
  if(passcodeProof.length<32) throw new ClientError("Passcode proof is invalid",400,"PASSCODE_PROOF_INVALID");
  await api.update(CUSTOMERS,target.$id,{passcode:passcodeProof,updatedAt:now()});
  // V1 compatibility shadow until runtime-finalize.
  const shadow=await api.maybeGet(USERS,text(target.legacyUserAccountId)||target.$id);
  if(shadow) await api.update(USERS,shadow.$id,{passcode:passcodeProof});
  return {userId:text(target.userId),reset:true};
}

async function customerAdminDelete(api,actor,body){
  requireCustomerAdmin(actor);
  const target=await customerTarget(api,body?.userId);
  const sessions = await api.list(SESSIONS, [query("equal","userId",[text(target.userId)]),query("limit",undefined,[100])]);
  const customerSessions = await api.list(CUSTOMER_SESSIONS, [query("equal","userId",[text(target.userId)]),query("limit",undefined,[100])]);
  for(const session of [...(sessions.documents||[]), ...(customerSessions.documents||[])]){
    try{await api.update(SESSIONS,session.$id,{revoked:true});}catch{}
  }
  const shadowId=text(target.legacyUserAccountId)||text(target.$id);
  const shadow=await api.maybeGet(USERS,shadowId);
  if(shadow) await api.delete(USERS,shadow.$id);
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
      {action:"update",databaseId:DATABASE_ID,collectionId:CUSTOMERS,documentId:fresh.$id,data:{walletBalance:after,updatedAt:ts}},
      {action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,documentId:stableId("customer-direct-ledger",opHash),
       data:{userId:text(fresh.userId),amount,type:"DIRECT_TOPUP",referenceId:opId,balanceAfter:after,timestamp:ts,description:`Staff direct top-up ${amount} Ks`}},
      {action:"create",databaseId:DATABASE_ID,collectionId:FINANCE_OPS,documentId:opId,
       data:financeOperationData({operationKeyHash:opHash,operationType:"CUSTOMER_ADMIN_DIRECT_TOPUP",actor,target:fresh,amount,referenceId:fresh.$id})}
    ]);
    await api.commit(txId);committed=true;
    return {userId:text(fresh.userId),amount,walletBalance:after,duplicate:false};
  }catch(e){if(!committed)try{await api.rollback(txId)}catch{}throw e;}
}

// CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — canonical Customer bank/slip approval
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

async function requireOrderActionWallet(api, actor) {
  // Fresh server-side read. Applies to CREATE/ACCEPT for every role,
  // including SuperAdmin. It must not gate alert delivery or the lifecycle of
  // an order that was already accepted.
  const account = await orderActionActorAccount(api, actor);
  const balance = integer(account.balance || 0, "Driver Wallet balance");
  if (!walletAllowsCreateOrAccept(balance)) {
    throw new ClientError(
      "Driver Wallet balance must be at least 2000 Ks to create or accept an order",
      409,
      "LOW_DRIVER_WALLET_2000"
    );
  }
  return { account, balance };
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
// V1.28 exclusive distance offers use a separate wave namespace so the old
// distance bands and GLOBAL policy retain their existing acceptance behavior.
function sd1SequentialWave(value){ return /^D[1-4]S$/.test(text(value).trim().toUpperCase()); }
function sd1SequentialDeadline(offer){
  const offeredAt=Number(offer?.offeredAt),expiresAt=Number(offer?.expiresAt||0);
  if(Number.isSafeInteger(expiresAt)&&expiresAt>offeredAt&&expiresAt-offeredAt<=60000)return expiresAt;
  return Number.isSafeInteger(offeredAt) && offeredAt>0 ? offeredAt+5000 : 0;
}
async function sd1OfferForActor(api,orderId,actor,transactionId=""){
  const userId=text(actor?.userId).trim();
  if(!userId) throw new ClientError("Driver identity is missing",409,"DISPATCH_IDENTITY_MISSING");
  return api.maybeGet(DISPATCH_OFFERS,sd1OfferId(orderId,userId),transactionId);
}
async function sd1MaxRevealAt(api,orderId,fallback){
  // Do not silently truncate claim visibility at 500 offers. Legacy/global
  // fanout may exceed one page; scan deterministically in bounded pages.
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


// CALLMETAXI_ACCEPTANCE_LOCATION_SERVER_AUTHORITY_V1
const ACCEPT_LOCATION_MAX_AGE_MS = 120000;
const ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS = 30000;

function acceptanceCoordinate(latValue, lngValue, capturedAt = Date.now(), source = "") {
  const lat = Number(latValue), lng = Number(lngValue);
  if (!Number.isFinite(lat) || !Number.isFinite(lng)) return null;
  if (lat < -90 || lat > 90 || lng < -180 || lng > 180) return null;
  if (lat === 0 && lng === 0) return null;
  return { lat, lng, capturedAt: Number(capturedAt || Date.now()), source: text(source) };
}

function acceptanceLocationFromBody(body) {
  if (body?.acceptanceFixAt !== undefined) {
    const at = Number(body.acceptanceFixAt), age = now() - at;
    if (!Number.isSafeInteger(at) || age < -30000 || age > 120000) return null;
    return acceptanceCoordinate(body?.acceptanceLat, body?.acceptanceLng, at, "CLIENT_GPS_FIX");
  }
  return acceptanceCoordinate(body?.acceptanceLat, body?.acceptanceLng, Date.now(), "CLIENT_FALLBACK");
}

async function freshAcceptanceLocationFromPresence(api, phoneValue) {
  const phone = text(phoneValue).trim();
  if (!phone) return null;
  try {
    const page = await api.list(ACTIVE_LOCATIONS, [
      query("equal", "phone", [phone]), query("limit", undefined, [100])
    ]);
    const nowMs = Date.now();
    const rows = (page.documents || []).map(row => {
      const updatedAt = Number(row?.lastUpdated || 0);
      if (!Number.isFinite(updatedAt) || updatedAt <= 0) return null;
      if (updatedAt > nowMs + ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS) return null;
      if (nowMs - updatedAt > ACCEPT_LOCATION_MAX_AGE_MS) return null;
      return acceptanceCoordinate(row?.lat, row?.lng, updatedAt, "ACTIVE_DRIVER_LOCATION");
    }).filter(Boolean).sort((a,b)=>Number(b.capturedAt||0)-Number(a.capturedAt||0));
    return rows[0] || null;
  } catch { return null; }
}

function acceptanceNoticeDocumentId(orderId) {
  return `accepted_${hash(text(orderId)).slice(0, 24)}`;
}

function acceptanceDisplayId(order, orderId) {
  return text(order?.orderDisplayIdV2).trim() ||
    text(order?.visibleOrderId).trim() || text(order?.displayId).trim() ||
    text(orderId).trim();
}

function acceptanceNoticeData(order, orderId, winnerUserId, winnerPhone, location, eventAt = Date.now()) {
  const displayId = acceptanceDisplayId(order, orderId);
  const creatorPhone = text(order?.createdBy).trim();
  const valid = location && acceptanceCoordinate(location.lat, location.lng, location.capturedAt, location.source);
  const suffix = valid ? `|${valid.lat}|${valid.lng}` : "";
  const message = `ACCEPT_NOTI_V4|${displayId}|${text(winnerUserId).trim()}|${text(winnerPhone).trim()}|${text(orderId).trim()}|${creatorPhone}${suffix}`;
  const documentId = acceptanceNoticeDocumentId(orderId);
  return { documentId, data: {
    customId:documentId, chatCategory:"system_notifications", channelId:"global",
    senderId:"system", senderName:"System", senderPhone:"Admin", senderRole:"System",
    text:message, message, imageBase64:"", audioBase64:"",
    timestamp:Number(eventAt||Date.now()), isRead:false, type:"silent"
  }};
}

async function publishAcceptanceNoticeAuthoritatively(api, order, orderId, winnerUserId, winnerPhone, location, eventAt) {
  // CALLMETAXI_ACCEPT_NOTICE_AUTHORITY_RELIABILITY_V1
  const notice = acceptanceNoticeData(order, orderId, winnerUserId, winnerPhone, location, eventAt);
  let lastError = null;

  for (let attempt = 1; attempt <= 4; attempt++) {
    try {
      const existing = await api.maybeGet(CHATS, notice.documentId);
      if (existing) {
        await api.update(CHATS, notice.documentId, notice.data);
        return true;
      }

      try {
        await api.create(CHATS, notice.documentId, notice.data);
        return true;
      } catch (exception) {
        if (exception instanceof AppwriteError && exception.status === 409) {
          await api.update(CHATS, notice.documentId, notice.data);
          return true;
        }
        throw exception;
      }
    } catch (exception) {
      lastError = exception;
      if (attempt < 4) {
        await new Promise(resolve => setTimeout(resolve, 120 * attempt));
      }
    }
  }

  throw lastError || new Error(`Acceptance notice publish failed for ${text(orderId)}`);
}

async function acceptOrderAuthoritatively(api, actor, body) {
  // CALLMETAXI_F5C1_ATOMIC_ACCEPT_V1
  // Fresh authoritative wallet gate for every role remains mandatory.
  await requireOrderActionWallet(api, actor);

  const orderId = required(body.orderId, "orderId", 128);
  const driverName =
    text(body.driverName).trim() ||
    text(actor?.name).trim() ||
    text(actor?.userId).trim() ||
    "Driver";
  const carNo = text(body.carNo).trim();

  // CALLMETAXI_ACCEPTANCE_LOCATION_SERVER_AUTHORITY_V1
  const acceptanceLocation =
    await freshAcceptanceLocationFromPresence(api, actor?.phone) ||
    acceptanceLocationFromBody(body);


  // CALLMETAXI_FUTURE_ACCEPT_LOCATION_REQUIRED_V1
  if(!acceptanceLocation){
    throw new ClientError(
      "Acceptance location is required. Enable GPS/Location and retry.",
      409,
      "ACCEPTANCE_LOCATION_REQUIRED"
    );
  }
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    // Transaction-scoped read is required for single-winner conflict detection.
    let order = await api.get(ORDERS, orderId, transactionId);
    let sequentialDeadline=0;

    if (order?.isLocked === true) {
      throw new ClientError(
        "Order is locked by its creator",
        409,
        "ORDER_LOCKED"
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
    if(smartType!=="LEGACY"){
      const excluded=new Set(Array.isArray(order?.excludedDriverIds)?order.excludedDriverIds.map(v=>text(v).trim()).filter(Boolean):[]);
      if(excluded.has(text(actor?.userId).trim())||excluded.has(text(actor?.phone).trim()))
        throw new ClientError("Driver is excluded",403,"DISPATCH_EXCLUDED");

      let offer=await sd1OfferForActor(api,orderId,actor,transactionId);
      const sequential=smartType==="DISTANCE" &&
        (sd1SequentialWave(order.dispatchWave)||sd1SequentialWave(offer?.wave));
      if(sequential){
        // Appwrite fences staged writes, not read-only documents. Immutable
        // guards are staged before rereading so cancellation/expiration before
        // the guards is visible, and later changes conflict at commit.
        await api.update(ORDERS,orderId,{dispatchRevision:1},transactionId);
        if(!offer) throw new ClientError("Order was not offered to this driver",403,"DISPATCH_NOT_OFFERED");
        await api.update(DISPATCH_OFFERS,offer.$id,{orderId:text(offer.orderId)},transactionId);
        order=await api.get(ORDERS,orderId,transactionId);
        offer=await sd1OfferForActor(api,orderId,actor,transactionId);
        if(order?.isLocked===true) throw new ClientError("Order is locked by its creator",409,"ORDER_LOCKED");
        if(order?.iceOrder===true) throw new ClientError("Order is frozen",409,"ORDER_FROZEN");
        if(!lifecycleAcceptableStatus(order?.status)||order?.dispatchHasClaim===true)
          throw new ClientError("Order is no longer available",409,"ORDER_NOT_AVAILABLE");
        const freshExcluded=new Set(Array.isArray(order?.excludedDriverIds)?order.excludedDriverIds.map(v=>text(v).trim()).filter(Boolean):[]);
        if(freshExcluded.has(text(actor?.userId).trim())||freshExcluded.has(text(actor?.phone).trim()))
          throw new ClientError("Driver is excluded",403,"DISPATCH_EXCLUDED");
        if(!offer || text(offer.status).toUpperCase()!=="OFFERED" ||
          text(offer.orderId)!==orderId || text(offer.userId).trim()!==text(actor?.userId).trim() ||
          sd1DispatchType(order)!=="DISTANCE" || !sd1SequentialWave(offer.wave) ||
          text(order.dispatchWave).toUpperCase()!==text(offer.wave).toUpperCase() ||
          Number(order.dispatchStartedAt)!==Number(offer.offeredAt))
          throw new ClientError("Order was not offered to this driver",403,"DISPATCH_NOT_OFFERED");
        sequentialDeadline=sd1SequentialDeadline(offer);
        if(!sequentialDeadline || Date.now()<Number(offer.offeredAt) || Date.now()>=sequentialDeadline)
          throw new ClientError("Offer has expired",409,"DISPATCH_OFFER_EXPIRED");
      }else{
        if(!offer || text(offer.status).toUpperCase()!=="OFFERED")
          throw new ClientError("Order was not offered to this driver",403,"DISPATCH_NOT_OFFERED");
        if(Date.now()<Number(offer.acceptNotBefore||0))
          throw new ClientError("Accept is still locked",409,"ACCEPT_LOCKED");
      }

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
        published:false,
        acceptanceLat:Number(acceptanceLocation?.lat||0),
        acceptanceLng:Number(acceptanceLocation?.lng||0),
        acceptanceLocationAt:Number(acceptanceLocation?.capturedAt||0)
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

    if(sequentialDeadline && Date.now()>=sequentialDeadline)
      throw new ClientError("Offer has expired",409,"DISPATCH_OFFER_EXPIRED");
    try {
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
    // GPS publication follows the committed winner; it never changes acceptance
    // success or exposes a losing contender's fix.
    try { await publishCustomerAcceptanceGps(api, actor, finalOrder, acceptanceLocation, body); } catch {}

    // CALLMETAXI_ACCEPTANCE_LOCATION_SERVER_AUTHORITY_V1
    let acceptanceNoticePublished=false;
    const acceptanceNoticeDeferred=sd1DispatchType(finalOrder)!=="LEGACY";
    if(!acceptanceNoticeDeferred){
      try{
        acceptanceNoticePublished=await publishAcceptanceNoticeAuthoritatively(
          api,finalOrder,orderId,actor?.userId,actor?.phone,acceptanceLocation,Date.now()
        );
      }catch{}
    }

    return {
      orderId,
      status: sd1DispatchType(finalOrder)==="LEGACY" ? "accepted" : "claimed",
      acceptedBy:text(actor?.phone),
      acceptedById:text(actor?.userId),
      acceptedByName:driverName,
      carNo,
      dispatchType:sd1DispatchType(finalOrder),
      revealAt:Number(finalOrder?.dispatchClaimRevealAt||0),
      acceptanceNoticePublished,
      acceptanceNoticeDeferred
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
async function connectedOrderActorState(api, actor, transactionId = null) {
  const accountLookup = await orderActionActorAccount(api, actor);
  const account = transactionId
    ? await api.get(USERS, accountLookup.$id, transactionId)
    : accountLookup;

  const rawConnectedOrderId = text(account?.connectedOrderId).trim();
  let connectedOrderId = rawConnectedOrderId;
  let scheduledConnectedOrderId = "";

  // Scheduled / pre-booked Orders are deliberately NON-LOCKING.  A stale
  // connectedOrderId written by an older deployment must not block normal App
  // Orders, a new manual trip, the start chooser, or another Private Chat.
  if (rawConnectedOrderId) {
    try {
      const connectedOrder = transactionId
        ? await api.get(ORDERS, rawConnectedOrderId, transactionId)
        : await api.get(ORDERS, rawConnectedOrderId);
      if (connectedOrder?.isScheduled === true) {
        connectedOrderId = "";
        scheduledConnectedOrderId = rawConnectedOrderId;
      }
    } catch (exception) {
      // Preserve the existing fail-closed behavior for an unreadable/missing
      // referenced order; only a positively identified scheduled Order is free.
    }
  }

  return {
    accountDocumentId: required(accountLookup?.$id, "accountDocumentId", 128),
    connectedOrderId,
    rawConnectedOrderId,
    scheduledConnectedOrderId,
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
  const state = await connectedOrderActorState(api, actor);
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
  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    const status = normalized(order?.status);

    if (!lifecycleOrderAcceptedByActor(order, actor)) {
      throw new ClientError(
        "Order belongs to another driver",
        403,
        "ORDER_DRIVER_MISMATCH"
      );
    }

    // MINGALARPAR_F1C_APP_ONLY_UNTIL_START_V3
    // Once this App Order has STARTED, phone contact remains available but it
    // must never re-acquire connectedOrderId. START is the exact unlock point.
    if (status === "in_progress") {
      try { await api.rollback(transactionId); } catch {}
      return {
        orderId,
        connectedOrderId: "",
        lockAcquired: false,
        startReleased: true,
        status
      };
    }

    if (!new Set(["accepted", "assigned", "active"]).has(status)) {
      throw new ClientError(
        "Order cannot be connected from its current state",
        409,
        "CONNECTED_ORDER_STATE_INVALID"
      );
    }

    const state = await connectedOrderActorState(api, actor, transactionId);

    // MINGALARPAR_SCHEDULED_ORDER_CONNECTION_FREE_V1
    // A scheduled/pre-booked Order may still record/display the normal
    // "Customer နှင့် ချိတ်ဆက်နေပါသည်" Private Chat event, but it never owns
    // connectedOrderId and therefore never locks normal App Orders or hand-hail.
    // A normal connected Order still remains authoritative and can block this
    // operation exactly as before.
    if (order?.isScheduled === true) {
      if (state.connectedOrderId && state.connectedOrderId !== orderId) {
        throw new ClientError(
          "Another App Order is already connected",
          409,
          "CONNECTED_ORDER_CONFLICT"
        );
      }

      if (state.scheduledConnectedOrderId) {
        await api.update(
          USERS,
          state.accountDocumentId,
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
      } else {
        try { await api.rollback(transactionId); } catch {}
      }

      return {
        orderId,
        connectedOrderId: "",
        lockAcquired: false,
        scheduledOrderConnectionFree: true,
        scheduledLockReleased: Boolean(state.scheduledConnectedOrderId),
        status
      };
    }

    if (state.connectedOrderId && state.connectedOrderId !== orderId) {
      throw new ClientError(
        "Another App Order is already connected",
        409,
        "CONNECTED_ORDER_CONFLICT"
      );
    }

    await api.update(
      USERS,
      state.accountDocumentId,
      { connectedOrderId: orderId },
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
      connectedOrderId: orderId,
      lockAcquired: true,
      scheduledOrderConnectionFree: false,
      departureReleased: false,
      status
    };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

async function captureSpecialStart(api,actor,order,timeMs,transactionId,clientVersion) {
  if(order.specialPricingJson) return order.specialPricingJson;
  if(order.isDongOrder===true) return ""; // fixed price already frozen at booking
  const type=order.isManualTrip===true?"MANUAL":order.customerPortalOrder===true?"CUSTOMER":"APP";
  const config=await readSpecialSettingsInternal(api,transactionId);
  const addition=specialPriceAt(config.sessions,type,timeMs,config.revision);
  if(clientVersion!==1) {
    if(addition.amountKs>0) throw new SpecialPriceError("Update app before starting a special-price trip","SPECIAL_PRICE_CLIENT_UPGRADE_REQUIRED",409);
    return "";
  }
  const current=await customerTariff(api,timeMs,transactionId);
  return JSON.stringify(captureStartPricing({startFare:current.originalTariff.startFare,ratePerKm:current.originalTariff.ratePerKm,waitingRatePerMinute:current.settings.waitingRatePerMin},config,type,timeMs));
}
async function orderStartPricingGet(api,actor,body) {
  const order=await api.get(ORDERS,required(body.orderId,"orderId",128));
  if(!lifecycleOrderAcceptedByActor(order,actor)) throw new ClientError("Order belongs to another driver",403,"ORDER_DRIVER_MISMATCH");
  return {specialPricingJson:text(order.specialPricingJson)};
}

async function startOrderAuthoritatively(api, actor, body) {
  // CALLMETAXI_F5D1_START_TX_V1
  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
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

    const specialPricingJson=duplicate?text(order.specialPricingJson):await captureSpecialStart(api,actor,order,Date.now(),transactionId,body.specialPriceClientVersion);
    // Even an idempotent in_progress retry stages the same value so commit
    // still detects a concurrent state change after our transaction read.
    await api.update(
      ORDERS,
      orderId,
      { status: "in_progress", ...(!duplicate && specialPricingJson ? {specialPricingJson} : {}) },
      transactionId
    );

    // MINGALARPAR_F1C_START_RELEASES_CONNECTION_V3
    // START is the exact unlock point. A blank no-op write on a normal START
    // also serializes START vs CONNECT races on the same UserAccount row.
    if (!duplicate || connectionState.connectedOrderId === orderId) {
      await api.update(
        USERS,
        connectionState.accountDocumentId,
        {
          connectedOrderId:
            connectionState.connectedOrderId === orderId
              ? ""
              : connectionState.connectedOrderId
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

    return { orderId, status: "in_progress", duplicate, specialPricingJson };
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

  // CALLMETAXI_WALLET_CREATE_ACCEPT_ONLY_V1
  // Only a genuinely new manual trip is wallet-gated. A retry may recover an
  // already-created trip even when its driver's balance changed afterwards.
  const existingBeforeCreateGate = await api.maybeGet(ORDERS, orderDocumentId);
  if (!existingBeforeCreateGate) await requireOrderActionWallet(api, actor);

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

  const existing = existingBeforeCreateGate;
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
      specialPricingJson:text(recovered?.specialPricingJson),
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

      const specialPricingJson=await captureSpecialStart(api,actor,data,now,connectionGuardTransactionId,body.specialPriceClientVersion);
      if(specialPricingJson)data.specialPricingJson=specialPricingJson;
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
    specialPricingJson:text(finalOrder?.specialPricingJson),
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
  // CALLMETAXI_FROZEN_CANCELLED_UNIFIED_V1_1
  // Compatibility action name retained during rollout. This path NEVER applies cancellation fees.
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(
    api,
    orderId,
    async (order, transactionId) => {
      requireCreatorOrStaff(actor, order);
      const status = normalized(order?.status);
      if (status === "completed") {
        throw new ClientError(
          "Completed orders cannot be cancelled",
          409,
          "ORDER_CANCEL_STATE_INVALID"
        );
      }
      const duplicate = status === "cancelled" && order?.iceOrder !== true;
      await api.update(
        ORDERS,
        orderId,
        { status: "cancelled", iceOrder: false },
        transactionId
      );
      return {
        orderId,
        status: "cancelled",
        iceOrder: false,
        duplicate,
        cancellationMode: "NO_FEE_LEGACY_FREEZE_COMPAT"
      };
    },
    "ORDER_CANCEL_STATE_CHANGED"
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
      const extra={};
      if(order.customerPortalOrder===true && sd1SequentialWave(order.dispatchWave)) {
        const offer=await sd1OfferForActor(api,orderId,actor,transactionId);
        if(offer&&text(offer.status).toUpperCase()==="OFFERED"&&text(offer.wave)===text(order.dispatchWave)&&Number(offer.offeredAt)===Number(order.dispatchStartedAt)) {
          await api.update(DISPATCH_OFFERS,offer.$id,{status:"DECLINED"},transactionId);
          extra.dispatchStartedAt=Date.now()-validateCustomerOfferTimeout(order.customerOfferTimeoutSeconds??10)*1000;
        }
      }
      await api.update(ORDERS,orderId,{excludedDriverIds:[...excluded],...extra},transactionId);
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
      const canonicalStatus = newStatus === "frozen" ? "cancelled" : newStatus;
      const patch = canonicalStatus === "cancelled"
        ? { status: "cancelled", iceOrder: false }
        : { status: canonicalStatus };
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

// CALLMETAXI_CUSTOMER_DEDICATED_RUNTIME_CUTOVER_V1_2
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

async function createOrderAuthoritatively(api, actor, body) {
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
    if (customerPortalOrder) { if(normalizedRole(actorAccount.role)!=="customer") throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED"); }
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
    customerPoints = customerQuotePoints({orderDocumentId,dispatchType:supplied.dispatchType ?? "GLOBAL",pickupLat:supplied.pickupLat,pickupLng:supplied.pickupLng,dropoffLat:supplied.dropoffLat,dropoffLng:supplied.dropoffLng});
    if(!customerBookingHasDetails({destination:customerPoints.dropoffLat !== undefined,note:supplied.customerNote,audioUrl:supplied.audioBase64,audioDurationMs:supplied.audioDurationMs}))
      throw new ClientError("Destination, note or completed voice recording required",400,"CUSTOMER_BOOKING_DETAILS_REQUIRED");
    customerPricing = await customerTariff(api);
    const snapshot = customerPoints.dropoffLat !== undefined || body.quoteToken ? verifyCustomerQuote(body.quoteToken,actor,customerPoints,customerPricing.tariff) : null;
    if (customerPoints.dropoffLat !== undefined) customerFare = snapshot;
  }
  const isDongOrder = customerPortalOrder ? !!customerFare : supplied.isDongOrder === true;
  const dispatchRevision=customerPortalOrder || Number(supplied.dispatchRevision||0)===1 ? 1 : 0;
  const dispatchType=customerPortalOrder ? (isDongOrder ? "DISTANCE" : "GLOBAL") : dispatchRevision===1 ? required(supplied.dispatchType||"GLOBAL","dispatchType",16).toUpperCase() : "LEGACY";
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
    customerName: customerPortalOrder ? text(actorAccount.name || actorAccount.driverName || "Customer").trim().slice(0,80) : text(supplied.customerName),
    pickupAddress: text(supplied.pickupAddress),
    dropoffAddress: text(supplied.dropoffAddress),
    mapLink: text(supplied.mapLink),
    // CALLMETAXI_G2B_HIDDEN_RIDEORDER_LINKS_V1
    pickupMapLink: customerPortalOrder ? customerCoordinateLink(customerPoints.pickupLat,customerPoints.pickupLng) : text(supplied.pickupMapLink).slice(0, 1000),
    dropoffMapLink: customerPortalOrder && customerFare ? customerCoordinateLink(customerPoints.dropoffLat,customerPoints.dropoffLng) : text(supplied.dropoffMapLink).slice(0, 1000),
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
    alertRequestedAt: f5e1cTimestampMs(supplied.alertRequestedAt, "alertRequestedAt"),
    alertExpiresAt: f5e1cTimestampMs(supplied.alertExpiresAt, "alertExpiresAt"),
    scheduledReminderSentAt: f5e1cTimestampMs(supplied.scheduledReminderSentAt, "scheduledReminderSentAt"),
    dispatchRevision,
    dispatchType,
    dispatchCenterLat: dispatchType==="DISTANCE" ? (customerPortalOrder ? customerPoints.pickupLat : Number(supplied.dispatchCenterLat)) : 0,
    dispatchCenterLng: dispatchType==="DISTANCE" ? (customerPortalOrder ? customerPoints.pickupLng : Number(supplied.dispatchCenterLng)) : 0,
    dispatchCenterName:text(customerPortalOrder ? supplied.pickupAddress : supplied.dispatchCenterName).slice(0,255),
    dispatchCenterSource:customerPortalOrder ? "CUSTOMER_PICKUP" : text(supplied.dispatchCenterSource).slice(0,32),
    dispatchCenterRef:customerPortalOrder ? customerCoordinateLink(customerPoints.pickupLat,customerPoints.pickupLng) : text(supplied.dispatchCenterRef).slice(0,1000),
    dispatchStartedAt:dispatchRevision===1 ? f5e1cTimestampMs(supplied.dispatchStartedAt||rawTimestamp,"dispatchStartedAt") : 0,
    dispatchWave: customerPortalOrder && !isDongOrder ? "STAFF" : "",
    dispatchHasClaim:false,
    customerPortalOrder,
    paymentMethod:"CASH",
    customerNote:customerPortalOrder ? text(supplied.customerNote).trim().slice(0,1000) : "",
    requestedVehicleClass:customerPortalOrder ? normalizeCustomerRequestedVehicleClass(supplied.requestedVehicleClass||"OTHERS") : "OTHERS",
    dispatchClaimRevealAt:0,
    audioDurationMs:dispatchRevision===1 ? integer(Number(supplied.audioDurationMs||0),"audioDurationMs",0,120000) : 0,
    orderDisplayIdV2: displayId,
    orderIdSchemeVersion: 2
  };

  try {
    if (customerPortalOrder) {
      const tx = await api.createTransaction();
      try {
        await customerWriteIdentity(api,actor,tx.$id);
        const latest = await customerTariff(api,now(),tx.$id);
        if (customerPoints.dropoffLat !== undefined || body.quoteToken) verifyCustomerQuote(body.quoteToken,actor,customerPoints,latest.tariff);
        if(isDongOrder)data.specialPricingJson=JSON.stringify(latest.tariff.startCapture);
        data.adminOrderCommission = latest.tariff.adminCommissionKs;
        data.appCommission = integer(latest.settings.appCommission ?? 0,"appCommission");
        data.customerOfferTimeoutSeconds=(await readSpecialSettingsInternal(api,tx.$id)).customerOfferTimeoutSeconds;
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

// CALLMETAXI_STAFF_CANCEL_FINANCE_ATOMIC_V1
function requireStaffCancellationOrder(order) {
  if (order?.isManualTrip === true) {
    throw new ClientError("Manual trips do not use staff cancellation finance", 409, "STAFF_CANCEL_MANUAL_ORDER");
  }
  if (!STAFF_CANCEL_ACTIVE_STATES.has(normalized(order?.status))) {
    throw new ClientError("Order is not active and accepted", 409, "STAFF_CANCEL_STATE_INVALID");
  }
  if (!text(order?.acceptedById).trim() && !text(order?.acceptedBy).trim()) {
    throw new ClientError("Accepted driver is missing", 409, "STAFF_CANCEL_DRIVER_MISSING");
  }
}

async function staffCancellationDriver(api, order, transactionId = "") {
  const candidates = [
    ["userId", text(order?.acceptedById).trim()],
    ["phone", text(order?.acceptedBy).trim()]
  ];
  for (const [field, value] of candidates) {
    if (!value) continue;
    const result = await api.list(
      USERS,
      [query("equal", field, [value]), query("limit", undefined, [2])],
      false,
      transactionId
    );
    if (result.documents.length === 1) return result.documents[0];
    if (result.documents.length > 1) {
      throw new ClientError("Accepted driver identity is ambiguous", 409, "STAFF_CANCEL_DRIVER_AMBIGUOUS");
    }
  }
  throw new ClientError("Accepted driver account was not found", 409, "STAFF_CANCEL_DRIVER_NOT_FOUND");
}

async function staffCancellationSettings(api, transactionId = "") {
  const result = await api.list(
    SETTINGS,
    [query("limit", undefined, [2])],
    false,
    transactionId
  );
  if (result.documents.length !== 1) {
    throw new ClientError("AppSettings must have one document", 409, "SETTINGS_INVALID");
  }
  return result.documents[0];
}

function staffCancellationResultFromOperation(operation, duplicate = true) {
  const choice = staffCancellationChoice(operation?.errorCode);
  const amount = integer(Number(operation?.amount || 0), "staff cancellation amount");
  return {
    orderId: text(operation?.referenceId).trim(),
    status: "cancelled",
    choice,
    amount,
    walletDelta: choice === STAFF_CANCEL_NO_FEE ? 0 : (choice === STAFF_CANCEL_COMPENSATE ? amount : -amount),
    duplicate
  };
}

async function previewStaffCancellationFinance(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get(ORDERS, orderId);
  requireStaffCancellationOrder(order);
  const driver = await staffCancellationDriver(api, order);
  const settings = await staffCancellationSettings(api);
  const plan = staffCancellationCommissionPlan(settings);
  return {
    orderId,
    displayId: staffCancellationDisplayId(order, orderId),
    driverUserId: text(driver?.userId).trim(),
    driverName: text(order?.acceptedByName).trim() || text(driver?.driverName).trim() || text(driver?.userId).trim(),
    compensationAmount: STAFF_CANCEL_COMPENSATION_KS,
    ...plan
  };
}

function staffCancellationChatData(documentId, channelId, message, timestamp, noFee = false) {
  return {
    customId: documentId,
    chatCategory: "support_chats",
    channelId,
    senderId: "system",
    senderName: "CallMeTaxi System",
    senderPhone: "System",
    senderRole: "System",
    text: message,
    message: "",
    imageBase64: "",
    audioBase64: "",
    type: noFee ? "system" : "money_sound",
    isRead: false,
    timestamp
  };
}

async function cancelOrderWithStaffFinance(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId = required(body.orderId, "orderId", 128);
  const choice = staffCancellationChoice(body.financeChoice);
  const identity = staffCancellationOperationIdentity(orderId);
  const alreadyCompleted = await completedOperation(api, identity.operationId);
  if (alreadyCompleted) return staffCancellationResultFromOperation(alreadyCompleted, true);

  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let transactionClosed = false;

  try {
    const inTransactionOperation = await api.maybeGet(FINANCE_OPS, identity.operationId, transactionId);
    if (inTransactionOperation) {
      if (normalized(inTransactionOperation.status) !== "completed") {
        throw new ClientError("Cancellation finance operation is incomplete", 409, "STAFF_CANCEL_OPERATION_INCOMPLETE");
      }
      await api.rollback(transactionId);
      transactionClosed = true;
      return staffCancellationResultFromOperation(inTransactionOperation, true);
    }

    const order = await api.get(ORDERS, orderId, transactionId);
    requireStaffCancellationOrder(order);
    const driver = await staffCancellationDriver(api, order, transactionId);
    const driverUserId = required(driver?.userId, "accepted driver userId", 32);
    const driverPhone = required(
      text(order?.acceptedBy).trim() || text(driver?.phone).trim(),
      "accepted driver phone",
      32
    );
    const noFee = choice === STAFF_CANCEL_NO_FEE;
    // NO_FEE does not depend on wallet validity or Price Settings.
    const currentBalance = noFee ? 0 : Number(driver?.balance ?? 0);
    if (!Number.isSafeInteger(currentBalance) || currentBalance < -MAX_KS || currentBalance > MAX_KS) {
      throw new ClientError("Driver Wallet balance is invalid", 409, "STAFF_CANCEL_BALANCE_INVALID");
    }

    let amount = noFee ? 0 : STAFF_CANCEL_COMPENSATION_KS;
    let appCommission = 0;
    let adminCommission = 0;
    let settings = null;
    if (choice === STAFF_CANCEL_DEDUCT) {
      settings = await staffCancellationSettings(api, transactionId);
      const plan = staffCancellationCommissionPlan(settings);
      appCommission = plan.appCommission;
      adminCommission = plan.adminCommission;
      amount = plan.deductionAmount;
      const expectedAppCommission = integer(Number(body.expectedAppCommission), "expectedAppCommission");
      const expectedAdminCommission = integer(Number(body.expectedAdminCommission), "expectedAdminCommission");
      if (expectedAppCommission !== appCommission || expectedAdminCommission !== adminCommission) {
        throw new ClientError(
          "Price Settings changed. Review the latest commission amount and confirm again.",
          409,
          "STAFF_CANCEL_SETTINGS_CHANGED"
        );
      }
    }

    const walletDelta = noFee ? 0 : (choice === STAFF_CANCEL_COMPENSATE ? amount : -amount);
    const newBalance = currentBalance + walletDelta;
    if (!Number.isSafeInteger(newBalance) || newBalance < -MAX_KS || newBalance > MAX_KS) {
      throw new ClientError("Driver Wallet result is outside the supported range", 409, "STAFF_CANCEL_BALANCE_LIMIT");
    }

    const timestamp = now();
    const displayId = staffCancellationDisplayId(order, orderId);
    const driverName = text(order?.acceptedByName).trim() ||
      text(driver?.driverName).trim() ||
      driverUserId;
    const walletHistoryId = stableId("staff-cancel-wallet", identity.operationKeyHash);
    const messageId = stableId("staff-cancel-message", identity.operationKeyHash);
    const message = staffCancellationDriverMessage(choice, displayId);

    const driverUpdate = noFee ? {} : { balance: newBalance };
    if (text(driver?.connectedOrderId).trim() === orderId) {
      driverUpdate.connectedOrderId = "";
    }
    if (Object.keys(driverUpdate).length > 0) {
      await api.update(USERS, required(driver?.$id, "accepted driver accountId", 128),
        driverUpdate, transactionId);
    }

    if (amount > 0) {
      const description = choice === STAFF_CANCEL_COMPENSATE
        ? `Staff cancellation compensation for Order ${displayId}`
        : `App Commission ${appCommission} Ks + Admin Commission ${adminCommission} Ks for cancelled Order ${displayId}`;
      await api.create(
        WALLET_HISTORY,
        walletHistoryId,
        {
          userId: driverUserId,
          amount: walletDelta,
          type: choice === STAFF_CANCEL_COMPENSATE
            ? "cancel_fee_credit"
            : "commission_deduct",
          description,
          timestamp
        },
        transactionId
      );
    }

    if (choice === STAFF_CANCEL_DEDUCT && settings?.adminCommissionEnabled === true && adminCommission > 0) {
      const adminAccount = await api.get(ADMIN_ACCOUNT, "global", transactionId);
      const adminBalance = integer(Number(adminAccount?.balance || 0), "Admin Commission balance");
      const lifetimeEarned = integer(Number(adminAccount?.lifetimeEarned || 0), "Admin Commission lifetimeEarned");
      const lifetimeCleared = integer(Number(adminAccount?.lifetimeCleared || 0), "Admin Commission lifetimeCleared");
      if (adminBalance + adminCommission > MAX_KS || lifetimeEarned + adminCommission > MAX_KS) {
        throw new ClientError("Admin Commission balance exceeds the supported limit", 409, "STAFF_CANCEL_ADMIN_LIMIT");
      }
      await api.create(
        ADMIN_LEDGER,
        stableId("admin-commission-ledger", `staff-cancel:${orderId}`),
        {
          tripId: orderId,
          visibleOrderId: text(order?.visibleOrderId).trim() || displayId,
          orderDisplayIdV2: text(order?.orderDisplayIdV2).trim(),
          amount: adminCommission,
          driverAccountId: required(driver?.$id, "accepted driver accountId", 128),
          driverId: driverUserId,
          driverName,
          timestamp,
          source: "APP",
          settlementVersion: "STAFF_CANCEL_FINANCE_V1",
          operationKeyHash: identity.operationKeyHash
        },
        transactionId
      );
      await api.update(
        ADMIN_ACCOUNT,
        "global",
        {
          balance: adminBalance + adminCommission,
          lifetimeEarned: lifetimeEarned + adminCommission,
          lifetimeCleared,
          updatedAt: timestamp,
          lastLedgerAt: timestamp
        },
        transactionId
      );
    }

    await api.create(
      CHATS,
      messageId,
      staffCancellationChatData(messageId, driverPhone, message, timestamp, noFee),
      transactionId
    );
    await api.update(ORDERS, orderId, { status: "cancelled", iceOrder: false }, transactionId);
    await api.create(
      FINANCE_OPS,
      identity.operationId,
      financeOperationData({
        operationKeyHash: identity.operationKeyHash,
        operationType: "STAFF_CANCEL_FINANCE",
        actor,
        target: driver,
        amount,
        referenceId: orderId,
        errorCode: choice
      }),
      transactionId
    );

    await api.commit(transactionId);
    transactionClosed = true;
    return {
      orderId,
      status: "cancelled",
      choice,
      amount,
      appCommission,
      adminCommission,
      walletDelta,
      duplicate: false
    };
  } catch (exception) {
    if (!transactionClosed) {
      try { await api.rollback(transactionId); } catch {}
      transactionClosed = true;
    }
    const raced = await completedOperation(api, identity.operationId);
    if (raced) return staffCancellationResultFromOperation(raced, true);
    if (exception instanceof AppwriteError && exception.status === 409) {
      throw new ClientError("Order or Wallet changed while cancelling. Please retry.", 409, "STAFF_CANCEL_STATE_CHANGED");
    }
    throw exception;
  } finally {
    if (!transactionClosed) {
      try { await api.rollback(transactionId); } catch {}
    }
  }
}

// CALLMETAXI_CREATOR_CANCEL_ICE_UNIFY_V1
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

async function cancelOrderAuthoritatively(api, actor, body) {
  if (normalizedRole(actor?.role) === "customer") return customerSearchingCancel(api, actor, body);
  const orderId = required(body.orderId, "orderId", 128);
  const transaction = await api.createTransaction();
  const transactionId = required(transaction?.$id, "transactionId", 128);
  let committed = false;

  try {
    const order = await api.get(ORDERS, orderId, transactionId);
    requireCreatorOrStaff(actor, order);
    const status = normalized(order?.status);

    if (status === "cancelled") {
      try { await api.rollback(transactionId); } catch {}
      return { orderId, status: "cancelled", duplicate: true, feeCredited: false };
    }
    if (status === "completed") {
      throw new ClientError("Completed orders cannot be cancelled", 409, "ORDER_CANCEL_STATE_INVALID");
    }

    // Staff must use the choice-bound atomic endpoint for an accepted App
    // Order. This blocks older or tampered clients from bypassing the wallet
    // action and cancelling through the generic lifecycle endpoint.
    if (staffCancellationRequiresFinance(actor, order)) {
      throw new ClientError(
        "Choose Driver compensation or the live commission deduction before cancelling this accepted App Order",
        409,
        "STAFF_CANCEL_FINANCE_REQUIRED"
      );
    }

    // CALLMETAXI_OPTIONAL_PRESTART_CANCEL_COMPENSATION_V1_3

    const explicitPreStartCompensation = body?.compensateDriver === true;

    const preStartCompensationStatus =

      new Set(["accepted", "assigned", "active"]).has(status);


    if (

      explicitPreStartCompensation &&

      preStartCompensationStatus &&

      !lifecycleCreatorAllowed(actor, order)

    ) {

      throw new ClientError(

        "Only the Order Creator can choose pre-start Driver compensation",

        403,

        "PRESTART_COMPENSATION_CREATOR_ONLY"

      );

    }


    if (

      explicitPreStartCompensation &&

      !preStartCompensationStatus &&

      status !== "in_progress"

    ) {

      throw new ClientError(

        "Driver compensation is not available in this order state",

        409,

        "PRESTART_COMPENSATION_STATE_INVALID"

      );

    }


    const creatorArrivedCompensation =
      status !== "in_progress" &&
      lifecycleCreatorAllowed(actor, order) &&
      text(order?.acceptedById).trim().length > 0
        ? await cancellationDriverArrivedProof(api, orderId, transactionId)
        : false;

    const shouldApplyCancellationCompensation =
      cancellationCompensationRequired(
        status,
        explicitPreStartCompensation,
        creatorArrivedCompensation
      );


    let feeCredited = false;
    let creditedUserId = "";
    if (shouldApplyCancellationCompensation) {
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
        const oldBalance = f5e1cNonnegativeInt(driver?.balance, "Driver Wallet balance");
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
          { balance: creatorOldBalance - 2000 },
          transactionId
        );
        await api.create(
          "WalletHistory",
          creatorHistoryId,
          { userId: creatorId, amount: -2000, type: "cancel_fee_deduct", timestamp },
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
              text: `⚠️ အသိပေးချက်: ${displayOrderId} ပယ်ဖျက်မှုအတွက် Wallet မှ 2000 Ks ဖြတ်တောက်ပါသည်။`,
              type: "money_sound",
              timestamp
            },
            transactionId
          );
        }

        // MINGALARPAR_F1C_CANCEL_RELEASE_V2
        // F1A +2000 remains in the same transaction. Clear the lock only if
        // THIS order owns it; no separate second update to the same document.
        await api.update(
          USERS,
          driver.$id,
          {
            balance: oldBalance + 2000,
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
          { userId: acceptedById, amount: 2000, type: "cancel_fee_credit", timestamp },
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
              text: `✅ အသိပေးချက်: ${displayOrderId} ပယ်ဖျက်မှုအတွက် Wallet သို့ 2000 Ks ဖြည့်သွင်းပေးပါသည်။`,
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

    await api.update(ORDERS, orderId, { status: "cancelled", iceOrder: false }, transactionId);
    try {
      await api.commit(transactionId);
      committed = true;
    } catch (exception) {
      if (exception instanceof AppwriteError && exception.status === 409) {
        throw new ClientError("Order state changed while cancelling", 409, "ORDER_CANCEL_STATE_CHANGED");
      }
      throw exception;
    }

    return { orderId, status: "cancelled", duplicate: false, feeCredited, creditedUserId };
  } catch (exception) {
    if (!committed) {
      try { await api.rollback(transactionId); } catch {}
    }
    throw exception;
  }
}

async function completeOrderAuthoritatively(api, actor, body) {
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
      if (status === "completed") {
        return {
          orderId,
          status: "completed",
          cost: f5e1cNonnegativeInt(order?.cost, "cost"),
          duplicate: true
        };
      }
      if (order.customerPortalOrder === true) throw new ClientError("Customer order must complete through trip settlement",409,"CUSTOMER_SETTLEMENT_REQUIRED");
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

async function finishManualTripAuthoritatively(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const existing = await api.maybeGet(ORDERS, orderId);
  if (!existing) return { orderId, deleted: true, duplicate: true };
  if (existing?.isManualTrip !== true) {
    throw new ClientError("Order is not a manual trip", 409, "MANUAL_TRIP_REQUIRED");
  }
  requireAcceptedDriverOrStaff(actor, existing);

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
        return { orderId, deleted: true, duplicate: true };
      }
      throw exception;
    }
    if (order?.isManualTrip !== true) {
      throw new ClientError("Order is not a manual trip", 409, "MANUAL_TRIP_REQUIRED");
    }
    requireAcceptedDriverOrStaff(actor, order);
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
    return { orderId, deleted: true, duplicate: false };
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
    featured: document.featured === true,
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

async function createSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const data = savedLocationData(body, actor);
  const documentId = stableId("saved-location", `${actor.$id}:${now()}:${data.name}:${data.latitude}:${data.longitude}`);
  const created = await api.create(SAVED_LOCATIONS, documentId, data);
  return savedLocationView(created);
}

async function updateSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const documentId = required(body.locationId, "locationId", 64);
  const existing = await api.get(SAVED_LOCATIONS, documentId);
  const updated = await api.update(SAVED_LOCATIONS, documentId, savedLocationData(body, actor, existing));
  return savedLocationView(updated);
}

async function deleteSavedLocation(api, actor, body) {
  hasRole(actor, ["superadmin", "admin"]);
  const documentId = required(body.locationId, "locationId", 64);
  await api.get(SAVED_LOCATIONS, documentId);
  await api.request(
    "DELETE",
    `/databases/${encodeURIComponent(DATABASE_ID)}/collections/${encodeURIComponent(SAVED_LOCATIONS)}/documents/${encodeURIComponent(documentId)}`
  );
  return { locationId: documentId, deleted: true };
}


// MINGALARPAR_PRIVATE_CHAT_MULTI_STOP_V1
function multiStopRequireDriver(actor, order) {
  if(order.customerPortalOrder === true && order.isDongOrder === true) throw new ClientError("Fixed Customer fare cannot add multi-stop charges",409,"CUSTOMER_FIXED_FARE_LOCKED");
  // CALLMETAXI_ROLE_NEUTRAL_ACCEPTED_OPERATOR_MULTISTOP_V1
  // Driver, Monitor, Admin, and SuperAdmin are equal here: only exact
  // RideOrder.acceptedById/acceptedBy ownership authorizes the action.
  if (!lifecycleOrderAcceptedByActor(order, actor)) {
    throw new ClientError("Only the accepted trip operator can use multi-stop", 403, "MULTI_STOP_ACCEPTED_OPERATOR_ONLY");
  }
  if (normalized(order.status) !== "in_progress") {
    throw new ClientError("Multi-stop is available only while driving", 409, "MULTI_STOP_TRIP_NOT_RUNNING");
  }
  // CALLMETAXI_ALL_NONMANUAL_MULTISTOP_V1
  // Dong/Fixed allowed; Manual remains blocked.

  if (order.isManualTrip === true) {
    throw new ClientError("Multi-stop requires an App Order Private Chat", 409, "MULTI_STOP_APP_ORDER_ONLY");
  }
}

async function multiStopConfiguredRate(api) {
  const result = await api.list(SETTINGS, [query("limit", undefined, [2])]);
  if (result.documents.length !== 1) throw new ClientError("AppSettings must have one document", 409, "SETTINGS_INVALID");
  let rate = 2000;
  const raw = text(result.documents[0]?.customExtraCharges).trim();
  if (raw) {
    try {
      const parsed = JSON.parse(raw);
      if (Object.prototype.hasOwnProperty.call(parsed, "သုံးပင်ထောက်")) {
        rate = integer(Number(parsed["သုံးပင်ထောက်"]), "threeWheelStandRate", 0, MAX_KS);
      }
    } catch {
      throw new ClientError("Three-stop Price Setting is invalid", 409, "MULTI_STOP_PRICE_INVALID");
    }
  }
  return rate;
}

function multiStopStateView(order, duplicate = false, extra = {}) {
  return {
    orderId: text(order.$id),
    armed: order.multiStopArmed === true,
    completedStops: integer(Number(order.multiStopCompletedStops || 0), "multiStopCompletedStops", 0, 6),
    chargeUnits: integer(Number(order.multiStopChargeUnits || 0), "multiStopChargeUnits", 0, 2),
    activeStop: integer(Number(order.multiStopActiveStop || 0), "multiStopActiveStop", 0, 6),
    anchorLat: Number(order.multiStopAnchorLat || 0),
    anchorLng: Number(order.multiStopAnchorLng || 0),
    arrivedAt: Number(order.multiStopArrivedAt || 0),
    totalWaitingSeconds: integer(Number(order.multiStopTotalWaitingSeconds || 0), "multiStopTotalWaitingSeconds", 0, 31_536_000),
    unitRate: integer(Number(order.multiStopUnitRate || 0), "multiStopUnitRate", 0, MAX_KS),
    duplicate,
    ...extra
  };
}

async function multiStopArm(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  return runOrderMutationTransaction(api, orderId, async (order, transactionId) => {
    multiStopRequireDriver(actor, order);
    if (order.multiStopArmed === true) return multiStopStateView(order, true);
    const rate = await multiStopConfiguredRate(api);
    const patch = {
      multiStopRevision: 1,
      multiStopArmed: true,
      multiStopCompletedStops: 0,
      multiStopChargeUnits: 0,
      multiStopActiveStop: 0,
      multiStopAnchorLat: 0,
      multiStopAnchorLng: 0,
      multiStopArrivedAt: 0,
      multiStopUpdatedAt: now(),
      multiStopUnitRate: rate,
      multiStopTotalWaitingSeconds: 0
    };
    const updated = await api.update(ORDERS, orderId, patch, transactionId);
    return multiStopStateView(updated, false);
  }, "MULTI_STOP_ARM_STATE_CHANGED");
}

async function multiStopArrive(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const latitude = multiStopFinite(body.latitude, "latitude", -90, 90);
  const longitude = multiStopFinite(body.longitude, "longitude", -180, 180);
  const accuracy = multiStopFinite(body.accuracyMeters, "accuracyMeters", 0, 10_000);
  if (accuracy > MULTI_STOP_MAX_ACCURACY_METERS) {
    throw new ClientError("GPS accuracy is not sufficient for stop arrival", 409, "MULTI_STOP_GPS_ACCURACY");
  }
  return runOrderMutationTransaction(api, orderId, async (order, transactionId) => {
    multiStopRequireDriver(actor, order);
    if (order.multiStopArmed !== true || Number(order.multiStopRevision || 0) !== 1) {
      throw new ClientError("Start three-stop mode first", 409, "MULTI_STOP_NOT_ARMED");
    }
    const activeStop = integer(Number(order.multiStopActiveStop || 0), "multiStopActiveStop", 0, 6);
    if (activeStop > 0) return multiStopStateView(order, true);
    const completed = integer(Number(order.multiStopCompletedStops || 0), "multiStopCompletedStops", 0, 6);
    if (completed >= MULTI_STOP_MAX_STOPS) {
      throw new ClientError("Maximum six stops are already completed", 409, "MULTI_STOP_COMPLETE");
    }
    const stop = completed + 1;
    const timestamp = now();
    const rate = integer(Number(order.multiStopUnitRate || 0), "multiStopUnitRate", 0, MAX_KS);
    const patch = {
      multiStopActiveStop: stop,
      multiStopAnchorLat: latitude,
      multiStopAnchorLng: longitude,
      multiStopArrivedAt: timestamp,
      multiStopUpdatedAt: timestamp
    };
    const updated = await api.update(ORDERS, orderId, patch, transactionId);
    const messageId = stableId("multi-stop-arrival", `${orderId}:${stop}`);
    if (!(await api.maybeGet(CHATS, messageId, transactionId))) {
      const mapLink = `https://maps.google.com/?q=${latitude},${longitude}`;
      const messageText = `${multiStopOrdinal(stop)}အပင် ရောက်ရှိ\n${mapLink}`;
      await api.create(CHATS, messageId, {
        customId: messageId,
        chatCategory: "private_messages",
        channelId: orderId,
        senderId: "system",
        senderName: "System",
        senderPhone: "",
        senderRole: "System",
        text: messageText,
        message: messageText,
        imageBase64: "",
        audioBase64: "",
        timestamp,
        type: "multi_stop_arrival",
        isRead: false
      }, transactionId);
    }
    return multiStopStateView(updated, false);
  }, "MULTI_STOP_ARRIVAL_STATE_CHANGED");
}

async function multiStopDepart(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const manualDeparture = body.manualDeparture === true;
  let latitude = null;
  let longitude = null;
  let accuracy = null;
  if (!manualDeparture) {
    latitude = multiStopFinite(body.latitude, "latitude", -90, 90);
    longitude = multiStopFinite(body.longitude, "longitude", -180, 180);
    accuracy = multiStopFinite(body.accuracyMeters, "accuracyMeters", 0, 10_000);
    if (accuracy > MULTI_STOP_MAX_ACCURACY_METERS) {
      throw new ClientError("GPS accuracy is not sufficient for stop departure", 409, "MULTI_STOP_GPS_ACCURACY");
    }
  }
  return runOrderMutationTransaction(api, orderId, async (order, transactionId) => {
    multiStopRequireDriver(actor, order);
    if (order.multiStopArmed !== true || Number(order.multiStopRevision || 0) !== 1) {
      throw new ClientError("Multi-stop is not active", 409, "MULTI_STOP_NOT_ARMED");
    }
    const stop = integer(Number(order.multiStopActiveStop || 0), "multiStopActiveStop", 0, 6);
    if (stop === 0) return multiStopStateView(order, true);
    // MINGALARPAR_MULTI_STOP_DUAL_DEPART_V2
    let distanceMeters = 0;
    if (!manualDeparture) {
      const anchorLat = multiStopFinite(order.multiStopAnchorLat, "multiStopAnchorLat", -90, 90);
      const anchorLng = multiStopFinite(order.multiStopAnchorLng, "multiStopAnchorLng", -180, 180);
      distanceMeters = multiStopDistanceMeters(anchorLat, anchorLng, latitude, longitude);
      if (distanceMeters < MULTI_STOP_DEPARTURE_METERS) {
        throw new ClientError("Driver has not moved 100m from the stop", 409, "MULTI_STOP_NOT_FAR_ENOUGH");
      }
    }
    const arrivedAt = integer(Number(order.multiStopArrivedAt || 0), "multiStopArrivedAt", 1, Number.MAX_SAFE_INTEGER);
    const timestamp = now();
    const stopWaitingSeconds = Math.max(0, Math.floor((timestamp - arrivedAt) / 1000));
    const previousTotal = integer(Number(order.multiStopTotalWaitingSeconds || 0), "multiStopTotalWaitingSeconds", 0, 31_536_000);
    const completed = stop;
    const chargeUnits = multiStopChargeUnits(completed);
    const totalWaitingSeconds = Math.min(31_536_000, previousTotal + stopWaitingSeconds);
    const patch = {
      multiStopCompletedStops: completed,
      multiStopChargeUnits: chargeUnits,
      multiStopActiveStop: 0,
      multiStopAnchorLat: 0,
      multiStopAnchorLng: 0,
      multiStopArrivedAt: 0,
      multiStopUpdatedAt: timestamp,
      multiStopTotalWaitingSeconds: totalWaitingSeconds
    };
    const updated = await api.update(ORDERS, orderId, patch, transactionId);
    const messageId = stableId("multi-stop-departure", `${orderId}:${stop}`);
    if (!(await api.maybeGet(CHATS, messageId, transactionId))) {
      const minutes = Math.floor(stopWaitingSeconds / 60);
      const seconds = stopWaitingSeconds % 60;
      const messageText = `${multiStopOrdinal(stop)}အပင်မှ ထွက်ခွာ\nစောင့်ဆိုင်းချိန် - ${String(minutes).padStart(2, "0")}m ${String(seconds).padStart(2, "0")}s`;
      await api.create(CHATS, messageId, {
        customId: messageId,
        chatCategory: "private_messages",
        channelId: orderId,
        senderId: "system",
        senderName: "System",
        senderPhone: "",
        senderRole: "System",
        text: messageText,
        message: messageText,
        imageBase64: "",
        audioBase64: "",
        timestamp,
        type: "multi_stop_departure",
        isRead: false
      }, transactionId);
    }
    return multiStopStateView(updated, false, { stopWaitingSeconds, departureDistanceMeters: Math.round(distanceMeters), manualDeparture });
  }, "MULTI_STOP_DEPARTURE_STATE_CHANGED");
}

// MINGALARPAR_PRIVATE_CHAT_SAVED_LOCATION_CREATOR_ONLY_V1

// CALLMETAXI_PRIVATE_CHAT_SAVED_LOCATION_ALL_ACCESS_V1
function privateChatSavedLocationAllowed(actor, order) {
  if (lifecycleCreatorAllowed(actor, order)) return true;

  const role = normalizedRole(actor?.role);
  if (["superadmin", "admin", "monitor"].includes(role)) return true;

  const caller = lifecycleActorIdentities(actor);
  return [order?.acceptedById, order?.acceptedBy]
    .map(lifecycleNorm)
    .filter(Boolean)
    .some((value) => caller.has(value));
}

async function sendPrivateChatSavedLocation(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const locationId = required(body.locationId, "locationId", 64);

  const order = await api.get("RideOrder", orderId);
  if (!privateChatSavedLocationAllowed(actor, order)) {
    throw new ClientError(
      "Private Chat access is required to send a Saved Location",
      403,
      "PRIVATE_CHAT_ACCESS_REQUIRED"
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
async function setOrderLock(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get("RideOrder", orderId);
  if (!lifecycleCreatorAllowed(actor, order)) throw new ClientError("Only the Order Creator can Lock/Unlock this order", 403, "ORDER_CREATOR_ONLY");
  if (lifecycleNorm(order.status) !== "pending" || order.iceOrder === true) throw new ClientError("Pending Order ကိုသာ Lock/Unlock လုပ်နိုင်ပါသည်။", 409, "ORDER_NOT_PENDING");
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
// CALLMETAXI_STAFF_ACTIVE_ORDER_ROUTE_EDIT_V160_V1
async function staffUpdateOrderRoute(api, actor, body) {
  hasRole(actor, ["superadmin", "admin", "monitor"]);
  const orderId=required(body.orderId,"orderId",128),initial=await api.get(ORDERS,orderId);
  if(initial.customerPortalOrder===true)return editCustomerStaffReview(api,actor,body);
  const pickupAddress=required(body.pickupAddress,"pickupAddress",512).trim();
  const dropoffAddress=required(body.dropoffAddress,"dropoffAddress",512).trim();
  const tx=await api.createTransaction();let committed=false;
  try {
    const order=await api.get(ORDERS,orderId,tx.$id);
    if(order.isManualTrip===true)throw new ClientError("Manual route cannot be edited here",409,"STAFF_ROUTE_MANUAL_ORDER");
    if(lifecycleNorm(order.status)!=="pending"||order.iceOrder===true||order.acceptedBy||order.acceptedById||order.dispatchHasClaim===true)
      throw new ClientError("Pending unclaimed order required",409,"STAFF_ROUTE_NOT_PENDING");
    if(order.isLocked===true)throw new ClientError("Unlock first",409,"STAFF_ROUTE_LOCKED");
    const data={};
    if(text(order.pickupAddress).trim()!==pickupAddress)data.pickupAddress=pickupAddress;
    if(text(order.dropoffAddress).trim()!==dropoffAddress)data.dropoffAddress=dropoffAddress;
    for(const key of ["pickupMapLink","dropoffMapLink"]){
      if(body[key]===undefined)continue;
      const pin=customerCoordinateFromLink(body[key]);
      if(!pin)throw new ClientError("Valid coordinate link required",400,"STAFF_EDIT_INVALID");
      const link=customerCoordinateLink(pin.lat,pin.lng);
      if(order[key]!==link)data[key]=link;
      if(key==="pickupMapLink")data.mapLink=link;
    }
    if(!Object.keys(data).length){await api.rollback(tx.$id);committed=true;return {orderId,pickupAddress,dropoffAddress,updated:false};}
    await api.update(ORDERS,orderId,data,tx.$id);
    await api.commit(tx.$id);committed=true;
    return {orderId,pickupAddress,dropoffAddress,updated:Object.keys(data).length>0};
  }finally{if(!committed)try{await api.rollback(tx.$id)}catch{}}
}

// CALLME_METER_DONG_STAFF_REVIEW_V1: edits and release serialize with Driver claims.
function assertCustomerStaffReview(order, allowReleased=false) {
  if(order.customerPortalOrder!==true || order.isDongOrder===true || order.isManualTrip===true ||
     lifecycleNorm(order.status)!=="pending" || order.iceOrder===true || order.isLocked===true ||
     text(order.acceptedById).trim() || text(order.acceptedBy).trim() || order.dispatchHasClaim===true ||
     text(order.dispatchType).toUpperCase()!=="GLOBAL" ||
     !["STAFF",...(allowReleased?["GLOBAL_READY","GLOBAL"]:[])].includes(text(order.dispatchWave).toUpperCase()))
    throw new ClientError("Customer order is no longer editable in Staff review",409,"CUSTOMER_NOT_STAFF_REVIEW");
}
async function editCustomerStaffReview(api,actor,body) {
  hasRole(actor,["superadmin","admin","monitor"]);
  const orderId=required(body.orderId,"orderId",128),tx=await api.createTransaction();let committed=false;
  try {
    await api.update(ORDERS,orderId,{dispatchRevision:1},tx.$id);
    const order=await api.get(ORDERS,orderId,tx.$id);assertCustomerStaffReview(order);
    if((body.customerPhone!==undefined&&body.customerPhone!==order.customerPhone)||
       (body.customerName!==undefined&&body.customerName!==order.customerName)||
       (body.name!==undefined&&body.name!==order.customerName))
      throw new ClientError("Customer identity is read-only",403,"CUSTOMER_IDENTITY_READ_ONLY");
    if(await api.maybeGet(DISPATCH_CLAIMS,sd1ClaimId(orderId),tx.$id))throw new ClientError("Order already claimed",409,"ORDER_NOT_AVAILABLE");
    const data={};
    const put=(key,value)=>{if(order[key]!==value)data[key]=value};
    for(const [key,max] of [["pickupAddress",512],["dropoffAddress",512],["customerNote",1000],["audioBase64",4096]]) {
      if(body[key]===undefined)continue;
      if(typeof body[key]!=="string"||body[key].length>max)throw new ClientError(`${key} invalid`,400,"STAFF_EDIT_INVALID");
      const value=body[key].trim();
      if(key==="pickupAddress"&&!value)throw new ClientError("Pickup required",400,"STAFF_EDIT_INVALID");
      if(key==="customerPhone"&&!/^[+0-9 ()-]{5,32}$/.test(value))throw new ClientError("Phone invalid",400,"STAFF_EDIT_INVALID");
      if(key==="audioBase64"&&value&&!/^https:\/\//.test(value))throw new ClientError("Audio URL invalid",400,"STAFF_EDIT_INVALID");
      put(key,value);
    }
    const point=(prefix)=>{
      if(body[prefix+"Lat"]===undefined&&body[prefix+"Lng"]===undefined)return null;
      const lat=body[prefix+"Lat"],lng=body[prefix+"Lng"];
      if(typeof lat!=="number"||typeof lng!=="number"||!Number.isFinite(lat)||!Number.isFinite(lng)||Math.abs(lat)>90||Math.abs(lng)>180||(lat===0&&lng===0))throw new ClientError("Real pin required",400,"STAFF_EDIT_INVALID");
      return {lat,lng};
    };
    const pickup=point("pickup"),dropoff=point("dropoff");
    if(body.requestedVehicleClass!==undefined)put("requestedVehicleClass",normalizeCustomerRequestedVehicleClass(body.requestedVehicleClass));
    if(pickup){put("pickupMapLink",customerCoordinateLink(pickup.lat,pickup.lng));put("mapLink",customerCoordinateLink(pickup.lat,pickup.lng));}
    if(body.clearDestination===true){put("dropoffAddress","");put("dropoffMapLink","");}
    else if(dropoff)put("dropoffMapLink",customerCoordinateLink(dropoff.lat,dropoff.lng));
    if(body.audioDurationMs!==undefined)put("audioDurationMs",integer(body.audioDurationMs,"audioDurationMs",0,120000));
    if(body.audioBase64==="")put("audioDurationMs",0);
    if(Object.keys(data).length)await api.update(ORDERS,orderId,data,tx.$id);
    const projection=await api.maybeGet(CUSTOMER_ORDERS,orderId,tx.$id);
    if(projection&&Object.keys(data).length){
      const patch={updatedAt:now()};
      for(const key of ["pickupAddress","dropoffAddress","customerPhone","customerNote","mapLink","dropoffMapLink","requestedVehicleClass"])if(key in data)patch[key]=data[key];
      if(pickup){patch.pickupLat=pickup.lat;patch.pickupLng=pickup.lng;}
      if("audioBase64" in data)patch.audioUrl=data.audioBase64;
      await api.update(CUSTOMER_ORDERS,orderId,patch,tx.$id);
    }
    await api.commit(tx.$id);committed=true;
    return {orderId,updated:Object.keys(data).length>0};
  }catch(e){if(!committed)try{await api.rollback(tx.$id)}catch{}throw e;}
}
async function releaseCustomerStaffOrder(api,actor,body) {
  hasRole(actor,["superadmin","admin","monitor"]);
  const orderId=required(body.orderId,"orderId",128),tx=await api.createTransaction();let committed=false;
  try {
    await api.update(ORDERS,orderId,{dispatchRevision:1},tx.$id);
    const order=await api.get(ORDERS,orderId,tx.$id);assertCustomerStaffReview(order,true);
    if(await api.maybeGet(DISPATCH_CLAIMS,sd1ClaimId(orderId),tx.$id))throw new ClientError("Order already claimed",409,"ORDER_NOT_AVAILABLE");
    if(text(order.dispatchWave).toUpperCase()!=="STAFF"){await api.rollback(tx.$id);return {orderId,released:true,duplicate:true};}
    const pin=customerCoordinateFromLink(order.pickupMapLink);
    if(!pin||!text(order.pickupAddress).trim())throw new ClientError("Pickup required",400,"STAFF_EDIT_INVALID");
    // CALLME_RELEASE_TO_DISTANCE_V1: a released start-only (meter) Customer order is a DISTANCE order around the
    // customer's pickup pin (never the editor's location): one driver at a time, nearest first, D1-D4, Global.
    await api.update(ORDERS,orderId,{dispatchType:"DISTANCE",dispatchCenterLat:pin.lat,dispatchCenterLng:pin.lng,
      dispatchCenterName:text(order.pickupAddress).slice(0,255),dispatchCenterSource:"CUSTOMER_PICKUP",dispatchWave:"",dispatchStartedAt:now()},tx.$id);
    const projection=await api.maybeGet(CUSTOMER_ORDERS,orderId,tx.$id);
    if(projection)await api.update(CUSTOMER_ORDERS,orderId,{dispatchType:"DISTANCE",dispatchCenterLat:pin.lat,dispatchCenterLng:pin.lng,updatedAt:now()},tx.$id);
    await api.commit(tx.$id);committed=true;return {orderId,released:true,dispatchWave:"DISTANCE"};
  }catch(e){if(!committed)try{await api.rollback(tx.$id)}catch{}throw e;}
}

// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
async function declineCustomerStaffOffer(api,actor,body){
  hasRole(actor,["superadmin","admin","monitor"]);
  const orderId=required(body.orderId,"orderId",128);
  const tx=await api.createTransaction(); const txId=required(tx?.$id,"transactionId",128); let committed=false;
  try{
    const order=await api.get(ORDERS,orderId,txId);
    if(order.customerPortalOrder!==true||text(order.dispatchType).toUpperCase()!=="GLOBAL"||text(order.dispatchWave).toUpperCase()!=="STAFF")
      throw new ClientError("Customer order is not in Staff review",409,"CUSTOMER_NOT_STAFF_REVIEW");
    if(order.dispatchHasClaim===true||await api.maybeGet(DISPATCH_CLAIMS,sd1ClaimId(orderId),txId))
      throw new ClientError("Order is already claimed",409,"ORDER_NOT_AVAILABLE");
    const offer=await sd1OfferForActor(api,orderId,actor,txId);
    if(!offer||text(offer.status).toUpperCase()!=="OFFERED"||text(offer.wave).toUpperCase()!=="STAFF")
      throw new ClientError("Staff offer is unavailable",409,"STAFF_OFFER_NOT_AVAILABLE");
    await api.update(DISPATCH_OFFERS,offer.$id,{status:"DECLINED"},txId);
    // Decline dismisses this Staff offer; explicit Release owns Global dispatch.
    await api.commit(txId); committed=true;
    return {orderId,dispatchWave:"STAFF",released:false};
  }catch(e){ if(!committed)try{await api.rollback(txId)}catch{} throw e; }
}

async function reAlertOrder(api, actor, body) {
  const orderId = required(body.orderId, "orderId", 128);
  const order = await api.get("RideOrder", orderId);
  // CALLMETAXI_HISTORY_REPEAT_STAFF_V1
  // CALLMETAXI_STAFF_REPEAT_ANY_CREATOR_V1
  const repeatStaff = ["superadmin", "admin", "monitor"].includes(normalizedRole(actor.role));
  if (!repeatStaff && !lifecycleCreatorAllowed(actor, order)) throw new ClientError("Only the Order Creator can re-alert this order", 403, "ORDER_CREATOR_ONLY");
  if (lifecycleNorm(order.status) !== "pending" || order.iceOrder === true) throw new ClientError("Pending Order ကိုသာ ပြန်သတိပေးနိုင်ပါသည်။", 409, "ORDER_NOT_PENDING");
  // CALLMETAXI_REPEAT_ACTIVE_PENDING_V1
  // Repeat is valid for any creator-owned pending, non-ice, unlocked order.
  // Existing same-RideOrder alertRevision mutation below is preserved.
  if (order.isLocked === true) throw new ClientError("Order Lock ကို Unlock လုပ်ပြီးမှ ပြန်သတိပေးပါ။", 409, "ORDER_LOCKED");
  // CALLMETAXI_REPEAT_COOLDOWN_2MIN_V1
  const now = Date.now();
  const orderTimestamp = Number(order.timestamp || 0);
  const initialRepeatReadyAt = orderTimestamp > 0 ? orderTimestamp + 120000 : 0;
  const repeatNotBefore = Math.max(initialRepeatReadyAt, Number(order.alertExpiresAt || 0));
  if (repeatNotBefore > now) {
    throw new ClientError("Repeat ကို ၂ မိနစ်ပြည့်ပြီးမှ ပြန်လုပ်နိုင်ပါသည်။", 409, "ORDER_REPEAT_TOO_EARLY");
  }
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
  // CALLMETAXI_ACTIVE_ORDERS_RESILIENCE_V1
  // Query only the caller's requested current orders. DispatchOffer remains the
  // private visibility authority; this only removes arbitrary historical truncation.
  const requestedOrderIds=Array.from(requested);
  const page=await api.list(DISPATCH_OFFERS,[
    query("equal","orderId",requestedOrderIds),
    query("equal","userId",[text(actor.userId)]),
    query("limit",undefined,[500])
  ]);
  const offers = [];
  for (const offer of page.documents || []) {
    const orderId = text(offer.orderId).trim();
    if (!requested.has(orderId)) continue;
    if (!["OFFERED", "CLAIMED"].includes(text(offer.status).toUpperCase())) continue;
    const sequential=sd1SequentialWave(offer.wave);
    const offerExpiresAt=sequential ? sd1SequentialDeadline(offer) : 0;
    if(sequential && text(offer.status).toUpperCase()==="OFFERED" &&
      (!offerExpiresAt || Date.now()>=offerExpiresAt)) continue;
    const order = await api.maybeGet(ORDERS, orderId);
    if (!order || Number(order.dispatchRevision || 0) !== 1) continue;
    if (sequential && (text(order.dispatchWave).toUpperCase() !== text(offer.wave).toUpperCase() ||
        Number(order.dispatchStartedAt) !== Number(offer.offeredAt))) continue;
    if (!["pending", "available", "active", "new"].includes(text(order.status).toLowerCase())) continue;
    offers.push({
      orderId,
      dispatchType: text(order.dispatchType).toUpperCase(),
      wave: text(offer.wave).toUpperCase(),
      isVip: offer.isVip === true,
      offeredAt: Number(offer.offeredAt || 0),
      acceptNotBefore: Number(sequential ? offer.offeredAt : offer.acceptNotBefore || 0),
      ...(sequential ? {offerExpiresAt} : {}),
      revealNotBefore: Number(offer.revealNotBefore || 0)
    });
  }
  return { offers };
}

// CALLMETAXI_CHAT_BELL_AND_PRIVATE_READ_V1_BEGIN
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
// CALLMETAXI_CHAT_BELL_AND_PRIVATE_READ_V1_END

// CALLME_SUPPORT_SHARED_READ_V1_BEGIN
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
// CALLME_SUPPORT_SHARED_READ_V1_END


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
  hasRole(actor, ["driver", "admin", "superadmin", "monitor"]);
  const limit = integer(body.limit ?? 50, "limit", 1, 50);
  const rows = await api.list(ANNOUNCEMENTS, [
    query("equal", "status", ["ACTIVE"]),
    query("orderDesc", "lastBroadcastAt"),
    query("limit", undefined, [limit])
  ]);
  return { announcements: rows.documents.map(announcementData) };
}
// CALLMETAXI_ANNOUNCEMENT_V1_END

// CALLME_CUSTOMER_ASSIGNED_DRIVER_TRACKING_V1_12
const customerRouteCache = new Map();
function customerTrackingCoordinate(lat, lng) {
  return typeof lat === "number" && typeof lng === "number" &&
    Number.isFinite(lat) && Number.isFinite(lng) && lat >= -90 && lat <= 90 &&
    lng >= -180 && lng <= 180 && !(lat === 0 && lng === 0);
}
const customerRouteInflight = new Map();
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
// CALLME_CUSTOMER_PLACES_V1 — authenticated lookup; no document, fare or wallet writes.
const customerPlaceCache = new Map();
const customerPlaceWindows = new Map();
function customerPlaceDistance(a,b) {
  const rad=x=>x*Math.PI/180, dlat=rad(a.lat-b.lat),dlng=rad(a.lng-b.lng);
  const h=Math.sin(dlat/2)**2+Math.cos(rad(a.lat))*Math.cos(rad(b.lat))*Math.sin(dlng/2)**2;
  return 6371000*2*Math.atan2(Math.sqrt(Math.min(1,h)),Math.sqrt(Math.max(0,1-h)));
}
async function customerPlaceLookup(actor,body,options={}) {
  hasRole(actor,['customer','admin','superadmin','monitor']);
  const mode=text(body.mode),lat=body.lat,lng=body.lng;
  if(!['autocomplete','reverse'].includes(mode)||typeof lat!=='number'||typeof lng!=='number'||!Number.isFinite(lat)||!Number.isFinite(lng)||Math.abs(lat)>90||Math.abs(lng)>180)
    throw new ClientError('Location lookup coordinates are invalid',400,'CUSTOMER_PLACES_INVALID');
  const q=text(body.text).trim().slice(0,120);
  if(mode==='autocomplete'&&q.length<2)return {places:[]};
  const key=options.key??process.env.CALLMETAXI_ORS_API_KEY?.trim();
  if(!key)throw new ClientError('Location search is temporarily unavailable',503,'CUSTOMER_PLACES_UNAVAILABLE');
  const stamp=now(),cacheKey=`${mode}:${q.toLowerCase()}:${mode==='reverse'?lat:lat.toFixed(4)}:${mode==='reverse'?lng:lng.toFixed(4)}`;
  const cached=customerPlaceCache.get(cacheKey);
  if(!options.fetcher&&cached&&stamp-cached.at<600000)return cached.result;
  const id=text(actor.userId),window=customerPlaceWindows.get(id);
  const budget=window&&stamp-window.at<60000?window:{at:stamp,count:0};
  if(!options.fetcher&&budget.count>=40)throw new ClientError('Please wait briefly before searching again',429,'CUSTOMER_PLACES_BUSY');
  budget.count++;customerPlaceWindows.set(id,budget);
  if(customerPlaceWindows.size>2000)for(const [k,v] of customerPlaceWindows)if(stamp-v.at>=60000)customerPlaceWindows.delete(k);
  const url=new URL(`https://api.heigit.org/pelias/v1/${mode==='reverse'?'reverse':'autocomplete'}`);
  url.searchParams.set('size','8');
  if(mode==='autocomplete'){
    url.searchParams.set('text',q);url.searchParams.set('focus.point.lat',String(lat));url.searchParams.set('focus.point.lon',String(lng));
    url.searchParams.set('boundary.country','MMR');
  }else{
    url.searchParams.set('point.lat',String(lat));url.searchParams.set('point.lon',String(lng));
    url.searchParams.set('boundary.circle.radius','0.3');
  }
  try{
    async function readPlaces(layers){
    if(layers)url.searchParams.set('layers',layers);
    const response=await (options.fetcher??fetch)(url.toString(),{method:'GET',redirect:'error',signal:AbortSignal.timeout(3000),headers:{Authorization:key,Accept:'application/json'}});
    if(!response.ok)throw Error('Provider unavailable');
    const json=await response.json();if(!Array.isArray(json.features))throw Error('Invalid provider response');
    const unique=new Set();let places=json.features.slice(0,20).flatMap(f=>{
      const c=f?.geometry?.coordinates,p=f?.properties,name=text(p?.name).trim().slice(0,160);
      if(f?.geometry?.type!=='Point'||!Array.isArray(c)||typeof c[0]!=='number'||typeof c[1]!=='number'||!Number.isFinite(c[0])||!Number.isFinite(c[1])||Math.abs(c[0])>180||Math.abs(c[1])>90||!name||/^current\s*location$/i.test(name))return [];
      const place={name,subtitle:text(p.label).slice(0,240),lat:c[1],lng:c[0],layer:text(p.layer)};
      const k=`${name.toLowerCase()}:${c[0].toFixed(5)}:${c[1].toFixed(5)}`;
      if(unique.has(k)||layers&&!layers.split(',').includes(place.layer)||mode==='reverse'&&customerPlaceDistance({lat,lng},place)>300)return [];
      unique.add(k);return [place];
    });
    return places;
    }
    let places=await readPlaces(mode==='reverse'?'venue':null);
    if(mode==='reverse'&&places.length===0)places=await readPlaces('address,street');
    if(mode==='reverse')places.sort((a,b)=>(a.layer==='venue'?0:1)-(b.layer==='venue'?0:1)||customerPlaceDistance({lat,lng},a)-customerPlaceDistance({lat,lng},b));
    const result={places:places.slice(0,8),attribution:'openrouteservice | © OpenStreetMap contributors'};
    if(!options.fetcher){customerPlaceCache.set(cacheKey,{at:stamp,result});if(customerPlaceCache.size>500)customerPlaceCache.delete(customerPlaceCache.keys().next().value);}
    return result;
  }catch{throw new ClientError('Location search is temporarily unavailable',503,'CUSTOMER_PLACES_UNAVAILABLE');}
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
  if (![order.acceptedBy,order.acceptedById,order.acceptedByPublicId].some(v=>text(v).trim()))
    throw new ClientError("This Customer order has no accepted driver", 403, "CUSTOMER_CHAT_NOT_ACCEPTED");
  const status = normalized(order.status).replaceAll("_", "");
  const readOnly = order.iceOrder === true || new Set(["completed", "complete", "cancelled", "canceled", "frozen", "archived", "deleted", "expired", "rejected"]).has(status);
  return { orderId: order.$id, allowed: true, readOnly };
}


// CALLME_CUSTOMER_ASSIGNED_RIDE_LIFECYCLE_V1_16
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
async function publishCustomerAcceptanceGps(api, actor, order, location, body = {}) {
  if (order.customerPortalOrder !== true || !location || location.source === "CLIENT_FALLBACK") return;
  await customerRideGps(api, actor, { orderId: order.$id, lat: location.lat, lng: location.lng,
    fixAt: location.capturedAt, accuracy: body.acceptanceAccuracy === undefined ? 500 : body.acceptanceAccuracy,
    bearing: body.acceptanceBearing || 0 });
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
async function customerTripComplaint(api, actor, body) {
  const account = await customerWriteIdentity(api, actor);
  const order = await customerAuthorizedOrder(api, actor, body);
  if (normalized(order.status) !== "completed")
    throw new ClientError("Completed ride required", 409, "CUSTOMER_REPORT_NOT_COMPLETED");
  const message = required(text(body.text).trim(), "text", 1000);
  const operationKey = required(body.operationKey, "operationKey", 128);
  const messageId = stableId("customer-trip-report", `${actor.userId}:${order.$id}:${operationKey}`);
  const compare = hash(`${order.$id}:${message}`).slice(0,32);
  const displayId = text(order.orderDisplayIdV2 || order.visibleOrderId || order.$id).slice(0,128);
  const trip = await api.maybeGet(TRIPS, stableId("trip", order.$id));
  // Completed settlement context is authoritative when available, otherwise use the owned order.
  if (trip && (text(trip.driverId) !== text(order.acceptedById) || text(trip.driverPhone) !== text(order.acceptedBy)))
    throw new ClientError("Receipt identity mismatch", 409, "CUSTOMER_RECEIPT_MISMATCH");
  const timestamp = now();
  const candidateTime = Number(trip?.timestamp || order.timestamp || timestamp);
  const orderTime = Number.isFinite(candidateTime) && candidateTime > 0 ? candidateTime : timestamp;
  const formattedTime = new Intl.DateTimeFormat("en-GB", {timeZone:"Asia/Yangon",dateStyle:"medium",timeStyle:"short"}).format(orderTime);
  const content = `တိုင်ကြားချက် • ${displayId}\nနေ့စွဲ / အချိန်: ${formattedTime} (မြန်မာစံတော်ချိန်)\nDriver ID: ${text(order.acceptedById)}\nDriver: ${text(trip?.driverName || order.acceptedByName).slice(0,80)}\nCustomer: ${text(account.name || account.driverName).slice(0,80)} (${actor.userId})\n${text(trip?.startPoint || order.pickupAddress).slice(0,160)} → ${text(trip?.endPoint || order.dropoffAddress).slice(0,160)}\n\n${message}`;
  if (content.length > 2000) throw new ClientError("Report too long",400,"CUSTOMER_REPORT_TOO_LONG");
  const data = {customId:compare, chatCategory:"support_chats", channelId:account.phone,
    senderId:account.userId,senderName:text(account.name || account.driverName).slice(0,80),senderPhone:account.phone,
    senderRole:"Customer",text:content,message:content,imageBase64:"",audioBase64:"",type:"text",timestamp,isRead:false};
  const verify = row => {
    if (row.customId !== compare || row.senderId !== account.userId || row.channelId !== account.phone)
      throw new ClientError("Report operation changed",409,"CUSTOMER_REPORT_OPERATION_CONFLICT");
    return {orderId:order.$id,messageId:row.$id,sent:true};
  };
  const existing = await api.maybeGet(CHATS,messageId);
  if(existing) return verify(existing);
  try {return verify(await api.create(CHATS,messageId,data));}
  catch(error) {if(Number(error.status || error.code) !== 409) throw error;return verify(await api.get(CHATS,messageId));}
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
  const identity=await customerWriteIdentity(api,actor);
  if(body.phone!==identity.phone) throw new ClientError("Staff approval required",409,"CUSTOMER_PHONE_APPROVAL_REQUIRED");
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
      throw new ClientError("Confirm accepted ride cancellation",409,"CUSTOMER_CANCEL_FEE_CONFIRMATION_REQUIRED");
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
    // Customer cancellation is free. Preserve both balances and existing ledgers.
    await api.update(USERS,driver.$id,{connectedOrderId:text(driver.connectedOrderId).trim()===id?"":text(driver.connectedOrderId).trim()},tx);
    await api.update(ORDERS,id,{status:"cancelled",iceOrder:false},tx);
    await api.commit(tx);committed=true;
    return {orderId:id,cancelled:true,feeCredited:false,compensationKs:0};
  } finally {if(!committed){try{await api.rollback(tx);}catch{}}}
}

async function customerOrdersPage(api,actor,body) {
  const account=await canonicalActorAccount(api,actor);
  if(normalizedRole(account.role)!=="customer")throw new ClientError("Customer required",403,"CUSTOMER_REQUIRED");
  const view=text(body.view||"CURRENT").toUpperCase();
  if(!["CURRENT","HISTORY"].includes(view))throw new ClientError("Invalid view",400,"CUSTOMER_ORDER_VIEW_INVALID");
  const offset=integer(Number(body.offset||0),"offset",0,1000000);
  // CURRENT is a reconciliation probe, not a history scan. Keep it small and
  // always scoped to the authenticated creator. HISTORY remains normally paged.
  const limit=view==="CURRENT"?10:30;
  let rows;
  try{
    rows=await api.list(ORDERS,[
      query("equal","creatorId",[account.userId]),
      query("orderDesc","timestamp"),
      query("offset",undefined,[offset]),
      query("limit",undefined,[limit])
    ]);
  }catch(e){
    if(e instanceof AppwriteError&&e.status===400)
      throw new ClientError("Customer order index is unavailable",503,"CUSTOMER_ORDER_INDEX_REQUIRED");
    throw e;
  }
  const page=rows.documents||[];
  const fields=["customerName","customerPhone","pickupAddress","dropoffAddress","mapLink","pickupMapLink","dropoffMapLink","pickupLat","pickupLng","status","acceptedBy","acceptedById","acceptedByName","createdBy","creatorId","cost","timestamp","visibleOrderId","orderDisplayIdV2","orderIdSchemeVersion","isDongOrder","dongPrice","adminOrderCommission","distanceOver100m","customerPortalOrder","carNo","customerNote","paymentMethod","dispatchRevision","dispatchType","iceOrder","customerDemandFare"];
  const items=page.filter(r=>r.customerPortalOrder===true&&text(r.creatorId)===text(account.userId))
    .filter(r=>view==="HISTORY"?normalized(r.status)==="completed":!customerRideClosed(r))
    .map(r=>{const out={id:r.$id};for(const key of fields)if(r[key]!==undefined)out[key]=r[key];return out;});
  // CURRENT intentionally checks only the newest bounded owner rows. Do not let
  // a client-requested scanAll flag turn one handset into a full RideOrder scan.
  return {items,nextOffset:offset+page.length,hasMore:view==="HISTORY"&&page.length===limit,scanAll:false};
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

async function dispatch(api, action, body) {
  if (action === "ISSUE_SESSION") return issueSession(api, body);
  // Public read is intentionally before session authentication so PreRegister
  // can display the current published Terms. No write path bypasses actor auth.
  if (action === "PUBLIC_CUSTOMER_REGISTER") return publicCustomerRegister(api, body);
  if (action === "PUBLIC_GUIDE_TERMS_GET") return publicGuideTerms(api);
  if (action === "PUBLIC_GUIDE_USAGE_LIST") return publicGuideUsageList(api, body);

  // Lightweight authenticated presence path: avoids loading UserAccount/profile
  // on every foreground heartbeat while still validating the V39 session token.
  if (action === "ACTIVE_USERS") return activeUsers(api, body);

  const actor = await actorFromSession(api, body);
  if (action === "REPORT_PERSONAL_CARRY") return personalCarryReport(api, actor, body);
  if (action === "LOGOUT_SESSION") return logoutSession(api, actor);
  if (action === "SUPPORT_MARK_READ_V1") return markSupportMessagesRead(api, actor, body);
  if (action === "PRIVATE_MARK_READ_V1") return markPrivateMessagesRead(api, actor, body);
  if (action === "CHAT_BELL_V1") return chatBellV1(api, actor, body);
  if (action === "CUSTOMER_PRIVATE_CHAT_ACCESS") return customerPrivateChatAccess(api, actor, body);
  if (action === "CUSTOMER_RIDE_GPS") return customerRideGps(api, actor, body);
  if (action === "CUSTOMER_CANCEL_SEARCH") return customerSearchingCancel(api, actor, body);
  if (action === "CUSTOMER_ORDERS_PAGE") return customerOrdersPage(api, actor, body);
  if (action === "CUSTOMER_PROFILE_GET") return customerProfileGet(api, actor);
  if (action === "CUSTOMER_PROFILE_UPDATE") return customerProfileUpdate(api, actor, body);
  if (["CUSTOMER_PHONE_CHANGE_REQUEST","CUSTOMER_DESTINATION_CHANGE_REQUEST","CUSTOMER_FLOW_LIST","CUSTOMER_FLOW_GET","CUSTOMER_FLOW_DECIDE","CUSTOMER_FLOW_FEATURE_LOCATION"].includes(action)) {
    return createCustomerFlow({ClientError,customerWriteIdentity,canonicalActorAccount,customerPhoneMutex,customerRideClosed,parseStartPricing}).handle(api,actor,action,body);
  }
  if (action === "CUSTOMER_TRIP_COMPLAINT") return customerTripComplaint(api, actor, body);
  if (action === "CUSTOMER_RIDE_RECEIPT") return customerRideReceipt(api, actor, body);
  if (action === "CUSTOMER_RIDE_SOS") return customerRideSos(api, actor, body);
  if (action === "CUSTOMER_DRIVER_TRACKING") return customerDriverTracking(api, actor, body);
  if (action === "CUSTOMER_PLACE_LOOKUP") return customerPlaceLookup(actor, body);
  if (action === "CUSTOMER_FARE_QUOTE") return customerFareQuote(api, actor, body);
  if (action === "SPECIAL_PRICE_SETTINGS_GET" || action === "CUSTOMER_ORDER_SETTINGS_GET") return readSpecialSettings(api, actor);
  if (action === "SPECIAL_PRICE_SESSION_SAVE") return mutateSpecialSettings(api, actor, body, "save");
  if (action === "SPECIAL_PRICE_SESSION_DELETE") return mutateSpecialSettings(api, actor, body, "delete");
  if (action === "CUSTOMER_ORDER_SETTINGS_UPDATE") return mutateSpecialSettings(api, actor, body, "timeout");
  if (action === "CAPABILITIES") return capabilityState(api);
  const capabilities = await capabilityState(api);
  switch (action) {
    case "ANNOUNCEMENT_PUBLISH":
      return announcementPublish(api, actor, body);
    case "ANNOUNCEMENT_REPEAT":
      return announcementRepeat(api, actor, body);
    case "ANNOUNCEMENT_DELETE":
      return announcementDelete(api, actor, body);
    case "ANNOUNCEMENT_LIST":
      return announcementList(api, actor, body);
    case "ACTIVE_USER_SETTINGS_GET":
      return getActiveUserSettings(api, actor);
    case "ACTIVE_USER_SETTINGS_UPDATE":
      return updateActiveUserSettings(api, actor, body);
    case "DISPATCH_MY_OFFERS":
      return dispatchMyOffers(api, actor, body);
    case "PREVIEW_LOWEST_USER_ID":
      return strictNumericUserId(api, actor, false);
    case "RESERVE_LOWEST_USER_ID":
      return strictNumericUserId(api, actor, true);
    case "CREATE_ORDER":
      requireCapability(capabilities, "orderIdV2Enabled");
      return createOrderAuthoritatively(api, actor, body);
    case "CUSTOMER_ADMIN_LIST":
      return customerAdminList(api,actor,body);
    case "CUSTOMER_ADMIN_SET_BAN":
      return customerAdminSetBan(api,actor,body);
    case "CUSTOMER_ADMIN_RESET_PASSWORD":
      return customerAdminResetPassword(api,actor,body);
    case "CUSTOMER_ADMIN_DELETE":
      return customerAdminDelete(api,actor,body);
    case "CUSTOMER_ADMIN_DIRECT_TOPUP":
      throw new ClientError("Customer Wallet is no longer available",410,"CUSTOMER_WALLET_REMOVED");
    case "CUSTOMER_WALLET_STATUS":
    case "CHECK_ORDER_WALLET":
      return customerWalletStatus(api,actor);
    case "CUSTOMER_REVIEW_BANK_DEPOSIT":
      throw new ClientError("Customer Wallet is no longer available",410,"CUSTOMER_WALLET_REMOVED");
    case "CUSTOMER_WALLET_REDEEM_CODE":
      throw new ClientError("Customer Wallet is no longer available",410,"CUSTOMER_WALLET_REMOVED");
    case "CUSTOMER_FCM_TOKEN_SYNC":
      return customerFcmTokenSync(api,actor,body);
    case "DECLINE_ORDER_OFFER":
      return declineCustomerStaffOffer(api, actor, body);
    case "CANCEL_ORDER":
      return cancelOrderAuthoritatively(api, actor, body);
    case "STAFF_CANCEL_FINANCE_PREVIEW":
      return previewStaffCancellationFinance(api, actor, body);
    case "STAFF_CANCEL_ORDER_WITH_FINANCE":
      return cancelOrderWithStaffFinance(api, actor, body);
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
    case "ADMIN_GET_ORDER_CONNECTION_STATE":
      return adminGetOrderConnectionStateAuthoritatively(api, actor, body);
    case "ADMIN_UNLOCK_CONNECTED_ORDER":
      return adminUnlockConnectedOrderAuthoritatively(api, actor, body);
    case "CONNECT_ORDER_CUSTOMER":
      return connectOrderCustomerAuthoritatively(api, actor, body);
    case "ORDER_START_PRICING_GET":
      return orderStartPricingGet(api, actor, body);
    case "START_ORDER":
      return startOrderAuthoritatively(api, actor, body);
    case "CREATE_MANUAL_TRIP":
      requireCapability(capabilities, "orderIdV2Enabled");
      return createManualTripAuthoritatively(api, actor, body);
    case "ALLOCATE_ORDER_ID":
    case "BIND_ORDER_ID":
      requireCapability(capabilities, "orderIdV2Enabled");
      return action === "ALLOCATE_ORDER_ID" ? allocateOrderId(api, actor, body) : bindOrderId(api, actor, body);
    case "DIRECT_TRANSFER":
    case "LIST_DIRECT_TRANSFERS":
    case "GENERATE_REDEEM":
      requireCapability(capabilities, "financeV2Enabled");
      if (action === "DIRECT_TRANSFER") return directTransfer(api, actor, body);
      if (action === "LIST_DIRECT_TRANSFERS") return listDirectTransfers(api, actor, body);
      return generateRedeem(api, actor, body);
    case "MY_FINANCE_OVERVIEW":
      requireCapability(capabilities, "financeV2Enabled");
      return myFinanceOverview(api, actor, body);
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
    case "SET_ORDER_LOCK":
      return setOrderLock(api, actor, body);
    case "RELEASE_CUSTOMER_STAFF_ORDER":
      return releaseCustomerStaffOrder(api,actor,body);
    case "STAFF_UPDATE_ORDER_ROUTE":
      return staffUpdateOrderRoute(api, actor, body);
    case "RE_ALERT_ORDER":
      return reAlertOrder(api, actor, body);
    case "REPORT_SUMMARY":
      return reportSummary(api, actor, body);
    case "REPORT_TRIP_ANALYTICS":
      return reportTripAnalytics(api, actor, body);
    case "REPORT_DETAILS":
      return reportDetails(api, actor, body);
    case "MULTI_STOP_ARM":
      return multiStopArm(api, actor, body);
    case "MULTI_STOP_ARRIVE":
      return multiStopArrive(api, actor, body);
    case "MULTI_STOP_DEPART":
      return multiStopDepart(api, actor, body);
    case "PRIVATE_CHAT_SEND_SAVED_LOCATION":
      return sendPrivateChatSavedLocation(api, actor, body);
    case "SAVED_LOCATION_LIST":
      return listSavedLocations(api, actor, body);
    case "SAVED_LOCATION_CREATE":
      return createSavedLocation(api, actor, body);
    case "SAVED_LOCATION_UPDATE":
      return updateSavedLocation(api, actor, body);
    case "SAVED_LOCATION_DELETE":
      return deleteSavedLocation(api, actor, body);
    case "GUIDE_TERMS_UPDATE":
      return updateGuideTerms(api, actor, body);
    case "GUIDE_USAGE_SECTION_CREATE":
      return createGuideUsageSection(api, actor, body);
    case "GUIDE_USAGE_SECTION_UPDATE":
      return updateGuideUsageSection(api, actor, body);
    case "GUIDE_USAGE_SECTION_MOVE":
      return moveGuideUsageSection(api, actor, body);
    case "GUIDE_USAGE_SECTION_DELETE":
      return deleteGuideUsageSection(api, actor, body);
    default: throw new ClientError("Unsupported action", 400, "ACTION_UNSUPPORTED");
  }
}

/** CALLMETAXI_V39_REQUESTED_FEATURE_OPERATIONS_ONLY */
// CALLMETAXI_GLOBAL_TEST_ORDER_V39_RELAY_V1_BEGIN
const CALLME_TEST_PUSH_FUNCTION_ID = "callmetaxi-push-events-v2";
const CALLME_TEST_RELAY_ACTIONS = new Set([
  "CREATE_TEST_ORDER_V1",
  "CLEANUP_TEST_ORDER_V1"
]);

function callmeTestRelayBody(req) {
  if (req?.bodyJson && typeof req.bodyJson === "object") return req.bodyJson;
  if (typeof req?.body === "string" && req.body.trim()) {
    try { return JSON.parse(req.body); } catch {}
  }
  return {};
}

async function callmeTestRelay(runtime) {
  const { req, res, error } = runtime;
  const body = callmeTestRelayBody(req);
  const action = String(body?.action || "").trim();
  if (!CALLME_TEST_RELAY_ACTIONS.has(action)) return null;

  if (body?.testDisclosure !== "TEST") {
    return res.json({
      ok: false,
      message: "TEST disclosure is required",
      code: "TEST_DISCLOSURE_REQUIRED"
    }, 400);
  }

  try {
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
    if (!project || !key) throw new Error("Appwrite runtime credentials missing");

    const response = await fetch(
      `${endpoint}/functions/${encodeURIComponent(CALLME_TEST_PUSH_FUNCTION_ID)}/executions`,
      {
        method: "POST",
        headers: {
          "X-Appwrite-Project": project,
          "X-Appwrite-Key": key,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          body: JSON.stringify(body),
          async: false,
          path: "/",
          method: "POST",
          headers: { "content-type": "application/json" }
        })
      }
    );
    const raw = await response.text();
    if (!response.ok) {
      throw new Error(`Push TEST relay execution HTTP ${response.status}: ${raw.slice(0, 300)}`);
    }
    const execution = JSON.parse(raw);
    const status = Number(execution.responseStatusCode || 500);
    let result;
    try { result = JSON.parse(execution.responseBody || "{}"); }
    catch { result = { ok: false, message: execution.errors || "Invalid Push TEST response", code: "TEST_RELAY_INVALID_RESPONSE" }; }
    return res.json(result, status >= 100 && status <= 599 ? status : 500);
  } catch (exception) {
    error?.(exception?.stack || exception?.message || String(exception));
    return res.json({
      ok: false,
      message: exception?.message || "TEST relay failed",
      code: "TEST_RELAY_FAILED"
    }, 500);
  }
}
// CALLMETAXI_GLOBAL_TEST_ORDER_V39_RELAY_V1_END

const callmeOriginalV39Handler = async ({ req, res, log, error }) => {
  try {
    const api = new Api(runtimeCredentials(req));
    const body = req.bodyJson && typeof req.bodyJson === "object" ? req.bodyJson : {};

    if (req.headers["x-appwrite-trigger"] === "schedule") {
      const maintenance = await finalFreezeScheduledMaintenance(api, log);
      return res.json({
        ok: true,
        service: "callmetaxi-v39-business-ops-v1",
        finalFreezeScheduledMaintenanceV1: true,
        ...maintenance
      });
    }

    if (body.healthCheck === true) {
      const [capabilities, reportHealth, guideUsageHealth] = await Promise.all([
        capabilityState(api),
        reportHealthState(api),
        guideUsageHealthState(api)
      ]);
      const transaction = await api.createTransaction();
      await api.rollback(transaction.$id);
      return res.json({
        ok: true,
        service: "callmetaxi-v39-business-ops-v1",
        orderLifecycleV1: true,
        customerFlowV1: true,
        version: "V41_COMPREHENSIVE_REPORTS",
        requestedFeaturesOnly: true,
        creatorCancelV1: true,
        cancelledIceNormalV1: true,
        activeUsersReadOptimized: true,
        activeUsersSummaryTtlMs: ACTIVE_USER_SUMMARY_TTL_MS,
        finalFreezeScheduledMaintenanceV1: true,
        finalFreezeMaintenanceCron: "0 * * * *",
        finalFreezeSessionExpiresIndex: "idx_session_expires_at",
        finalFreezePushStateRetentionDays: 14,
        finalFreezeBoundReservationRetentionDays: 30,
        atomicTransactions: true,
        acceptanceLocationServerAuthorityV1: true,
        acceptanceLocationRequiredV1: true,
        savedLocationsReady: true,
        connectedOrderAuthority: true,
        connectedOrderAppOnly: false,
        connectedOrderManualBlockedUntilStart: true,
        connectedOrderReleaseOnStart: true,
        scheduledOrderConnectionLockExempt: true,
        scheduledOrderConnectedStateIsFree: true,
        smartDispatchSd1: true,
        smartDispatchOfferVisibilityV2: true,
        distanceIdPrefixV2: "Dis",
        privateChatExclusiveUntilStart: true,
        tripAnalyticsReportsReady: true,
        driverReportsReady: true,
        adminConnectedOrderUnlockReady: true,
        exactAdminOnlyUnlock: true,
        privateChatSavedLocationCreatorOnly: false,
        privateChatSavedLocationAllAccessV1: true,
        multiStopPrivateChatV1: true,
        multiStopAcceptedOperatorV1: true,
        multiStopMaxStops: MULTI_STOP_MAX_STOPS,
        multiStopDepartureMeters: MULTI_STOP_DEPARTURE_METERS,
        multiStopDualDepartureV2: true,
        staffCancelFinanceV1: true,
        supportSharedReadV1: true,
        supportReadSchema: "EXISTING_CHATMESSAGE_ISREAD",
        myFinanceOverviewV1: true,
        myFinanceOverviewScope: "OWN",
        myFinanceOverviewMoneyWrites: 0,
        staffCancelNoFeeV1: true,
        sessionDeviceFenceV1: true,
        staffCancelFinanceRoles: ["SuperAdmin", "Admin", "Monitor"],
        staffCancelCompensationKs: STAFF_CANCEL_COMPENSATION_KS,
        walletCreateAcceptOnlyV1: true,
        minimumCreateAcceptBalanceKs: ORDER_CREATE_ACCEPT_MIN_WALLET_INCLUSIVE,
        balanceExactly2000Allowed: true,
        acceptedOrderLifecycleBalanceGated: false,
        multiStopWaitingFreeSeconds: 600,
        receiptLayoutUnchanged: true,
        dynamicGuideTermsV1: true,
        guideTermsPublicRead: true,
        guideTermsWriteRoles: ["Admin", "SuperAdmin"],
        dynamicUsageSectionsImagesV2: true,
        guideUsagePublicRead: true,
        guideUsageWriteRoles: ["Admin", "SuperAdmin"],
        guideUsageImageMaxBytes: GUIDE_USAGE_IMAGE_MAX_BYTES,
        guideUsageImageMaxEdge: GUIDE_USAGE_IMAGE_MAX_EDGE,
        registrationTermsTitle: "ဆော့ဖ်ဝဲ အသုံးပြုသူများအတွက် စည်းကမ်းချက်များ",
        registrationDeclineBlocksForm: true,
        capabilities,
        ...guideUsageHealth,
        ...reportHealth
      });
    }
    const action = required(body.action, "action", 100).toUpperCase();
    const result = await dispatch(api, action, body);
    return res.json({ ok: true, action, result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    if (exception instanceof ClientError || exception instanceof FareQuoteError || exception instanceof SpecialPriceError) {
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


// CALLMETAXI_GLOBAL_TEST_ORDER_V39_WRAPPER_V1_BEGIN
export default async (runtime) => {
  const handled = await callmeTestRelay(runtime);
  if (handled !== null) return handled;
  return callmeOriginalV39Handler(runtime);
};
// CALLMETAXI_GLOBAL_TEST_ORDER_V39_WRAPPER_V1_END
