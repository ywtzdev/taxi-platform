-- Demands a driver adds on a fixed-price Customer order (start + destination) during the trip:
-- RideOrder.customerDemandFare (Ks) is shown to the Customer live (realtime) on top of the fixed price.
DO $$
BEGIN
  IF to_regclass('app."RideOrder"') IS NULL THEN RETURN; END IF;
  ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS "customerDemandFare" bigint DEFAULT 0;
  UPDATE app."_schema" SET schema = jsonb_set(schema, '{attributes}', (schema->'attributes') || jsonb_build_array(jsonb_build_object(
      'key', 'customerDemandFare', 'type', 'integer', 'min', 0, 'max', 100000000, 'required', false, 'array', false, 'default', 0, 'status', 'available')))
    WHERE collection = 'RideOrder' AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(schema->'attributes') a WHERE a->>'key' = 'customerDemandFare');
END $$;
