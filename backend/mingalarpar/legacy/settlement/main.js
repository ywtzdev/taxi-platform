import crypto from "node:crypto";
import { Client, Databases, Query } from "node-appwrite";

const DATABASE_ID = process.env.CALLMETAXI_DATABASE_ID || "mingalarpartaxi";
const USERS = "UserAccount";
const CUSTOMERS = "UserAccount";
const ORDERS = "RideOrder";
const TRIPS = "TripRecord";
// MINGALARPAR_COIN_TRIP_PAYMENT_V1
const COIN_LEDGER = "CoinLedger";
const CUSTOMER_WALLET_LEDGER = "CustomerWalletLedger";
const COIN_PER_TRIP = 100;
const WALLET_HISTORY = "WalletHistory";
const SETTINGS = "AppSettings";
const ADMIN_ACCOUNT = "AdminCommissionAccountV2";
const ADMIN_LEDGER = "AdminCommissionLedgerV2";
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
const normalizedRole = (value) => {
  let role = text(value).replace(/[\s_-]/g, "").toLowerCase();
  if (role.endsWith("role")) role = role.slice(0, -4);
  return role === "superadministrator" ? "superadmin" : role;
};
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

function commissionRules({ isManualTrip, isAdminOrder, isCustomerOrder = false, adminOrderCommission, driverCommission, customCommission, appCommission }) {
  const creatorCommission = (isManualTrip || isAdminOrder || isCustomerOrder)
    ? adminOrderCommission
    : customCommission > 0 ? customCommission : driverCommission;
  const creatorDeduction = (isManualTrip || isAdminOrder || isCustomerOrder)
    ? adminOrderCommission
    : customCommission > 0 ? 0 : driverCommission;
  const creatorCashCredit = (!isManualTrip && !isAdminOrder && !isCustomerOrder && customCommission === 0 && [1000, 2000].includes(driverCommission))
    ? driverCommission
    : 0;
  return {
    creatorCommission,
    creatorDeduction,
    creatorCashCredit,
    walletDeduction: safeSum("walletDeduction", appCommission, creatorDeduction)
  };
}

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

// MINGALARPAR_WALLET_SNAPSHOT_PROJECTION_V2
// Project immutable post-trip Driver Wallet from transaction base + exact trip deltas.
function projectDriverWalletSnapshot({ baseBalance, paymentMethod, customerTotal, walletDeduction, selfCreatorCredit }) {
  const base = Number(baseBalance);
  const fareCredit = String(paymentMethod || "").trim().toUpperCase() === "WALLET" ? Number(customerTotal) : 0;
  const deduction = Number(walletDeduction);
  const creatorCredit = Number(selfCreatorCredit || 0);
  for (const [name, value] of Object.entries({ base, fareCredit, deduction, creatorCredit })) {
    if (!Number.isSafeInteger(value)) throw new Error(`Receipt wallet ${name} is not an exact integer`);
  }
  const projected = base + fareCredit - deduction + creatorCredit;
  if (!Number.isSafeInteger(projected) || Math.abs(projected) > MAX_KS) throw new Error("Receipt wallet projected balance is invalid");
  return projected;
}

