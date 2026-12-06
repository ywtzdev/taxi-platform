-- Explicit staff resets only. Do not re-onboard every imported blank legacy profile.
CREATE TABLE IF NOT EXISTS backend_account_vehicle_reset (
  account_id text PRIMARY KEY REFERENCES app."UserAccount"("$id") ON DELETE RESTRICT,
  reset_by text NOT NULL,
  reason text NOT NULL,
  reset_at timestamptz NOT NULL DEFAULT now()
);
DO $$ BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='backend_account_vehicle_reset'::regclass
    AND conname='backend_account_vehicle_reset_account_id_fkey') THEN
    ALTER TABLE backend_account_vehicle_reset ADD CONSTRAINT backend_account_vehicle_reset_account_id_fkey
      FOREIGN KEY(account_id) REFERENCES app."UserAccount"("$id") ON DELETE RESTRICT;
  END IF;
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='mingalarpar_app') THEN
    GRANT SELECT,INSERT,UPDATE,DELETE ON backend_account_vehicle_reset TO mingalarpar_app;
  END IF;
END $$;
