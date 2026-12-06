import { projectTripForLegacyReport } from "./report-compat-v1.js";
import crypto from "node:crypto";
import { Client, Databases, Query } from "node-appwrite";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "callmetaxi";
const USERS = "UserAccount";
const CUSTOMERS = "Customer";
const ORDERS = "RideOrder";
const TRIPS = "TripRecord";
const WALLET_HISTORY = "WalletHistory";
// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
const CUSTOMER_WALLET_LEDGER = "CustomerWalletLedger";
const SETTINGS = "AppSettings";
const ADMIN_ACCOUNT = "AdminCommissionAccountV2";
const ADMIN_LEDGER = "AdminCommissionLedgerV2";
const COMMISSION_EXEMPTIONS = "CommissionExemption";
const FARE_AUDIT_KEY = "__callmetaxiFareAuditV13";
const MAX_EXTRA_PAYLOAD_BYTES = 90_000;
const MAX_KS = 100_000_000;
const TRANSACTION_TTLS = Object.freeze({ settlement: 300, health: 60 });
const V39_SETTLEMENT_VERSION = "V39_ADMIN_COMMISSION_ATOMIC";
const SETTINGS_CACHE_MS = 60_000;
let cachedAdminCommissionEnabled = false;
let cachedSettingsAt = 0;
const ACTIVE_ORDER_STATES = new Set(["accepted", "assigned", "active", "driving", "started", "in_progress"]);

const text = (value) => (value == null ? "" : String(value));
const bool = (value) => value === true;
const normalizedRole = (value) => text(value).replaceAll(" ", "").toLowerCase();
const isStaff = (value) => ["admin", "superadmin", "monitor"].includes(normalizedRole(value));

function databasesFor(req) {
  const endpoint = process.env.APPWRITE_FUNCTION_API_ENDPOINT;
  const project = process.env.APPWRITE_FUNCTION_PROJECT_ID;
  const key = req.headers["x-appwrite-key"];
  if (!endpoint || !project || !key) throw new Error("Function runtime credentials are missing");
  const client = new Client().setEndpoint(endpoint).setProject(project).setKey(key);
  return new Databases(client);
}

function stableId(prefix, key) {
  return crypto.createHash("sha256").update(`${prefix}:${key}`).digest("hex").slice(0, 36);
}

function integer(value, name, min = 0, max = MAX_KS) {
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed < min || parsed > max) {
    throw new Error(`${name} is invalid`);
  }
  return parsed;
}

function finite(value, name, min = 0, max = 10_000_000) {
  const parsed = Number(value);
  if (!Number.isFinite(parsed) || parsed < min || parsed > max) throw new Error(`${name} is invalid`);
  return parsed;
}

function safeSum(name, ...values) {
  const result = values.reduce((sum, value) => sum + value, 0);
  if (!Number.isSafeInteger(result) || result < 0 || result > MAX_KS) throw new Error(`${name} is invalid`);
  return result;
}

const DEFAULT_DRIVER_COMMISSION = 500;
// CALLMETAXI_HIDDEN_DEFAULT_DRIVER_COMMISSION_500_V1_2_1
function commissionRules({ isManualTrip, isAdminOrder, isCustomerOrder = false, adminOrderCommission, driverCommission, customCommission, appCommission }) {
  const creatorCommission = (isManualTrip || isAdminOrder || isCustomerOrder)
    ? adminOrderCommission
    : customCommission > 0 ? customCommission : Math.max(0, driverCommission - DEFAULT_DRIVER_COMMISSION);
  const creatorDeduction = (isManualTrip || isAdminOrder || isCustomerOrder)
    ? adminOrderCommission
    : customCommission > 0 ? 0 : driverCommission;
  const creatorCashCredit = (!isManualTrip && !isAdminOrder && !isCustomerOrder && customCommission === 0 && [500, 1000, 1500].includes(driverCommission))
    ? driverCommission
    : 0;
  return {
    creatorCommission,
    creatorDeduction,
    creatorCashCredit,
    walletDeduction: safeSum("walletDeduction", appCommission, creatorDeduction)
  };
}

// CALLMETAXI_G1B_DB_AUTHORIZED_FINANCIAL_EXEMPTION_V1
function financialCommissionRules({ rules, isManualTrip, isAdminOrder, isCustomerOrder = false, appCommission, adminOrderCommission, exemption }) {
  const appCommissionDebit = exemption.exemptAppCommission ? 0 : appCommission;
  const creatorDeduction = (exemption.exemptAdminCommission && (isManualTrip || isAdminOrder || isCustomerOrder))
    ? 0
    : rules.creatorDeduction;
  const adminCommissionAccrual = exemption.exemptAdminCommission ? 0 : adminOrderCommission;
  return {
    appCommissionDebit,
    creatorDeduction,
    adminCommissionAccrual,
    walletDeduction: safeSum("financialWalletDeduction", appCommissionDebit, creatorDeduction)
  };
}

function customerFareRules({ rules, isManualTrip, isAdminOrder, isCustomerOrder = false, adminOrderCommission, requestedAdminOrderCommission, exemption }) {
  const adminReceiptScope = !isCustomerOrder && (isManualTrip || isAdminOrder);
  const adminSlipExemptionApplied =
    adminReceiptScope &&
    exemption.exemptAdminCommission === true &&
    requestedAdminOrderCommission === 0;
  return {
    creatorCommission: adminSlipExemptionApplied ? 0 : rules.creatorCommission,
    storedAdminOrderCommission: adminSlipExemptionApplied ? 0 : adminOrderCommission,
    adminSlipExemptionApplied
  };
}

// CALLMETAXI_G1C_DB_AUTHORIZED_RECEIPT_ADMIN_EXEMPTION_V1
function adminCommissionProjection(account, amount, timestamp) {
  const safeAmount = integer(amount, "admin commission amount");
  return {
    balance: safeSum("admin commission balance", integer(account.balance || 0, "admin balance"), safeAmount),
    lifetimeEarned: safeSum("admin commission lifetime", integer(account.lifetimeEarned || 0, "lifetimeEarned"), safeAmount),
    lifetimeCleared: integer(account.lifetimeCleared || 0, "lifetimeCleared"),
    updatedAt: timestamp,
    lastLedgerAt: timestamp
  };
}

