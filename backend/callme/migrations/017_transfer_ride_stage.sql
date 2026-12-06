-- Additive, presentation-only transfer stage. No trip/assignment/money rows are rewritten.
-- Guarded like 012: on a fresh database the app schema is created later by the importer.
DO $$
BEGIN
  IF to_regclass('app."RideOrder"') IS NULL THEN RETURN; END IF;
  ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "transferRideStage" varchar(128);
  UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||
   jsonb_build_array(jsonb_build_object('key','transferRideStage','type','string','status','available','required',false,'array',false,'size',128,'default',null)))
  WHERE collection='RideOrder' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'='transferRideStage');
END $$;
