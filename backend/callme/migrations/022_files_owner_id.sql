-- Record uploader ownership on stored media files so non-staff users can only delete their own uploads.
DO $$ BEGIN
  IF to_regclass('app."_files"') IS NULL THEN RETURN; END IF;
  ALTER TABLE app._files ADD COLUMN IF NOT EXISTS owner_id text;
END $$;