// MINGALARPAR_PRIVATE_CHAT_MULTI_STOP_SETTLEMENT_GUARD_V1
function validateMultiStopFare(request, order, isManualTrip) {
  const extraCounts = request?.extraChargesMap && typeof request.extraChargesMap === "object" && !Array.isArray(request.extraChargesMap)
    ? request.extraChargesMap : {};
  const requestedUnits = integer(Number(extraCounts["သုံးပင်ထောက်"] || 0), "multiStop.requestedUnits", 0, 2);
  if (isManualTrip || !order) {
    if (requestedUnits !== 0) throw new Error("Three-stop fee requires an App Order Private Chat workflow");
    return { expectedUnits: 0, requestedUnits, unitRate: 0 };
  }
  const expectedUnits = integer(Number(order.multiStopChargeUnits || 0), "order.multiStopChargeUnits", 0, 2);
  const activeStop = integer(Number(order.multiStopActiveStop || 0), "order.multiStopActiveStop", 0, 6);
  if (activeStop > 0) throw new Error("Active multi-stop waiting must depart before trip completion");
  if (requestedUnits !== expectedUnits) throw new Error("Three-stop fee count does not match backend completed stops");
  const unitRate = integer(Number(order.multiStopUnitRate || 0), "order.multiStopUnitRate");
  const lines = Array.isArray(request.extraLines) ? request.extraLines : [];
  const matching = lines.filter(line => text(line?.name).trim() === "သုံးပင်ထောက်");
  if (matching.length > 1) throw new Error("Duplicate three-stop fare lines are not allowed");
  if (expectedUnits > 0 && unitRate > 0) {
    if (matching.length !== 1) throw new Error("Three-stop fare line is missing");
    const line = matching[0];
    const count = integer(line.count, "multiStop.line.count", 1, 2);
    const rate = integer(line.unitRate, "multiStop.line.unitRate");
    const amount = integer(line.amount, "multiStop.line.amount");
    if (count !== expectedUnits || rate !== unitRate || amount !== expectedUnits * unitRate) {
      throw new Error("Three-stop fare line does not match backend authority");
    }
  } else if (matching.length > 0) {
    const line = matching[0];
    if (integer(line.amount, "multiStop.line.amount") !== 0) throw new Error("Zero-rate three-stop line must be zero");
  }
  return { expectedUnits, requestedUnits, unitRate };
}

// CALLMETAXI_CUSTOMER_ROLE_MINGALAR_PARITY_V1
function customerPaymentSplit(paymentMethod,customerTripBalance,customerTotal){
  const total=integer(customerTotal||0,"customerTotal",0);
  if(text(paymentMethod||"CASH").toUpperCase()!=="WALLET")return {walletPaidKs:0,cashDueKs:total};
  const balance=integer(customerTripBalance||0,"walletBalance",0);
  const walletPaidKs=Math.min(balance,total); return {walletPaidKs,cashDueKs:total-walletPaidKs};
}

export const testHooks = Object.freeze({
  commissionRules,
  financialCommissionRules,
  customerFareRules,
  validateFare,
  attachFareAudit,
  fareAuditFromTrip,
  adminCommissionProjection,
  validateMultiStopFare,
  customerPaymentSplit,
  settleTrip: settle,
  transactionTtls: TRANSACTION_TTLS
});

async function oneBy(databases, collectionId, attribute, value) {
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId,
    queries: [Query.equal(attribute, value), Query.limit(2)]
  });
  if (result.documents.length !== 1) throw new Error(`${collectionId}.${attribute} must identify exactly one document`);
  return result.documents[0];
}

async function commissionExemptionPolicy(databases, userId, settledAt) {
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: COMMISSION_EXEMPTIONS,
    queries: [Query.equal("userId", userId), Query.limit(2)]
  });
  if (result.documents.length > 1) throw new Error("CommissionExemption.userId must be unique");
  if (result.documents.length === 0) {
    return { enabled: false, exemptAppCommission: false, exemptAdminCommission: false, effectiveFromMs: 0 };
  }
  const policy = result.documents[0];
  const effectiveFromMs = integer(policy.effectiveFromMs || 0, "commission exemption effectiveFromMs", 0, Number.MAX_SAFE_INTEGER);
  const enabled = policy.enabled === true && effectiveFromMs > 0 && settledAt >= effectiveFromMs;
  return {
    enabled,
    exemptAppCommission: enabled && policy.exemptAppCommission === true,
    exemptAdminCommission: enabled && policy.exemptAdminCommission === true,
    effectiveFromMs
  };
}

async function adminCommissionCapability(databases) {
  const timestamp = Date.now();
  if (timestamp - cachedSettingsAt < SETTINGS_CACHE_MS) return cachedAdminCommissionEnabled;
  const result = await databases.listDocuments({ databaseId: DATABASE_ID, collectionId: SETTINGS, queries: [Query.limit(2)] });
  if (result.documents.length !== 1) throw new Error("AppSettings must contain exactly one document");
  cachedAdminCommissionEnabled = result.documents[0].adminCommissionEnabled === true;
  cachedSettingsAt = timestamp;
  return cachedAdminCommissionEnabled;
}

