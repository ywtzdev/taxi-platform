-- Server-owned sidecar: never cascade away a phone ban when an account is removed.
CREATE TABLE IF NOT EXISTS backend_permanent_phone_ban (
  phone_hash char(64) PRIMARY KEY,
  active boolean NOT NULL,
  reason text NOT NULL,
  set_by text NOT NULL,
  set_at timestamptz NOT NULL DEFAULT now(),
  lifted_by text,
  lifted_at timestamptz
);
CREATE TABLE IF NOT EXISTS backend_permanent_phone_ban_account (
  phone_hash char(64) NOT NULL REFERENCES backend_permanent_phone_ban(phone_hash),
  collection text NOT NULL CHECK(collection IN ('UserAccount','Customer')),
  account_id text NOT NULL,
  previous_until bigint NOT NULL DEFAULT 0,
  PRIMARY KEY(phone_hash,collection,account_id)
);
CREATE TABLE IF NOT EXISTS backend_phone_ban_audit (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  phone_hash char(64) NOT NULL,
  actor_id text NOT NULL,
  action text NOT NULL CHECK(action IN ('BAN','LIFT')),
  reason text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