export const testHooks = Object.freeze({
  customerPaymentSplit,
  commissionRules,
  validateFare,
  attachFareAudit,
  fareAuditFromTrip,
  adminCommissionProjection,
  projectDriverWalletSnapshot,
  settle, normalizedRole, transactionTtls: TRANSACTION_TTLS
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
    const total = safeSum("fixed customer total", canonical.dongPrice, canonical.adminOrderCommission);
    if (integer(request.cost,"cost") !== total) throw new Error("Fixed Customer total mismatch");
    const moneyFields=["startFare","distanceFare","waitingFare","totalExtraChargesFare","demandFare","minusDemandFare"];
    if(moneyFields.some(k=>Number(request[k]||0)!==0) || (request.extraLines||[]).length || Object.values(request.extraChargesMap||{}).some(v=>Number(v)!==0) || Object.values(request.extraChargesRemovedMap||{}).some(v=>Number(v)!==0) || Number(request.minusStops||0)!==0)
      throw new Error("Fixed Customer fare cannot include extras, waiting, demand or minus fares");
    finite(request.distance,"distance",0,20000); // Preserve actual driven distance, with no distance charge.
    return {distanceFare:0,waitingFare:0,extraFare:0,customerTotal:total,legacyCustomerTotalAccepted:false};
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
  const customerTotal = safeSum("customerTotal", meterSubtotal, canonical.creatorCommission);
  if (customerTotal !== integer(request.cost, "cost")) throw new Error("Customer total mismatch");
  return { distanceFare, waitingFare, extraFare, customerTotal };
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
    customId: text(request.id).trim(),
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
    extraChargesRemovedMap: JSON.stringify(removedCounts),
    requestedVehicleClass: text(request.requestedVehicleClass || "FIELDER"),
    paymentMethod: text(request.paymentMethod || "CASH"),
    coinAwarded: COIN_PER_TRIP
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

async function settle(databases, body) {
  const request = body.trip;
  if (!request || typeof request !== "object") throw new Error("trip payload is missing");
  const driverId = text(request.driverId).trim();
  const deviceId = text(body.deviceId).trim();
  if (!driverId || !deviceId) throw new Error("Driver/device identity is missing");

  const isManualTrip = bool(request.isManualTrip);
  const requestedOrderId = text(request.id).trim();
  if (!requestedOrderId) throw new Error("Trip ID is missing");
  const settlementKey = requestedOrderId;
  const tripDocumentId = stableId("trip", settlementKey);
  const [driver, initialOrder, adminCommissionEnabled] = await Promise.all([
    oneBy(databases, USERS, "userId", driverId),
    isManualTrip
      ? Promise.resolve(null)
      : databases.getDocument({ databaseId: DATABASE_ID, collectionId: ORDERS, documentId: requestedOrderId }),
    adminCommissionCapability(databases)
  ]);
  if (text(driver.currentDeviceId).trim() !== deviceId) throw new Error("Driver device session is not current");
  if (normalizedRole(driver.role) !== "driver" && !isStaff(driver.role)) throw new Error("Account cannot settle trips");

  let order = initialOrder;
  let creator = null;
  let creatorId = "";
  let appCommission = integer(request.appCommission, "appCommission");
  let adminOrderCommission = integer(request.adminOrderCommission, "adminOrderCommission");
  let driverCommission = integer(request.serviceFee, "serviceFee");
  let customCommission = integer(request.customServiceFee, "customServiceFee");
  let isAdminOrder = bool(request.isAdminOrder) || isManualTrip;
  let domeFee = integer(request.domeFee, "domeFee");
  let isDongOrder = bool(request.isDongOrder);
  let dongPrice = integer(request.dongPrice, "dongPrice");

  if (order) {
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
        if (text(existing.customId).trim() !== settlementKey || text(existing.$id) !== tripDocumentId) {
          throw new Error("Existing settlement belongs to another order");
        }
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
    request.requestedVehicleClass = text(order.requestedVehicleClass || "FIELDER").toUpperCase();
    request.paymentMethod = text(order.paymentMethod || "CASH").toUpperCase();

    if (typeof order.isAdminOrder === "boolean") {
      isAdminOrder = order.isAdminOrder;
    } else if (creatorId) {
      creator = await oneBy(databases, order?.customerPortalOrder === true ? CUSTOMERS : USERS, "userId", creatorId);
      isAdminOrder = isStaff(creator.role);
    }
  }

  const customerPortalOrder=order?.customerPortalOrder===true;
  if(customerPortalOrder){driverCommission=0;customCommission=0;domeFee=0;isAdminOrder=false;}
  const rules = commissionRules({
    isManualTrip, isAdminOrder, isCustomerOrder:customerPortalOrder, adminOrderCommission, driverCommission, customCommission, appCommission
  });

  // The creator document is only needed when the legacy order has no explicit
  // admin flag, or when its cash wallet must actually be credited.
  if (!creator && (rules.creatorCashCredit > 0 || customerPortalOrder || text(request.paymentMethod).toUpperCase()==="WALLET") && creatorId) {
    creator = await oneBy(databases, order?.customerPortalOrder === true ? CUSTOMERS : USERS, "userId", creatorId);
  }
  if (rules.creatorCashCredit > 0 && !creator) {
    throw new Error("Order creator account is unavailable for cash wallet credit");
  }

  const canonical = {
    ...rules, customerPortalOrder, isManualTrip, isAdminOrder, adminOrderCommission, driverCommission, customCommission,
    appCommission, domeFee, isDongOrder, dongPrice, driverId, driverPhone: text(driver.phone)
  };
  const checkedFare = validateFare(request, canonical);
  const tripData = tripDocument(request, canonical, checkedFare);
  const fareAudit = {
    version: "V14_FAST_ATOMIC",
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
    creatorWalletDeduction: canonical.creatorDeduction,
    totalDriverWalletDeduction: canonical.walletDeduction,
    creatorCashWalletCredit: canonical.creatorCashCredit,
    customerTotal: checkedFare.customerTotal,
    customerUserId: order?.customerPortalOrder === true ? creatorId : "",
    paymentMethod: text(request.paymentMethod || "CASH").toUpperCase(),
    customerWalletSettlementV1: text(request.paymentMethod).toUpperCase() === "WALLET"
  };
  let fareAuditJson = JSON.stringify(fareAudit);
  attachFareAudit(tripData, fareAudit);
  const settledAt = Date.now();
  const paymentMethod = text(request.paymentMethod || "CASH").toUpperCase();
  const customerWalletSettlement=customerPortalOrder || (!isManualTrip && paymentMethod==="WALLET" && normalizedRole(creator?.role)==="customer");
  if(paymentMethod==="WALLET"&&!customerWalletSettlement)throw new Error("Customer Trip Wallet account is unavailable");
  const paymentSplit=customerWalletSettlement ? customerPaymentSplit(paymentMethod,creator?.customerTripBalance||0,checkedFare.customerTotal) : {walletPaidKs:0,cashDueKs:0};
  const customerWalletPaidKs=paymentSplit.walletPaidKs,customerCashDueKs=paymentSplit.cashDueKs;
  if(customerPortalOrder && (!creator || normalizedRole(creator.role)!=="customer")) throw new Error("Customer wallet account unavailable");
  Object.assign(fareAudit,{customerPortalOrder,fixedCustomerFare:customerPortalOrder&&isDongOrder,customerCommissionKs:customerPortalOrder?adminOrderCommission:0,customerWalletPaidKs,customerCashDueKs,customerWalletSettlementV1:customerWalletSettlement});
  attachFareAudit(tripData,fareAudit);
  fareAuditJson=JSON.stringify(fareAudit);

  const operations = [
    {
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: TRIPS,
      documentId: tripDocumentId,
      data: tripData
    }
  ];

  operations.push({
    action: "create", databaseId: DATABASE_ID, collectionId: COIN_LEDGER,
    documentId: stableId("coin-trip", settlementKey),
    data: { userId: driverId, amount: COIN_PER_TRIP, type: "TRIP_REWARD", referenceId: tripDocumentId, balanceAfter: integer(driver.coinBalance || 0, "coinBalance", 0) + COIN_PER_TRIP, timestamp: settledAt, mode: "", createdBy: "system" }
  });
  if (customerWalletSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
    const after = integer(creator.customerTripBalance || 0, "customerTripBalance", 0) - customerWalletPaidKs;
    operations.push({
      action: "create", databaseId: DATABASE_ID, collectionId: CUSTOMER_WALLET_LEDGER,
      documentId: stableId("customer-trip-pay", settlementKey),
      data: { userId: text(creator.userId), amount: -customerWalletPaidKs, type: "TRIP_PAYMENT", referenceId: tripDocumentId, balanceAfter: after, timestamp: settledAt, description: `Trip ${text(request.visibleOrderId) || settlementKey.slice(-8)}` }
    });
  }

  // MINGALARPAR_CUSTOMER_WALLET_FARE_CREDIT_V1
  if (customerWalletSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
    operations.push({action:"create", databaseId:DATABASE_ID, collectionId:WALLET_HISTORY,
      documentId:stableId("customer-fare-credit", settlementKey),
      data:{userId:driverId, amount:customerWalletPaidKs, type:"customer_trip_credit",
        description:`Customer wallet fare for Order ${text(request.visibleOrderId) || settlementKey.slice(-8)}`, timestamp:settledAt}});
  }

  if (canonical.walletDeduction > 0) {
    operations.push({
      action: "create",
      databaseId: DATABASE_ID,
      collectionId: WALLET_HISTORY,
      documentId: stableId("driver-wallet", settlementKey),
      data: {
        userId: driverId,
        amount: -canonical.walletDeduction,
        type: "commission_deduct",
        description: `App Commission ${appCommission} Ks${canonical.creatorDeduction > 0 ? ` + Creator Commission ${canonical.creatorDeduction} Ks` : ""} for Order ${text(request.visibleOrderId) || settlementKey.slice(-8)}`,
        timestamp: settledAt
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
        timestamp: settledAt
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
  if (adminCommissionEnabled && adminOrderCommission > 0) {
    const adminAccount = await databases.getDocument({ databaseId: DATABASE_ID, collectionId: ADMIN_ACCOUNT, documentId: "global" });
    adminCommissionProjectionData = adminCommissionProjection(adminAccount, adminOrderCommission, settledAt);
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
        amount: adminOrderCommission,
        driverAccountId: driver.$id,
        driverId,
        driverName: text(request.driverName).slice(0, 255),
        timestamp: settledAt,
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
    // MINGALARPAR_WALLET_SNAPSHOT_PROJECTION_V2
    const snapshotBaseDriver = await databases.getDocument({
      databaseId: DATABASE_ID, collectionId: USERS,
      documentId: driver.$id, transactionId: transaction.$id
    });
    if (text(snapshotBaseDriver.$id) !== text(driver.$id) || text(snapshotBaseDriver.userId).trim() !== driverId) {
      throw new Error("Receipt wallet base owner mismatch");
    }
    const selfCreatorCredit = creator && text(creator.$id) === text(driver.$id) ? canonical.creatorCashCredit : 0;
    const projectedSnapshotBalance = projectDriverWalletSnapshot({
      baseBalance: snapshotBaseDriver.balance,
      paymentMethod,
      customerTotal: customerWalletSettlement ? customerWalletPaidKs : checkedFare.customerTotal,
      walletDeduction: canonical.walletDeduction,
      selfCreatorCredit
    });

    // MINGALARPAR_SETTLEMENT_MATCHING_CONNECTION_RELEASE_V1_9
    // The same transaction already finishes this App order. Missing departure GPS
    // must not strand its lock. Never erase a newer B lock or a manual-trip lock.
    if (!isManualTrip && order &&
        text(snapshotBaseDriver.connectedOrderId).trim() === text(order.$id).trim()) {
      operations.push({
        action: "update", databaseId: DATABASE_ID, collectionId: USERS,
        documentId: driver.$id, data: { connectedOrderId: "" }
      });
    }

    // Trip, histories and order state are staged in one network request.
    await databases.createOperations({ transactionId: transaction.$id, operations });

    // Balance changes remain Appwrite atomic numeric operations. Independent
    // driver/creator updates are staged concurrently to remove another round trip.
    const balanceOperations = [];
    if (customerWalletSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
      await databases.incrementDocumentAttribute({
        databaseId:DATABASE_ID, collectionId:USERS, documentId:driver.$id,
        attribute:"balance", value:customerWalletPaidKs, max:MAX_KS, transactionId:transaction.$id
      });
    }
    if (canonical.walletDeduction > 0) {
      balanceOperations.push(databases.decrementDocumentAttribute({
        databaseId: DATABASE_ID, collectionId: USERS, documentId: driver.$id,
        attribute: "balance", value: canonical.walletDeduction, transactionId: transaction.$id
      }));
    }
    if (creator && canonical.creatorCashCredit > 0) {
      balanceOperations.push(databases.incrementDocumentAttribute({
        databaseId: DATABASE_ID, collectionId: USERS, documentId: creator.$id,
        attribute: "balance", value: canonical.creatorCashCredit, transactionId: transaction.$id
      }));
    }
    balanceOperations.push(databases.incrementDocumentAttribute({
      databaseId: DATABASE_ID, collectionId: USERS, documentId: driver.$id,
      attribute: "coinBalance", value: COIN_PER_TRIP, transactionId: transaction.$id
    }));
    if (customerWalletSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
      balanceOperations.push(databases.decrementDocumentAttribute({
        databaseId: DATABASE_ID, collectionId: CUSTOMERS, documentId: creator.$id,
        attribute: "customerTripBalance", value: customerWalletPaidKs, min: 0, transactionId: transaction.$id
      }));
    }
    if (balanceOperations.length > 0) await Promise.all(balanceOperations);

    if (customerWalletSettlement && paymentMethod === "WALLET" && customerWalletPaidKs > 0) {
      const stagedCustomer = await databases.getDocument({databaseId:DATABASE_ID, collectionId:CUSTOMERS,
        documentId:creator.$id, transactionId:transaction.$id});
      const stagedDriver = await databases.getDocument({databaseId:DATABASE_ID, collectionId:USERS,
        documentId:driver.$id, transactionId:transaction.$id});
      if (normalizedRole(stagedCustomer.role) !== "customer") throw new Error("Customer wallet role changed");
      integer(stagedDriver.balance, "driver balance after", 0);
      await databases.updateDocument({databaseId:DATABASE_ID, collectionId:CUSTOMER_WALLET_LEDGER,
        documentId:stableId("customer-trip-pay", settlementKey),
        data:{balanceAfter:integer(stagedCustomer.customerTripBalance, "customerTripBalance after", 0)}, transactionId:transaction.$id});
    }
    // MINGALARPAR_DRIVER_WALLET_RECEIPT_SNAPSHOT_V1
    // Read AFTER every staged trip debit/credit, WITHIN this same transaction.
    // Never calculate this from the phone or fetch today's wallet when showing a slip.
    const snapshotDriver = await databases.getDocument({
      databaseId: DATABASE_ID, collectionId: USERS,
      documentId: driver.$id, transactionId: transaction.$id
    });
    if (text(snapshotDriver.$id) !== text(driver.$id) ||
        text(snapshotDriver.userId).trim() !== driverId) {
      throw new Error("Receipt wallet owner mismatch");
    }
    const stagedSnapshotBalance = snapshotDriver.balance;
    if (typeof stagedSnapshotBalance !== "number" || !Number.isSafeInteger(stagedSnapshotBalance)) {
      throw new Error("Receipt wallet staged balance is not an exact integer");
    }
    const snapshotBalance = projectedSnapshotBalance;
    fareAudit.driverWalletSnapshotV1 = {
      version: 1, driverId, driverAccountId: driver.$id,
      orderId: settlementKey, tripDocumentId,
      walletField: "balance", currency: "MMK",
      amount: snapshotBalance, capturedAt: Date.now()
    };
    attachFareAudit(tripData, fareAudit); // Keeps the existing extra-charge payload.
    fareAuditJson = JSON.stringify(fareAudit);
    await databases.updateDocument({
      databaseId: DATABASE_ID, collectionId: TRIPS, documentId: tripDocumentId,
      data: { extraChargesMap: tripData.extraChargesMap }, transactionId: transaction.$id
    });
    await databases.updateTransaction({ transactionId: transaction.$id, commit: true });
    return { duplicate: false, tripDocumentId, cost: checkedFare.customerTotal, walletPaidKs:customerWalletPaidKs,cashDueKs:customerCashDueKs,fareAuditJson, adminCommissionAccrued: adminCommissionProjectionData ? adminOrderCommission : 0 };
  } catch (exception) {
    try { await databases.updateTransaction({ transactionId: transaction.$id, rollback: true }); } catch {}
    if (exception?.code === 409) {
      try {
        const existing = await databases.getDocument({ databaseId: DATABASE_ID, collectionId: TRIPS, documentId: tripDocumentId });
        if (text(existing.driverId) !== driverId) throw new Error("Existing settlement belongs to another driver");
        if (text(existing.customId).trim() !== settlementKey || text(existing.$id) !== tripDocumentId) {
          throw new Error("Existing settlement belongs to another order");
        }
        const existingCost = integer(existing.cost, "existing.cost");
        if (existingCost !== checkedFare.customerTotal) throw new Error("Existing settlement fare mismatch");
        return {
          duplicate: true,
          tripDocumentId,
          cost: existingCost,
          // Never substitute a new attempt's balance into an older receipt.
          fareAuditJson: fareAuditFromTrip(existing)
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
      if (typeof databases.createOperations !== "function") throw new Error("Bulk transaction operations are unavailable");
      const transaction = await databases.createTransaction({ ttl: TRANSACTION_TTLS.health });
      await databases.updateTransaction({ transactionId: transaction.$id, rollback: true });
      return res.json({ ok: true, service: "callmetaxi-trip-settlement-v1", version: "V39_PHASE6B", atomic: true, bulkOperations: true, transactionProbe: true, completedRetryRecovery: true, adminCommissionReady: true, multiStopSettlementGuardV1: false, threeStopStandardExtraV1: true, receiptLayoutUnchanged: true, coinRewardPerTrip: COIN_PER_TRIP, customerTripWalletV1: true, customerWalletFareCreditV1: true, customerWalletNonnegativeV1: true, customerWalletLedgerAfterStagedV1: true, vehicleClassTripSnapshotV1: true, databaseId: DATABASE_ID });
    }
    if (req.bodyJson?.action !== "SETTLE_TRIP") return res.json({ ok: false, message: "Unsupported action" }, 400);
    const result = await settle(databasesFor(req), req.bodyJson);
    return res.json({ ok: true, ...result });
  } catch (exception) {
    error(exception?.stack || exception?.message || String(exception));
    return res.json({ ok: false, message: exception?.message || "Trip settlement failed" }, 409);
  }
};

function customerPaymentSplit(paymentMethod,customerTripBalance,customerTotal){
  const total=integer(customerTotal||0,"customerTotal",0);
  if(text(paymentMethod||"CASH").toUpperCase()!=="WALLET")return {walletPaidKs:0,cashDueKs:total};
  const balance=integer(customerTripBalance||0,"customerTripBalance",0);
  const walletPaidKs=Math.min(balance,total); return {walletPaidKs,cashDueKs:total-walletPaidKs};
}
