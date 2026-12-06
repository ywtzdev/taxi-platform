-- Appwrite TablesDB reports these six attributes as varchar (not the older string).
-- Preserve imported JSON string values exactly while correcting the original JSONB fallback.
DO $migration$
DECLARE col record;
BEGIN
  FOR col IN SELECT column_name FROM information_schema.columns
    WHERE table_schema='app' AND table_name='VehicleClassLockV1' AND data_type='jsonb'
      AND column_name IN ('userAccountId','userId','phone','vehicleClass','lockedAt','source')
  LOOP
    IF EXISTS (SELECT 1 FROM app."VehicleClassLockV1" v
      WHERE to_jsonb(v)->col.column_name IS NOT NULL
        AND jsonb_typeof(to_jsonb(v)->col.column_name) NOT IN ('string','null')) THEN
      RAISE EXCEPTION 'Vehicle class lock contains a non-string value; manual review required';
    END IF;
    EXECUTE format('ALTER TABLE app."VehicleClassLockV1" ALTER COLUMN %I TYPE text USING %I #>> ''{}''',col.column_name,col.column_name);
  END LOOP;
END
$migration$;
