-- Fast 1-row version counter for push-events UserAccount recipient caches.
-- Bumps ONLY when recipient-relevant fields change (fcmToken, role, bannedUntil, phone, userId, vehicleClass)
-- or on INSERT/DELETE, never on high-frequency balance/connectedOrderId trip updates.
CREATE TABLE IF NOT EXISTS user_recipient_version (
  id      integer PRIMARY KEY CHECK (id = 1),
  version bigint  NOT NULL DEFAULT 1
);
INSERT INTO user_recipient_version (id, version) VALUES (1, 1) ON CONFLICT (id) DO NOTHING;

CREATE OR REPLACE FUNCTION bump_user_recipient_version() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER AS $$
BEGIN
  IF TG_OP = 'INSERT' OR TG_OP = 'DELETE' OR
     OLD."fcmToken"     IS DISTINCT FROM NEW."fcmToken" OR
     OLD."role"         IS DISTINCT FROM NEW."role" OR
     OLD."bannedUntil"  IS DISTINCT FROM NEW."bannedUntil" OR
     OLD."phone"        IS DISTINCT FROM NEW."phone" OR
     OLD."userId"       IS DISTINCT FROM NEW."userId" OR
     OLD."vehicleClass" IS DISTINCT FROM NEW."vehicleClass" THEN
    UPDATE user_recipient_version SET version = version + 1 WHERE id = 1;
  END IF;
  RETURN NULL;
END;
$$;

DO $$
DECLARE r text;
BEGIN
  IF to_regclass('app."UserAccount"') IS NOT NULL THEN
    DROP TRIGGER IF EXISTS trg_user_recipient_version ON app."UserAccount";
    CREATE TRIGGER trg_user_recipient_version
      AFTER INSERT OR UPDATE OR DELETE ON app."UserAccount"
      FOR EACH ROW EXECUTE FUNCTION bump_user_recipient_version();
  END IF;
  FOREACH r IN ARRAY ARRAY['callme_app', 'mingalarpar_app'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('GRANT SELECT ON user_recipient_version TO %I', r);
    END IF;
  END LOOP;
END $$;
