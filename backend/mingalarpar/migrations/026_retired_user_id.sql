-- User IDs of permanently deleted accounts; the ID allocator skips them (see src/native/retired-ids.js).
CREATE TABLE IF NOT EXISTS backend_retired_user_id (
  user_id    text PRIMARY KEY,
  collection text NOT NULL DEFAULT '',
  account_id text NOT NULL DEFAULT '',
  retired_at timestamptz NOT NULL DEFAULT now()
);
DO $$
DECLARE r text;
BEGIN
  FOREACH r IN ARRAY ARRAY['callme_app', 'mingalarpar_app'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('GRANT SELECT, INSERT ON backend_retired_user_id TO %I', r);
    END IF;
  END LOOP;
END $$;