function validateFare(request, canonical) {
  if (canonical.customerPortalOrder && canonical.isDongOrder) {
    // CALLME_CUSTOMER_FIXED_DEMANDS_V1: the fixed (start+destination) price may carry demands the driver added
    // during the trip (extra charges); the customer was told the new total. No distance, waiting or minus fares.
    const moneyFields=["startFare","distanceFare","waitingFare","demandFare","minusDemandFare"];
    if(moneyFields.some(k=>Number(request[k]||0)!==0) || Number(request.minusStops||0)!==0)
      throw new Error("Fixed Customer fare cannot include waiting, distance or minus fares");
    const lines = Array.isArray(request.extraLines) ? request.extraLines : [];
    const extraFare = lines.reduce((sum, raw) => {
      const count = integer(raw.count, "extra.count", 1, 100);
      const rate = integer(raw.unitRate, "extra.unitRate");
      const amount = integer(raw.amount, "extra.amount");
      if (amount !== count * rate || !text(raw.name).trim()) throw new Error("Extra charge mismatch");
      return safeSum("extraFare", sum, amount);
    }, 0);
    if (extraFare !== integer(request.totalExtraChargesFare || 0, "totalExtraChargesFare")) throw new Error("Extra charge total mismatch");
    const total = safeSum("fixed customer total", canonical.dongPrice, extraFare, canonical.adminOrderCommission);
    if (integer(request.cost,"cost") !== total) throw new Error("Fixed Customer total mismatch");
    finite(request.distance,"distance",0,20000); // Preserve actual driven distance, with no distance charge.
    return {distanceFare:0,waitingFare:0,extraFare,customerTotal:total,legacyCustomerTotalAccepted:false};
  }
  const distanceKm = finite(request.distance, "distance", 0, 20_000);
  const ratePerKm = integer(request.ratePerKm, "ratePerKm");
  if (ratePerKm % 10 !== 0) throw new Error("ratePerKm must be divisible by 10");
  const steps = integer(request.distanceSteps100m, "distanceSteps100m", 0, 200_000);
  const expectedSteps = Math.floor((distanceKm + 1e-7) / 0.1);
  if (steps !== expectedSteps) throw new Error("Distance step mismatch");
  const distanceFare = integer(request.distanceFare, "distanceFare");
  const expectedDistanceFare = canonical.isDongOrder ? 0 : steps * (ratePerKm / 10);
  if (distanceFare !== expectedDistanceFare) throw new Error("Distance fare mismatch");

  const waitingSeconds = integer(request.waitingSeconds, "waitingSeconds", 0, 31_536_000);
  const waitingRate = integer(request.waitingRatePerMinute, "waitingRatePerMinute");
  const waitingFare = integer(request.waitingFare, "waitingFare");
  const expectedWaiting = canonical.isDongOrder
    ? 0
    : Math.max(0, Math.floor((waitingSeconds - 600) / 60)) * waitingRate;
  if (waitingFare !== expectedWaiting) throw new Error("Waiting fare mismatch");

  const extraLines = Array.isArray(request.extraLines) ? request.extraLines : [];
  const extraFare = extraLines.reduce((sum, raw) => {
    const count = integer(raw.count, "extra.count", 1, 100);
    const rate = integer(raw.unitRate, "extra.unitRate");
    const amount = integer(raw.amount, "extra.amount");
    if (amount !== count * rate || !text(raw.name).trim()) throw new Error("Extra charge mismatch");
    return safeSum("extraFare", sum, amount);
  }, 0);
  if (extraFare !== integer(request.totalExtraChargesFare, "totalExtraChargesFare")) {
    throw new Error("Extra charge total mismatch");
  }

  const startFare = integer(request.startFare, "startFare");
  if (canonical.isDongOrder && startFare !== 0) throw new Error("Dong start fare must be zero");
  const demandFare = integer(request.demandFare, "demandFare");
  const minusDemandFare = integer(request.minusDemandFare, "minusDemandFare");
  const baseBeforeMinus = canonical.isDongOrder
    ? safeSum("dongSubtotal", canonical.dongPrice, extraFare)
    : safeSum("meterSubtotal", startFare, distanceFare, waitingFare, extraFare, demandFare);
  if (minusDemandFare > baseBeforeMinus) throw new Error("Minus fare exceeds subtotal");
  const meterSubtotal = baseBeforeMinus - minusDemandFare;
  const currentCustomerTotal = safeSum("customerTotal", meterSubtotal, canonical.creatorCommission);

  // CALLMETAXI_LEGACY_FINISH_TRIP_COMPAT_V1
  // Older clients include FULL preset Driver Commission in request.cost.
  // Current clients include canonical.creatorCommission (full preset - hidden 500).
  const legacyCreatorCommission = (
    !canonical.isManualTrip &&
    !canonical.isAdminOrder &&
    !canonical.customerPortalOrder &&
    canonical.customCommission === 0
  )
    ? canonical.driverCommission
    : canonical.creatorCommission;
  const legacyCustomerTotal = safeSum("legacyCustomerTotal", meterSubtotal, legacyCreatorCommission);
  const requestedCost = integer(request.cost, "cost");

  let customerTotal;
  let legacyCustomerTotalAccepted = false;
  if (requestedCost === currentCustomerTotal) {
    customerTotal = currentCustomerTotal;
  } else if (requestedCost === legacyCustomerTotal) {
    customerTotal = legacyCustomerTotal;
    legacyCustomerTotalAccepted = legacyCustomerTotal !== currentCustomerTotal;
  } else {
    throw new Error("Customer total mismatch");
  }

  return {
    distanceFare,
    waitingFare,
    extraFare,
    customerTotal,
    legacyCustomerTotalAccepted
  };
}

function tripDocument(request, canonical, checkedFare) {
  const route = Array.isArray(request.routePath) ? request.routePath.slice(0, 2000) : [];
  const routePath = JSON.stringify(route.map((point) => ({
    lat: finite(point.lat, "route.lat", -90, 90),
    lng: finite(point.lng, "route.lng", -180, 180)
  })));
  const extraCounts = request.extraChargesMap && typeof request.extraChargesMap === "object"
    ? request.extraChargesMap : {};
  const removedCounts = request.extraChargesRemovedMap && typeof request.extraChargesRemovedMap === "object"
    ? request.extraChargesRemovedMap : {};
  return {
    customId: text(request.id),
    driverPhone: canonical.driverPhone,
    driverName: text(request.driverName).slice(0, 255),
    driverId: canonical.driverId,
    carNo: text(request.carNo).slice(0, 100),
    startPoint: text(request.startPoint).slice(0, 1000),
    endPoint: text(request.endPoint).slice(0, 1000),
    startLat: finite(request.startLat, "startLat", -90, 90),
    startLng: finite(request.startLng, "startLng", -180, 180),
    endLat: finite(request.endLat, "endLat", -90, 90),
    endLng: finite(request.endLng, "endLng", -180, 180),
    distance: finite(request.distance, "distance", 0, 20_000),
    cost: checkedFare.customerTotal,
    date: text(request.date).slice(0, 100),
    timestamp: integer(request.timestamp, "timestamp", 1, Number.MAX_SAFE_INTEGER),
    startTime: integer(request.startTime, "startTime", 1, Number.MAX_SAFE_INTEGER),
    endTime: integer(request.endTime, "endTime", 1, Number.MAX_SAFE_INTEGER),
    waitingFare: checkedFare.waitingFare,
    distanceFare: checkedFare.distanceFare,
    isManualTrip: canonical.isManualTrip,
    isDongOrder: canonical.isDongOrder,
    dongPrice: canonical.dongPrice,
    visibleOrderId: text(request.visibleOrderId).slice(0, 100),
    orderDisplayIdV2: text(request.orderDisplayIdV2).slice(0, 50),
    orderIdSchemeVersion: text(request.orderDisplayIdV2).trim() ? 2 : integer(request.orderIdSchemeVersion || 0, "orderIdSchemeVersion", 0, 2),
    demandFare: integer(request.demandFare, "demandFare"),
    locations: integer(request.locations, "locations", 0, 100),
    minusStops: integer(request.minusStops, "minusStops", 0, 100),
    minusDemandFare: integer(request.minusDemandFare, "minusDemandFare"),
    totalExtraChargesFare: checkedFare.extraFare,
    serviceFee: canonical.driverCommission,
    customServiceFee: canonical.customCommission,
    appCommission: canonical.appCommission,
    isAdminOrder: canonical.isAdminOrder,
    adminOrderCommission: canonical.adminOrderCommission,
    domeFee: canonical.domeFee,
    routePath,
    extraChargesMap: JSON.stringify(extraCounts),
    extraChargesRemovedMap: JSON.stringify(removedCounts)
  };
}

