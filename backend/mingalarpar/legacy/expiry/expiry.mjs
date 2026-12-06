// MINGALARPAR_UNACCEPTED_APP_AUTOFROZEN_3M_V1
export const AUTO_FREEZE_MS = 180_000;
export const HISTORICAL_CUTOVER_ISO = "2026-09-12T17:15:00.000Z";
export const HISTORICAL_CUTOVER_MS = Date.parse(HISTORICAL_CUTOVER_ISO);
// Match V39 lifecycleAcceptableStatus aliases, except the legacy blank status.
export const DISPATCHABLE = new Set(["pending", "available", "active", "new"]);

export function text(v) { return String(v ?? "").trim(); }
export function lower(v) { return text(v).toLowerCase(); }
export function bool(v) { return v === true || v === 1 || lower(v) === "true" || lower(v) === "1"; }
export function parseMs(v) {
  if (v == null || v === "") return NaN;
  if (typeof v === "number" && Number.isFinite(v)) return v;
  const n = Number(v); if (Number.isFinite(n) && n > 1e11) return n;
  const d = Date.parse(String(v)); return Number.isFinite(d) ? d : NaN;
}
export function policyEnabled() {
  const raw=lower(process.env.MP_EXPIRY_ENABLED ?? "true");
  return !new Set(["0","false","no","off","disabled"]).has(raw);
}
export function policyNotBeforeMs() {
  const configured=parseMs(process.env.MP_EXPIRY_NOT_BEFORE_UTC);
  return Number.isFinite(configured) ? Math.max(HISTORICAL_CUTOVER_MS, configured) : HISTORICAL_CUTOVER_MS;
}
export function createdMs(order) {
  return parseMs(order?.$createdAt ?? order?.createdAt ?? order?.timestamp);
}
export function accepted(order) {
  return Boolean(
    text(order?.acceptedById) || text(order?.acceptedByPublicId) || text(order?.acceptedBy) ||
    text(order?.acceptedByName) || bool(order?.dispatchHasClaim)
  );
}
export function activeStartMs(order) {
  const created = createdMs(order);
  const scheduled = parseMs(order?.scheduledAt);
  if (bool(order?.isScheduled) && Number.isFinite(scheduled)) return Math.max(Number.isFinite(created) ? created : scheduled, scheduled);
  return created;
}
export function eligibility(order, nowMs = Date.now()) {
  if (!policyEnabled()) return {eligible:false, reason:"policy_disabled"};
  if (!order || typeof order !== "object") return {eligible:false, reason:"missing"};
  const status = lower(order.status);
  if (!DISPATCHABLE.has(status)) return {eligible:false, reason:"state"};
  if (bool(order.iceOrder)) return {eligible:false, reason:"already_frozen"};
  if (bool(order.isManualTrip)) return {eligible:false, reason:"manual"};
  if (accepted(order)) return {eligible:false, reason:"accepted_or_claimed"};
  const created=createdMs(order);
  if (!Number.isFinite(created)) return {eligible:false, reason:"bad_created"};
  if (created < policyNotBeforeMs()) return {eligible:false, reason:"pre_cutover"};
  const start = activeStartMs(order);
  if (!Number.isFinite(start)) return {eligible:false, reason:"bad_start"};
  const age = nowMs - start;
  if (age < AUTO_FREEZE_MS) return {eligible:false, reason:"too_young", ageMs:age, deadlineMs:start + AUTO_FREEZE_MS};
  return {eligible:true, reason:"expired_unaccepted_app", ageMs:age, deadlineMs:start + AUTO_FREEZE_MS};
}
export function deadlineMs(order) {
  const start = activeStartMs(order); return Number.isFinite(start) ? start + AUTO_FREEZE_MS : NaN;
}

// Customer-only dispatch recovery. The existing three-minute freeze policy above
// remains unchanged for Driver, staff and Customer orders.
export const CUSTOMER_GLOBAL_STAFF_MS=30_000;
export function customerGlobalDeadlineMs(order){
  if(!order || order.customerPortalOrder!==true || Number(order.dispatchRevision)!==1 ||
     text(order.dispatchType).toUpperCase()!=="GLOBAL" || text(order.dispatchWave).toUpperCase()!=="STAFF" ||
     !["","pending","available","active","new"].includes(lower(order.status)) || bool(order.iceOrder) || accepted(order))return NaN;
  const start=Number(order.dispatchStartedAt);
  return Number.isSafeInteger(start)&&start>0?start+CUSTOMER_GLOBAL_STAFF_MS:NaN;
}
