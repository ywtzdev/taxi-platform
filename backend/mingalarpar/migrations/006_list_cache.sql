-- Read-mostly collections (saved places, settings, guide, announcements) are listed on almost every screen
-- but change a few times a day. Every write bumps a generation number (statement trigger, unique sequence
-- value even for rolled-back writes); the API caches list results per generation. A transaction always
-- reads the generation from its own snapshot, so a cached result is exactly what the query would return.
CREATE SEQUENCE IF NOT EXISTS cache_gen_seq;
CREATE TABLE IF NOT EXISTS cache_gen (collection text PRIMARY KEY, gen bigint NOT NULL);

CREATE OR REPLACE FUNCTION callme_bump_cache_gen() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO public.cache_gen (collection, gen) VALUES (TG_TABLE_NAME, nextval('public.cache_gen_seq'))
  ON CONFLICT (collection) DO UPDATE SET gen = EXCLUDED.gen;
  RETURN NULL;
END $$;

CREATE OR REPLACE FUNCTION callme_install_cache_triggers() RETURNS int LANGUAGE plpgsql AS $$
DECLARE c text; n int := 0;
BEGIN
  FOREACH c IN ARRAY ARRAY['SavedLocation','AppSettings','AppUpdateSettings','AnnouncementV1',
                           'AppGuideContentV1','AppGuideUsageSectionV2','AppGuideUsageImageV1'] LOOP
    IF to_regclass(format('app.%I', c)) IS NOT NULL THEN
      EXECUTE format('DROP TRIGGER IF EXISTS callme_cache_gen ON app.%I', c);
      EXECUTE format('CREATE TRIGGER callme_cache_gen AFTER INSERT OR UPDATE OR DELETE OR TRUNCATE ON app.%I
                      FOR EACH STATEMENT EXECUTE FUNCTION callme_bump_cache_gen()', c);
      INSERT INTO cache_gen (collection, gen) VALUES (c, nextval('cache_gen_seq'))
      ON CONFLICT (collection) DO UPDATE SET gen = EXCLUDED.gen;
      n := n + 1;
    END IF;
  END LOOP;
  RETURN n;
END $$;

SELECT callme_install_cache_triggers();
