-- Private Chat Admin escalations (app 1.8.x "Support" list). The API used to CREATE this table at runtime,
-- but the runtime role cannot create objects in schema public, so every list/escalate call failed in
-- production ("permission denied for schema public"). Created here by the owner; default privileges grant
-- the app role read/write.
CREATE TABLE IF NOT EXISTS private_chat_escalations (
  order_id TEXT PRIMARY KEY,
  display_id TEXT NOT NULL DEFAULT '',
  requester_id TEXT NOT NULL DEFAULT '',
  requester_name TEXT NOT NULL DEFAULT '',
  requester_phone TEXT NOT NULL DEFAULT '',
  requester_role TEXT NOT NULL DEFAULT '',
  requested_at BIGINT NOT NULL DEFAULT 0,
  updated_at BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_pce_updated_at ON private_chat_escalations (updated_at DESC);
