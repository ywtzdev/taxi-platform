-- Testing/public-edge abuse counters. Keys are server-HMACs, never raw phone/IP.
-- PostgreSQL-backed so parallel requests and process restarts cannot reset limits.
CREATE TABLE IF NOT EXISTS backend_public_gate (
  bucket char(64) PRIMARY KEY,
  tokens double precision NOT NULL CHECK(tokens >= 0),
  refreshed_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS backend_public_gate_expiry_idx ON backend_public_gate(expires_at);
