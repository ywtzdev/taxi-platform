-- Console sign-in sessions in the database instead of process memory, so several API processes
-- (API_WORKERS > 1) and restarts keep an admin signed in. Only a SHA-256 of the cookie token is stored.
CREATE TABLE IF NOT EXISTS console_session (
  token_hash char(64) PRIMARY KEY,
  ip         text NOT NULL DEFAULT '',
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS console_session_expires_idx ON console_session (expires_at);
-- Failed-login throttling now reads console_audit; serve it from an index.
CREATE INDEX IF NOT EXISTS console_audit_login_idx ON console_audit (action, ip, at DESC) WHERE action IN ('login', 'login.failed');
DO $$
DECLARE r text;
BEGIN
  FOREACH r IN ARRAY ARRAY['callme_app', 'mingalarpar_app'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('GRANT SELECT, INSERT, DELETE ON console_session TO %I', r);
      EXECUTE format('GRANT SELECT, INSERT ON console_audit TO %I', r);
    END IF;
  END LOOP;
  -- The read-only SQL console must never see session hashes.
  FOREACH r IN ARRAY ARRAY['callme_console_ro', 'mingalarpar_console_ro'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('REVOKE ALL ON console_session FROM %I', r);
    END IF;
  END LOOP;
END $$;
