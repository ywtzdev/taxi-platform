-- Account identity and every financial/trip row are retained. IDs/phones remain reserved.
CREATE TABLE IF NOT EXISTS backend_account_archive (
  account_id text PRIMARY KEY REFERENCES app."UserAccount"("$id") ON DELETE RESTRICT,
  archived_by text NOT NULL, reason text NOT NULL,
  archived_at timestamptz NOT NULL DEFAULT now()
);
DO $$ BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='backend_account_archive'::regclass
    AND conname='backend_account_archive_account_id_fkey') THEN
    ALTER TABLE backend_account_archive ADD CONSTRAINT backend_account_archive_account_id_fkey
      FOREIGN KEY(account_id) REFERENCES app."UserAccount"("$id") ON DELETE RESTRICT;
  END IF;
  IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname='mingalarpar_app') THEN
    GRANT SELECT,INSERT ON backend_account_archive TO mingalarpar_app;
  END IF;
END $$;
