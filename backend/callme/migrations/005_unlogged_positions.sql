-- Driver positions are rewritten every 3-60 s by each online driver; durability per write only costs an
-- fsync each time. After a crash the table is empty and refills within a minute (same as the importer does).
DO $$ BEGIN
  IF to_regclass('app."ActiveDriverLocation"') IS NOT NULL
     AND (SELECT relpersistence FROM pg_class WHERE oid = to_regclass('app."ActiveDriverLocation"')) = 'p' THEN
    ALTER TABLE app."ActiveDriverLocation" SET UNLOGGED;
  END IF;
END $$;