function attachFareAudit(tripData, fareAudit) {
  let extras;
  try {
    extras = JSON.parse(text(tripData.extraChargesMap) || "{}");
  } catch {
    throw new Error("Extra charge payload cannot be audited");
  }
  if (!extras || typeof extras !== "object" || Array.isArray(extras)) {
    throw new Error("Extra charge payload is invalid");
  }
  extras[FARE_AUDIT_KEY] = fareAudit;
  const encoded = JSON.stringify(extras);
  if (Buffer.byteLength(encoded, "utf8") > MAX_EXTRA_PAYLOAD_BYTES) {
    throw new Error("Fare audit exceeds the existing TripRecord capacity");
  }
  tripData.extraChargesMap = encoded;
  return encoded;
}

function fareAuditFromTrip(document) {
  try {
    const extras = JSON.parse(text(document?.extraChargesMap) || "{}");
    const audit = extras?.[FARE_AUDIT_KEY];
    return audit && typeof audit === "object" && !Array.isArray(audit)
      ? JSON.stringify(audit)
      : "";
  } catch {
    return "";
  }
}


// CALLMETAXI_MANUAL_ACTIVE_SELFHEAL_AFTER_SETTLEMENT_V1
const MANUAL_ACTIVE_SELFHEAL_WINDOW_MS = 10 * 60 * 1000;

function manualSelfHealDisplayKey(value, isDongOrder = false) {
  const raw = text(value).trim();
  if (!raw) return "";
  const compact = raw.toUpperCase().replace(/[\s_-]+/g, "");

  let match = compact.match(/^MANM?(\d{1,3})$/);
  if (match && !isDongOrder) {
    return `Man-M${String(Number(match[1])).padStart(3, "0")}`;
  }

  match = compact.match(/^MAND(\d{1,3})$/);
  if (match) {
    return `Man-D${String(Number(match[1])).padStart(3, "0")}`;
  }

  if (/^\d{1,3}$/.test(raw)) {
    return `Man-${isDongOrder ? "D" : "M"}${String(Number(raw)).padStart(3, "0")}`;
  }

  return raw;
}

function manualSelfHealCar(value) {
  return text(value).trim().toLowerCase().replace(/\s+/g, "");
}

async function selfHealManualActiveRideOrder(databases, request, driverId) {
  if (!bool(request?.isManualTrip)) {
    return { status: "NOT_MANUAL" };
  }

  const isDongOrder = bool(request?.isDongOrder);
  const requestDisplay = manualSelfHealDisplayKey(
    text(request?.orderDisplayIdV2).trim() || text(request?.visibleOrderId).trim(),
    isDongOrder
  );
  const startedAt = integer(
    request?.startTime,
    "startTime",
    1,
    Number.MAX_SAFE_INTEGER
  );
  const requestCar = manualSelfHealCar(request?.carNo);

  if (!driverId || !startedAt) {
    return { status: "NO_IDENTITY" };
  }

  const page = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: ORDERS,
    queries: [
      Query.equal("acceptedById", [driverId]),
      Query.equal("isManualTrip", [true]),
      Query.limit(100)
    ]
  });

  const timed = (page.documents || [])
    .map((order) => {
      const status = text(order?.status).trim().toLowerCase();
      if (!ACTIVE_ORDER_STATES.has(status)) return null;

      const orderStartedAt = Number(order?.timestamp || 0);
      if (!Number.isSafeInteger(orderStartedAt) || orderStartedAt <= 0) {
        return null;
      }

      const deltaMs = Math.abs(orderStartedAt - startedAt);
      if (deltaMs > MANUAL_ACTIVE_SELFHEAL_WINDOW_MS) return null;

      const orderCar = manualSelfHealCar(order?.carNo);
      if (requestCar && orderCar && requestCar !== orderCar) return null;

      const orderDisplay = manualSelfHealDisplayKey(
        text(order?.orderDisplayIdV2).trim() || text(order?.visibleOrderId).trim(),
        bool(order?.isDongOrder)
      );

      return {
        order,
        deltaMs,
        displayMatch: Boolean(requestDisplay) && orderDisplay === requestDisplay
      };
    })
    .filter(Boolean)
    .sort((a, b) => {
      if (a.displayMatch !== b.displayMatch) return a.displayMatch ? -1 : 1;
      return a.deltaMs - b.deltaMs;
    });

  const exact = timed.filter((candidate) => candidate.displayMatch);
  let selected = null;

  if (exact.length === 1) {
    selected = exact[0];
  } else if (exact.length === 0 && timed.length === 1) {
    // Legacy old clients may have allocated a neighboring Man-Mxxx at finish.
    selected = timed[0];
  } else if (timed.length > 1) {
    const first = timed[0];
    const second = timed[1];
    if (
      first.deltaMs <= 120000 &&
      second.deltaMs - first.deltaMs >= 180000
    ) {
      selected = first;
    }
  }

  if (!selected) {
    return {
      status: timed.length === 0 ? "NO_STALE_ACTIVE_ROW" : "AMBIGUOUS",
      count: timed.length
    };
  }

  try {
    await databases.deleteDocument({
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      documentId: selected.order.$id
    });

    return {
      status: "DELETED",
      orderId: selected.order.$id,
      deltaMs: selected.deltaMs,
      displayMatch: selected.displayMatch
    };
  } catch (error) {
    if (Number(error?.code || error?.status || 0) === 404) {
      return {
        status: "ALREADY_ABSENT",
        orderId: selected.order.$id
      };
    }
    throw error;
  }
}


