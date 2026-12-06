-- Edits made OUTSIDE callme-core (Adminer, psql, any SQL tool) must reach the apps like Appwrite-console edits do.
-- callme-core's own connections identify as application_name 'callme-core*' and publish realtime themselves after
-- commit; every other connection's row changes are announced here (NOTIFY 'rt' with a reference; the realtime
-- process loads the current document and sends it to the subscribed apps). GPS tables are skipped (app-only).
CREATE OR REPLACE FUNCTION callme_rt_external() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE r record;
BEGIN
  IF coalesce(current_setting('application_name', true), '') LIKE 'callme-core%' THEN RETURN NULL; END IF;
  IF TG_OP = 'DELETE' THEN r := OLD; ELSE r := NEW; END IF;
  PERFORM pg_notify('rt', json_build_object('c', TG_TABLE_NAME,
    't', CASE TG_OP WHEN 'INSERT' THEN 'create' WHEN 'UPDATE' THEN 'update' ELSE 'delete' END,
    'ref', to_jsonb(r) ->> '$id')::text);
  RETURN NULL;
END $$;

CREATE OR REPLACE FUNCTION callme_install_rt_triggers() RETURNS int LANGUAGE plpgsql AS $$
DECLARE t text; n int := 0;
BEGIN
  FOR t IN SELECT c.relname FROM pg_class c JOIN pg_namespace s ON s.oid = c.relnamespace
           WHERE s.nspname = 'app' AND c.relkind = 'r' AND c.relname NOT LIKE '\_%'
             AND c.relname NOT IN ('ActiveDriverLocation', 'RideLocationPrivateV1') LOOP
    EXECUTE format('DROP TRIGGER IF EXISTS callme_rt_external ON app.%I', t);
    EXECUTE format('CREATE TRIGGER callme_rt_external AFTER INSERT OR UPDATE OR DELETE ON app.%I
                    FOR EACH ROW EXECUTE FUNCTION callme_rt_external()', t);
    n := n + 1;
  END LOOP;
  RETURN n;
END $$;

SELECT callme_install_rt_triggers();
