-- Feature F1: admin-controlled scrolling ticker banner (single global row, public read, native-action write only).
-- Identical SQL across Call Me and Mingalarpar (schema "app", list-cache trigger, external-rt trigger, role grants).
DO $$
DECLARE r text;
BEGIN
  IF to_regclass('app."_schema"') IS NULL THEN RETURN; END IF;

  CREATE TABLE IF NOT EXISTS app."TickerBannerV1" (
    "$id" text PRIMARY KEY,
    "$createdAt" timestamptz NOT NULL DEFAULT now(),
    "$updatedAt" timestamptz NOT NULL DEFAULT now(),
    "enabled" boolean NOT NULL DEFAULT false,
    "text" text NOT NULL DEFAULT '',
    "version" bigint NOT NULL DEFAULT 0,
    "updatedBy" text NOT NULL DEFAULT '',
    "updatedAt" timestamptz NOT NULL DEFAULT now()
  );

  INSERT INTO app."_schema" (collection, schema)
  VALUES (
    'TickerBannerV1',
    jsonb_build_object(
      'attributes', jsonb_build_array(
        jsonb_build_object('key', 'enabled', 'type', 'boolean', 'required', true, 'array', false, 'default', false, 'status', 'available'),
        jsonb_build_object('key', 'text', 'type', 'string', 'size', 500, 'required', false, 'array', false, 'default', '', 'status', 'available'),
        jsonb_build_object('key', 'version', 'type', 'integer', 'min', 0, 'max', 9007199254740991, 'required', true, 'array', false, 'default', 0, 'status', 'available'),
        jsonb_build_object('key', 'updatedBy', 'type', 'string', 'size', 128, 'required', false, 'array', false, 'default', '', 'status', 'available'),
        jsonb_build_object('key', 'updatedAt', 'type', 'datetime', 'required', false, 'array', false, 'default', null, 'status', 'available')
      ),
      'indexes', '[]'::jsonb
    )
  )
  ON CONFLICT (collection) DO UPDATE SET schema = EXCLUDED.schema;

  INSERT INTO app."TickerBannerV1" ("$id", "$createdAt", "$updatedAt", "enabled", "text", "version", "updatedBy", "updatedAt")
  VALUES ('global', now(), now(), false, '', 0, '', now())
  ON CONFLICT ("$id") DO NOTHING;

  -- Register with list-cache generation trigger (migration 006) so Emulator caches list reads safely.
  IF to_regclass('public.cache_gen') IS NOT NULL
     AND EXISTS (SELECT 1 FROM pg_proc WHERE proname = 'callme_bump_cache_gen') THEN
    DROP TRIGGER IF EXISTS callme_cache_gen ON app."TickerBannerV1";
    CREATE TRIGGER callme_cache_gen AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON app."TickerBannerV1"
      FOR EACH STATEMENT EXECUTE FUNCTION callme_bump_cache_gen();
    INSERT INTO public.cache_gen (collection, gen) VALUES ('TickerBannerV1', nextval('public.cache_gen_seq'))
      ON CONFLICT (collection) DO UPDATE SET gen = EXCLUDED.gen;
  END IF;

  -- Register external-edit realtime trigger (migration 008) so direct SQL edits also emit NOTIFY 'rt'.
  IF EXISTS (SELECT 1 FROM pg_proc WHERE proname = 'callme_rt_external') THEN
    DROP TRIGGER IF EXISTS callme_rt_external ON app."TickerBannerV1";
    CREATE TRIGGER callme_rt_external AFTER INSERT OR UPDATE OR DELETE ON app."TickerBannerV1"
      FOR EACH ROW EXECUTE FUNCTION callme_rt_external();
  END IF;

  -- Grant runtime and read-only console roles explicit table access (required when schema "app" has no default ACL).
  FOREACH r IN ARRAY ARRAY['callme_app', 'mingalarpar_app'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('GRANT SELECT, INSERT, UPDATE ON app."TickerBannerV1" TO %I', r);
    END IF;
  END LOOP;
  FOREACH r IN ARRAY ARRAY['callme_console_ro', 'mingalarpar_console_ro'] LOOP
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
      EXECUTE format('GRANT SELECT ON app."TickerBannerV1" TO %I', r);
    END IF;
  END LOOP;
END $$;

-- Keep callme_install_cache_triggers() aware of TickerBannerV1 for any future re-install.
CREATE OR REPLACE FUNCTION callme_install_cache_triggers() RETURNS int LANGUAGE plpgsql AS $$
DECLARE c text; n int := 0;
BEGIN
  FOREACH c IN ARRAY ARRAY['SavedLocation','AppSettings','AppUpdateSettings','AnnouncementV1',
                           'AppGuideContentV1','AppGuideUsageSectionV2','AppGuideUsageImageV1',
                           'TickerBannerV1'] LOOP
    IF to_regclass(format('app.%I', c)) IS NOT NULL THEN
      EXECUTE format('DROP TRIGGER IF EXISTS callme_cache_gen ON app.%I', c);
      EXECUTE format('CREATE TRIGGER callme_cache_gen AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON app.%I
                      FOR EACH STATEMENT EXECUTE FUNCTION callme_bump_cache_gen()', c);
      INSERT INTO public.cache_gen (collection, gen) VALUES (c, nextval('public.cache_gen_seq'))
      ON CONFLICT (collection) DO UPDATE SET gen = EXCLUDED.gen;
      n := n + 1;
    END IF;
  END LOOP;
  RETURN n;
END $$;