// CALLMETAXI_LEGACY_DOCUMENT_ID_COMPAT_V1
// Appwrite validates getDocument(documentId) against current UID syntax.
// Historical RideOrder rows may still have legacy UUID-style $id values with "-".
function isModernDocumentId(value) {
  return /^[A-Za-z0-9][A-Za-z0-9_]{0,35}$/.test(text(value).trim());
}


// CALLMETAXI_CS_CUSTOMER_FINISH_ROOTFIX_V1
function appwriteSafeDerivedDocumentId(value) {
  const raw = text(value).trim();
  if (/^[A-Za-z0-9][A-Za-z0-9_]{0,35}$/.test(raw)) return raw;
  let h = 2166136261 >>> 0;
  for (let i = 0; i < raw.length; i += 1) {
    h ^= raw.charCodeAt(i);
    h = Math.imul(h, 16777619) >>> 0;
  }
  const suffix = (h >>> 0).toString(16).padStart(8, "0");
  let base = raw.replace(/[^A-Za-z0-9_]/g, "_").replace(/^_+/, "");
  if (!base) base = "cs";
  base = base.slice(0, 27);
  return `${base}_${suffix}`.slice(0, 36);
}

async function getOrderByCanonicalIdCompat(databases, orderId) {
  const id = text(orderId).trim();
  if (!id) throw new Error("Trip ID is missing");

  if (isModernDocumentId(id)) {
    return databases.getDocument({
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      documentId: id
    });
  }

  // Exact canonical relation remains RideOrder.$id. Never fall back to visibleOrderId.
  const result = await databases.listDocuments({
    databaseId: DATABASE_ID,
    collectionId: ORDERS,
    queries: [
      Query.equal("$id", [id]),
      Query.limit(2)
    ]
  });

  const rows = result?.documents || [];
  if (rows.length === 1 && text(rows[0].$id) === id) return rows[0];
  if (rows.length === 0) {
    let customerRows = [];
    try {
      const byCustomId = await databases.listDocuments({
        databaseId: DATABASE_ID,
        collectionId: ORDERS,
        queries: [Query.equal("customId", [id]), Query.limit(2)]
      });
      customerRows = (byCustomId?.documents || []).filter(row => row?.customerPortalOrder === true);
    } catch (_) { customerRows = []; }

    if (customerRows.length === 1) return customerRows[0];
    if (customerRows.length > 1) throw new Error("Ambiguous CS Customer RideOrder customId");

    const e = new Error("RideOrder not found for canonical/customer ID");
    e.code = 404;
    throw e;
  }
  throw new Error("Ambiguous RideOrder canonical ID");
}

// CALLMETAXI_TIMESTAMP_INT32_COMPAT_V1
function normalizeLegacyInt32Timestamp(value) {
  const n = Number(value);
  const fallbackSec = Math.floor(Date.now() / 1000);
  if (!Number.isFinite(n)) return fallbackSec;
  const normalized = Math.abs(n) > 2147483647
    ? Math.trunc(n / 1000)
    : Math.trunc(n);
  if (normalized > 2147483647) return 2147483647;
  if (normalized < -2147483648) return -2147483648;
  return normalized;
}

