const ENDPOINT = "https://sgp.cloud.appwrite.io/v1";
const PROJECT_ID = "6a7f28e60013d4b0e62d";
const DATABASE_ID = "mingalarpartaxi";
const COLLECTION_ID = "TopUpRecord";
const MARK = "MINGALARPAR_TOPUP_IDENTITY_SERVER_GUARD_V1";

const text = (v) => String(v ?? "").trim();
const normalized = (v) => text(v).toLowerCase();

function header(req, name) {
  const wanted = name.toLowerCase();
  for (const [k, v] of Object.entries(req.headers || {})) {
    if (String(k).toLowerCase() === wanted) return text(v);
  }
  return "";
}

function bodyOf(req) {
  if (req.bodyJson && typeof req.bodyJson === "object") return req.bodyJson;
  const raw = req.bodyText ?? req.bodyRaw ?? req.body ?? "";
  if (typeof raw === "object" && raw !== null) return raw;
  if (!text(raw)) return {};
  try { return JSON.parse(raw); } catch { return {}; }
}

async function callAppwrite(method, path, key) {
  const r = await fetch(`${ENDPOINT}${path}`, {
    method,
    headers: {
      "X-Appwrite-Project": PROJECT_ID,
      "X-Appwrite-Key": key,
      "X-Appwrite-Response-Format": "1.9.5",
      "Content-Type": "application/json"
    }
  });
  const raw = await r.text();
  let json = {};
  try { json = raw ? JSON.parse(raw) : {}; } catch { json = { raw }; }
  return { ok: r.ok, status: r.status, json };
}

export default async ({ req, res, log, error }) => {
  const eventName = header(req, "x-appwrite-event");
  const row = bodyOf(req);

  if (normalized(row.type) !== "deposit" || normalized(row.status) !== "pending") {
    return res.json({ ok: true, mark: MARK, action: "ignored", eventName });
  }

  if (text(row.userId) && text(row.driverPhone)) {
    return res.json({ ok: true, mark: MARK, action: "kept_valid_identity", eventName });
  }

  const id = text(row.$id || row.id);
  if (!id) {
    error?.(`${MARK}: missing document id`);
    return res.json({ ok: false, mark: MARK, action: "missing_document_id" }, 400);
  }

  const key = header(req, "x-appwrite-key");
  if (!key) {
    error?.(`${MARK}: dynamic API key missing`);
    return res.json({ ok: false, mark: MARK, action: "dynamic_key_missing" }, 500);
  }

  const path =
    `/databases/${encodeURIComponent(DATABASE_ID)}` +
    `/collections/${encodeURIComponent(COLLECTION_ID)}` +
    `/documents/${encodeURIComponent(id)}`;

  const freshResp = await callAppwrite("GET", path, key);
  if (freshResp.status === 404) {
    return res.json({ ok: true, mark: MARK, action: "already_absent", id });
  }
  if (!freshResp.ok) {
    error?.(`${MARK}: reread failed id=${id} status=${freshResp.status}`);
    return res.json({ ok: false, mark: MARK, action: "reread_failed", id }, 500);
  }

  const fresh = freshResp.json || {};
  const stillPendingDeposit =
    normalized(fresh.type) === "deposit" &&
    normalized(fresh.status) === "pending";
  const stillOrphan = !text(fresh.userId) || !text(fresh.driverPhone);

  if (!stillPendingDeposit || !stillOrphan) {
    return res.json({ ok: true, mark: MARK, action: "kept_after_reread", id });
  }

  const delResp = await callAppwrite("DELETE", path, key);
  if (!delResp.ok && delResp.status !== 404) {
    error?.(`${MARK}: delete failed id=${id} status=${delResp.status}`);
    return res.json({ ok: false, mark: MARK, action: "delete_failed", id }, 500);
  }

  log?.(`${MARK}: deleted orphan pending deposit id=${id}`);
  return res.json({
    ok: true,
    mark: MARK,
    action: "deleted_orphan_pending_deposit",
    id,
    walletWrites: 0
  });
};
