-- Active User boost per time of day (Myanmar time): AppSettings.activeUserBoostSlots = JSON
-- [{"start":"04:00","end":"05:00","amount":100}, ...]. Outside every slot the single amount applies.
DO $$
BEGIN
  IF to_regclass('app."AppSettings"') IS NULL THEN RETURN; END IF;
  ALTER TABLE app."AppSettings" ADD COLUMN IF NOT EXISTS "activeUserBoostSlots" text DEFAULT '';
  UPDATE app."_schema" SET schema = jsonb_set(schema, '{attributes}', (schema->'attributes') || jsonb_build_array(jsonb_build_object(
      'key', 'activeUserBoostSlots', 'type', 'string', 'size', 4000, 'required', false, 'array', false, 'default', '', 'status', 'available')))
    WHERE collection = 'AppSettings' AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(schema->'attributes') a WHERE a->>'key' = 'activeUserBoostSlots');
END $$;