// CALLMETAXI_CS_CUSTOMER_TIMESTAMP_ROOTFIX_V3
async function settle(databases, body) {
  let request = body.trip;
  if (!request || typeof request !== "object") throw new Error("trip payload is missing");
  const driverId = text(request.driverId).trim();
  const deviceId = text(body.deviceId).trim();
  if (!driverId || !deviceId) throw new Error("Driver/device identity is missing");

  const isManualTrip = bool(request.isManualTrip);
  const requestedOrderId = text(request.id).trim();
  if (!requestedOrderId) throw new Error("Trip ID is missing");
  const settlementKey = requestedOrderId;
  const tripDocumentId = stableId("trip", settlementKey);
  let manualPricingOrder = null;
  const [driver, initialOrder, adminCommissionEnabled] = await Promise.all([
    oneBy(databases, USERS, "userId", driverId),
    isManualTrip
      ? getOrderByCanonicalIdCompat(databases, requestedOrderId).then(row=>{
          if(row.customerPortalOrder === true) throw new Error("Customer order cannot settle as a manual trip");
          manualPricingOrder=row;
          return null;
        }).catch(error=>{if(Number(error?.code || error?.status || 0)===404)return null;throw error;})
      : getOrderByCanonicalIdCompat(databases, requestedOrderId),
    adminCommissionCapability(databases)
  ]);
  if (text(driver.currentDeviceId).trim() !== deviceId) throw new Error("Driver device session is not current");
  if (normalizedRole(driver.role) !== "driver" && !isStaff(driver.role)) throw new Error("Account cannot settle trips");

  let order = initialOrder;
  let creator = null;
  let creatorId = "";
  let appCommission = integer(request.appCommission, "appCommission");
  let adminOrderCommission = integer(request.adminOrderCommission, "adminOrderCommission");
  const requestedAdminOrderCommission = adminOrderCommission;
  let driverCommission = integer(request.serviceFee, "serviceFee");
  let customCommission = integer(request.customServiceFee, "customServiceFee");
  let isAdminOrder = bool(request.isAdminOrder) || isManualTrip;
  let domeFee = integer(request.domeFee, "domeFee");
  let isDongOrder = bool(request.isDongOrder);
  let dongPrice = integer(request.dongPrice, "dongPrice");

  if (order) {
    const canonicalOrderDocumentId = text(initialOrder?.$id || requestedOrderId).trim();
if (!canonicalOrderDocumentId) throw new Error("Resolved RideOrder ID missing");
const status = text(order.status).toLowerCase();
    if (text(order.acceptedById) !== driverId) throw new Error("Order belongs to another driver");

    // A committed settlement can succeed while the phone loses the HTTP response.
    // The retry then sees order.status=completed. Return the existing trip instead
    // of producing a false "Order cannot be completed" failure.
    if (status === "completed") {
      try {
        const existing = await databases.getDocument({
          databaseId: DATABASE_ID,
          collectionId: TRIPS,
          documentId: tripDocumentId
        });
        if (text(existing.driverId) !== driverId) throw new Error("Existing settlement belongs to another driver");
        const existingCost = integer(existing.cost, "existing.cost");
        return {
          duplicate: true,
          recoveredAfterCompletedStatus: true,
          tripDocumentId,
          cost: existingCost,
          fareAuditJson: fareAuditFromTrip(existing)
        };
      } catch (exception) {
        if (exception?.code !== 404) throw exception;
      }
    }

    if (!ACTIVE_ORDER_STATES.has(status)) throw new Error(`Order cannot be completed from status ${status}`);
    appCommission = integer(order.appCommission ?? appCommission, "order.appCommission");
    adminOrderCommission = integer(order.adminOrderCommission ?? adminOrderCommission, "order.adminOrderCommission");
    driverCommission = integer(order.serviceFee ?? driverCommission, "order.serviceFee");
    customCommission = integer(order.customServiceFee ?? customCommission, "order.customServiceFee");
    domeFee = integer(order.domeFee ?? domeFee, "order.domeFee");
    isDongOrder = bool(order.isDongOrder);
    dongPrice = integer(order.dongPrice ?? dongPrice, "order.dongPrice");
    request.orderDisplayIdV2 = text(order.orderDisplayIdV2 || request.orderDisplayIdV2);
    request.orderIdSchemeVersion = Number(order.orderIdSchemeVersion || request.orderIdSchemeVersion || 0);
    creatorId = text(order.creatorId).trim();

    if (typeof order.isAdminOrder === "boolean") {
      isAdminOrder = order.isAdminOrder;
    } else if (creatorId) {
      creator = order?.customerPortalOrder === true ? await oneBy(databases, CUSTOMERS, "userId", creatorId) : await oneBy(databases, USERS, "userId", creatorId);
      isAdminOrder = isStaff(creator.role);
    }
  }

  const customerPortalOrder = order?.customerPortalOrder === true;
  if (customerPortalOrder) { driverCommission = 0; customCommission = 0; domeFee = 0; isAdminOrder = false; }
  const rules = commissionRules({
    isManualTrip, isAdminOrder, isCustomerOrder: customerPortalOrder, adminOrderCommission, driverCommission, customCommission, appCommission
  });
  const settledAt = Date.now();
  const exemption = await commissionExemptionPolicy(databases, driverId, settledAt);
  const financialRules = financialCommissionRules({
    rules, isManualTrip, isAdminOrder, isCustomerOrder: customerPortalOrder, appCommission, adminOrderCommission, exemption
  });
  if ((isManualTrip || isAdminOrder) &&
      requestedAdminOrderCommission === 0 &&
      exemption.exemptAdminCommission !== true) {
    throw new Error("Admin receipt commission exemption is not authorized");
  }
  const customerRules = customerFareRules({
    rules,
    isManualTrip,
    isAdminOrder,
    isCustomerOrder: customerPortalOrder,
    adminOrderCommission,
    requestedAdminOrderCommission,
    exemption
  });

  // The creator document is only needed when the legacy order has no explicit
  // admin flag, or when its cash wallet must actually be credited.
  if (!creator && creatorId && (rules.creatorCashCredit > 0 || order?.customerPortalOrder === true)) {
    creator = order?.customerPortalOrder === true ? await oneBy(databases, CUSTOMERS, "userId", creatorId) : await oneBy(databases, USERS, "userId", creatorId);
  }
  if (rules.creatorCashCredit > 0 && !creator) {
    throw new Error("Order creator account is unavailable for cash wallet credit");
  }

  const canonical = {
    ...rules,
    customerPortalOrder,
    creatorCommission: customerRules.creatorCommission,
    isManualTrip,
    isAdminOrder,
    adminOrderCommission: customerRules.storedAdminOrderCommission,
    driverCommission,
    customCommission,
    appCommission,
    domeFee,
    isDongOrder,
    dongPrice,
    driverId,
    driverPhone: text(driver.phone)
  };
  if (!(customerPortalOrder && isDongOrder)) validateMultiStopFare(request, order, isManualTrip);
  const pricingOrder=order||manualPricingOrder;
  if(!isDongOrder && pricingOrder?.specialPricingJson) {
    if(text(pricingOrder.acceptedById)!==driverId)throw new Error("Pricing capture belongs to another driver");
    let c;try{c=JSON.parse(pricingOrder.specialPricingJson)}catch{throw new Error("Authoritative pricing capture is invalid")}
    const money=x=>Number.isSafeInteger(x)&&x>=0&&x<=100000000;
    if(c.version!==1||![c.originalStartFare,c.effectiveStartFare,c.specialAmountKs,c.ratePerKm,c.waitingRatePerMinute].every(money)||c.effectiveStartFare!==c.originalStartFare+c.specialAmountKs)throw new Error("Authoritative pricing capture is invalid");
    if(Number(request.startFare)!==c.effectiveStartFare||Number(request.ratePerKm)!==c.ratePerKm||Number(request.waitingRatePerMinute)!==c.waitingRatePerMinute)throw new Error("Meter fare differs from authoritative starting price");
  }
  const checkedFare = validateFare(request, canonical);
  if(customerPortalOrder && isDongOrder) {
    request = { ...request, startFare:0,ratePerKm:0,distanceSteps100m:0,waitingSeconds:0,waitingRatePerMinute:0,
      demandFare:0,minusDemandFare:0,minusStops:0,extraLines:[],extraChargesMap:{},extraChargesRemovedMap:{} };
  }
  const tripData = tripDocument(request, canonical, checkedFare);
  const customerPortalSettlement = order?.customerPortalOrder === true;
  const paymentMethod = customerPortalSettlement ? text(order?.paymentMethod || "CASH").toUpperCase() : "CASH";
  let customerWalletPaidKs = 0;
  let customerCashDueKs = customerPortalSettlement ? checkedFare.customerTotal : 0;
  if(customerPortalSettlement && paymentMethod === "WALLET"){
    if(!creator || normalizedRole(creator.role)!=="customer") throw new Error("Customer Trip Wallet account is unavailable");
    const split=customerPaymentSplit(paymentMethod,creator.walletBalance||0,checkedFare.customerTotal);
    customerWalletPaidKs=split.walletPaidKs; customerCashDueKs=split.cashDueKs;
  }
  const fareAudit = {
    version: "V14_FAST_ATOMIC",
    customerPortalOrder,
    fixedCustomerFare: customerPortalOrder && isDongOrder,
    customerCommissionKs: customerPortalOrder ? canonical.adminOrderCommission : 0,
    startFare: integer(request.startFare, "startFare"),
    ratePerKm: integer(request.ratePerKm, "ratePerKm"),
    distanceSteps100m: integer(request.distanceSteps100m, "distanceSteps100m"),
    distanceFare: checkedFare.distanceFare,
    waitingSeconds: integer(request.waitingSeconds, "waitingSeconds"),
    waitingRatePerMinute: integer(request.waitingRatePerMinute, "waitingRatePerMinute"),
    waitingFare: checkedFare.waitingFare,
    extraLines: Array.isArray(request.extraLines) ? request.extraLines : [],
    extraFare: checkedFare.extraFare,
    creatorCommission: canonical.creatorCommission,
    appCommission: canonical.appCommission,
    creatorWalletDeduction: financialRules.creatorDeduction,
    totalDriverWalletDeduction: financialRules.walletDeduction,
    creatorCashWalletCredit: canonical.creatorCashCredit,
    commissionExemptionApplied: exemption.enabled,
    exemptAppCommission: exemption.exemptAppCommission,
    exemptAdminCommission: exemption.exemptAdminCommission,
    financialAppCommissionDebit: financialRules.appCommissionDebit,
    financialAdminCommissionAccrual: financialRules.adminCommissionAccrual,
    configuredAdminOrderCommission: adminOrderCommission,
    requestedAdminOrderCommission,
    adminSlipExemptionApplied: customerRules.adminSlipExemptionApplied,
    customerTotal: checkedFare.customerTotal,
    customerWalletSettlementV1: customerPortalSettlement,
    customerWalletPaidKs,
    customerCashDueKs
  };
  const fareAuditJson = JSON.stringify(fareAudit);
  attachFareAudit(tripData, fareAudit);
  // Report compatibility affects persisted display fields only, never wallet/ledger authority.
  const reportProjection = projectTripForLegacyReport(tripData, fareAudit);
  if (reportProjection.compatible) Object.assign(tripData, reportProjection.data);

  const operations = [
    {
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: TRIPS,
      documentId: tripDocumentId,
      data: tripData
    }
  ];

  if (customerPortalSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
    operations.push({action:"create",databaseId:DATABASE_ID,collectionId:CUSTOMER_WALLET_LEDGER,documentId:stableId("customer-trip-pay",settlementKey),data:{userId:text(creator.userId),amount:-customerWalletPaidKs,type:"TRIP_PAYMENT",referenceId:tripDocumentId,balanceAfter:integer(creator.walletBalance||0,"walletBalance",0)-customerWalletPaidKs,timestamp:normalizeLegacyInt32Timestamp(settledAt),description:`Trip ${text(request.visibleOrderId)||settlementKey.slice(-8)}`}});
    // Wallet-paid fare is transferred atomically to the Driver Wallet. Cash remainder stays external.
    operations.push({action:"create",databaseId:DATABASE_ID,collectionId:WALLET_HISTORY,documentId:stableId("customer-trip-driver-credit",settlementKey),data:{userId:driverId,amount:customerWalletPaidKs,type:"customer_trip_credit",description:`Customer Wallet fare ${customerWalletPaidKs} Ks for Order ${text(request.visibleOrderId)||settlementKey.slice(-8)}`,timestamp:normalizeLegacyInt32Timestamp(settledAt)}});
  }

  if (financialRules.walletDeduction > 0) {
    operations.push({
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: WALLET_HISTORY,
      documentId: stableId("driver-wallet", settlementKey),
      data: {
        userId: driverId,
        amount: -financialRules.walletDeduction,
        type: "commission_deduct",
        description: `App Commission ${financialRules.appCommissionDebit} Ks${financialRules.creatorDeduction > 0 ? ` + Creator Commission ${financialRules.creatorDeduction} Ks` : ""} for Order ${text(request.visibleOrderId) || settlementKey.slice(-8)}`,
        timestamp: normalizeLegacyInt32Timestamp(settledAt)
      }
    });
  }

  if (creator && canonical.creatorCashCredit > 0) {
    operations.push({
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: WALLET_HISTORY,
      documentId: stableId("creator-cash", settlementKey),
      data: {
        userId: text(creator.userId),
        amount: canonical.creatorCashCredit,
        type: "cash_wallet_credit",
        description: `Preset Driver Commission ${canonical.creatorCashCredit} Ks for creating Order ${text(request.visibleOrderId) || settlementKey.slice(-8)}`,
        timestamp: normalizeLegacyInt32Timestamp(settledAt)
      }
    });
  }

  if (order) {
    operations.push({
      action: "update",
      databaseId: DATABASE_ID,
      collectionId: ORDERS,
      documentId: order.$id,
      data: { status: "completed", cost: checkedFare.customerTotal }
    });
  }

  let adminCommissionProjectionData = null;
  if (adminCommissionEnabled && financialRules.adminCommissionAccrual > 0) {
    const adminAccount = await databases.getDocument({ databaseId: DATABASE_ID, collectionId: ADMIN_ACCOUNT, documentId: "global" });
    adminCommissionProjectionData = adminCommissionProjection(adminAccount, financialRules.adminCommissionAccrual, settledAt);
    const ledgerId = stableId("admin-commission-ledger", tripDocumentId);
    const operationKeyHash = crypto.createHash("sha256").update(`admin-commission:${tripDocumentId}`).digest("hex");
    operations.push({
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: ADMIN_LEDGER,
      documentId: ledgerId,
      data: {
        tripId: tripDocumentId,
        visibleOrderId: text(request.visibleOrderId),
        orderDisplayIdV2: text(request.orderDisplayIdV2),
        amount: financialRules.adminCommissionAccrual,
        driverAccountId: driver.$id,
        driverId,
        driverName: text(request.driverName).slice(0, 255),
        timestamp: normalizeLegacyInt32Timestamp(settledAt),
        source: isManualTrip ? "MANUAL" : "APP",
        settlementVersion: V39_SETTLEMENT_VERSION,
        operationKeyHash
      }
    });
    operations.push({
      action: "update",
      databaseId: DATABASE_ID,
      collectionId: ADMIN_ACCOUNT,
      documentId: "global",
      data: adminCommissionProjectionData
    });
  }

  const transaction = await databases.createTransaction({ ttl: TRANSACTION_TTLS.settlement });
  try {
    // Trip, histories and order state are staged in one network request.
    await databases.createOperations({ transactionId: transaction.$id, operations });

    // Balance changes remain Appwrite atomic numeric operations. Independent
    // driver/creator updates are staged concurrently to remove another round trip.
    const balanceOperations = [];
    if (financialRules.walletDeduction > 0) {
      balanceOperations.push(databases.decrementDocumentAttribute({
        databaseId: DATABASE_ID, collectionId: USERS, documentId: driver.$id,
        attribute: "balance", value: financialRules.walletDeduction, transactionId: transaction.$id
      }));
    }
    if (creator && canonical.creatorCashCredit > 0) {
      balanceOperations.push(databases.incrementDocumentAttribute({
        databaseId: DATABASE_ID, collectionId: USERS, documentId: creator.$id,
        attribute: "cashWallet", value: canonical.creatorCashCredit, transactionId: transaction.$id
      }));
    }
    if (customerPortalSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
      balanceOperations.push(databases.decrementDocumentAttribute({databaseId:DATABASE_ID,collectionId:CUSTOMERS,documentId:creator.$id,attribute:"walletBalance",value:customerWalletPaidKs,min:0,transactionId:transaction.$id}));
      balanceOperations.push(databases.incrementDocumentAttribute({databaseId:DATABASE_ID,collectionId:USERS,documentId:driver.$id,attribute:"balance",value:customerWalletPaidKs,max:100000000,transactionId:transaction.$id}));
    }
    if (balanceOperations.length > 0) await Promise.all(balanceOperations);

    await databases.updateTransaction({ transactionId: transaction.$id, commit: true });

    // CALLMETAXI_MANUAL_ACTIVE_SELFHEAL_AFTER_SETTLEMENT_V1
    // Finance/TripRecord are already committed. Cleanup can NEVER roll them back.
    let manualActiveCleanup = { status: "NOT_MANUAL" };
    if (isManualTrip) {
      try {
        manualActiveCleanup = await selfHealManualActiveRideOrder(
          databases,
          request,
          driverId
        );
      } catch (cleanupError) {
        console.error(
          "CALLMETAXI_MANUAL_ACTIVE_SELFHEAL_AFTER_SETTLEMENT_V1: post-commit cleanup failed",
          cleanupError?.stack || cleanupError
        );
        manualActiveCleanup = { status: "ERROR" };
      }
    }

    return {
      duplicate: false,
      tripDocumentId,
      cost: checkedFare.customerTotal,
      walletPaidKs: customerWalletPaidKs,
      cashDueKs: customerCashDueKs,
      fareAuditJson,
      adminCommissionAccrued: adminCommissionProjectionData ? financialRules.adminCommissionAccrual : 0,
      manualActiveCleanup
    };
  } catch (exception) {
    try { await databases.updateTransaction({ transactionId: transaction.$id, rollback: true }); } catch {}
    if (exception?.code === 409) {
      try {
        const existing = await databases.getDocument({ databaseId: DATABASE_ID, collectionId: TRIPS, documentId: tripDocumentId });
        const existingCost = integer(existing.cost, "existing.cost");
        if (existingCost !== checkedFare.customerTotal) throw new Error("Existing settlement fare mismatch");
        let manualActiveCleanup = { status: "NOT_MANUAL" };
        if (isManualTrip) {
          try {
            manualActiveCleanup = await selfHealManualActiveRideOrder(
              databases,
              request,
              driverId
            );
          } catch (cleanupError) {
            console.error(
              "CALLMETAXI_MANUAL_ACTIVE_SELFHEAL_AFTER_SETTLEMENT_V1: duplicate-retry cleanup failed",
              cleanupError?.stack || cleanupError
            );
            manualActiveCleanup = { status: "ERROR" };
          }
        }

        return {
          duplicate: true,
          tripDocumentId,
          cost: existingCost,
          fareAuditJson: fareAuditFromTrip(existing) || fareAuditJson,
          manualActiveCleanup
        };
      } catch {}
    }
    throw exception;
  }
}

