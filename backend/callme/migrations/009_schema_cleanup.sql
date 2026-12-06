-- Schema cleanup: remove what no code uses any more (checked against the Android app, the original functions,
-- their modules and callme-core itself). Data of removed parts is in the nightly Dropbox backup.
--   * RideLocationPrivateV1: replaced by the native live tracking tables (migration 004)
--   * Customer: 6 attributes never read or written (gender, email, accountStatus, defaultPaymentMethod,
--     lastLoginAt, legacyCustomerAccountId)
--   * 4 lookup indexes on fields that are never searched (every write paid for them)
DO $$
DECLARE
  dead_attrs text[] := ARRAY['gender','email','accountStatus','defaultPaymentMethod','lastLoginAt','legacyCustomerAccountId'];
  dead_idx text[][] := ARRAY[['RideOrder','idx_visible_id'],['TripRecord','idx_visible_id'],
                             ['PushDeliveryState','idx_fingerprint'],['CustomerOrder','customer_order_customer']];
  a text; i int;
BEGIN
  IF to_regclass('app."_schema"') IS NULL THEN RETURN; END IF;   -- fresh database: nothing imported yet

  DROP TABLE IF EXISTS app."RideLocationPrivateV1";
  DELETE FROM app."_schema" WHERE collection = 'RideLocationPrivateV1';

  IF to_regclass('app."Customer"') IS NOT NULL THEN
    FOREACH a IN ARRAY dead_attrs LOOP
      EXECUTE format('ALTER TABLE app."Customer" DROP COLUMN IF EXISTS %I', a);
    END LOOP;
    UPDATE app."_schema" SET schema = jsonb_set(schema, '{attributes}',
      (SELECT coalesce(jsonb_agg(x ORDER BY o), '[]'::jsonb) FROM jsonb_array_elements(schema->'attributes') WITH ORDINALITY t(x, o)
        WHERE NOT (x->>'key' = ANY (dead_attrs))))
    WHERE collection = 'Customer';
  END IF;

  FOR i IN 1 .. array_length(dead_idx, 1) LOOP
    EXECUTE format('DROP INDEX IF EXISTS app.%I', left(dead_idx[i][1] || '_' || dead_idx[i][2], 63));
    UPDATE app."_schema" SET schema = jsonb_set(schema, '{indexes}',
      (SELECT coalesce(jsonb_agg(x ORDER BY o), '[]'::jsonb) FROM jsonb_array_elements(coalesce(schema->'indexes', '[]'::jsonb)) WITH ORDINALITY t(x, o)
        WHERE x->>'key' <> dead_idx[i][2]))
    WHERE collection = dead_idx[i][1];
  END LOOP;
END $$;