/** CALLMETAXI_FAST_ATOMIC_IDEMPOTENT_TRIP_SETTLEMENT_V14 */
export default async ({ req, res, error }) => {
  try {
    if (req.bodyJson?.healthCheck === true) {
      const databases = databasesFor(req);
      await databases.listDocuments({ databaseId: DATABASE_ID, collectionId: USERS, queries: [Query.limit(1)] });
      await databases.listDocuments({ databaseId: DATABASE_ID, collectionId: COMMISSION_EXEMPTIONS, queries: [Query.limit(1)] });
      if (typeof databases.createOperations !== "function") throw new Error("Bulk transaction operations are unavailable");
      const transaction = await databases.createTransaction({ ttl: TRANSACTION_TTLS.health });
      await databases.updateTransaction({ transactionId: transaction.$id, rollback: true });
      return res.json({ ok: true, service: "callmetaxi-trip-settlement-v1", version: "V39_PHASE6B", atomic: true, bulkOperations: true, transactionProbe: true, completedRetryRecovery: true, adminCommissionReady: true, commissionExemptionReady: true, receiptAdminExemptionReady: true, multiStopSettlementGuardV1: true, receiptLayoutUnchanged: true, databaseId: DATABASE_ID });
    }
    if (req.bodyJson?.action !== "SETTLE_TRIP") return res.json({ ok: false, message: "Unsupported action" }, 400);
    const result = await settle(databasesFor(req), req.bodyJson);
    return res.json({ ok: true, ...result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    return res.json({ ok: false, message: exception?.message || "Trip settlement failed" }, 409);
  }
};
