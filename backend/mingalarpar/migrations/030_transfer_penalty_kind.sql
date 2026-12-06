-- TRANSFER_CANCEL_PENALTY_V1: allow PENALTY (2,000 Ks cancellation compensation)
-- in transfer_commission alongside DRIVER and ADMIN so monthly Transfer Records
-- include a dedicated Penalty section and settle all three together.
DO $$
DECLARE c text;
BEGIN
 FOR c IN
  SELECT conname
  FROM pg_constraint
  WHERE conrelid = 'transfer_commission'::regclass
    AND contype = 'c'
    AND pg_get_constraintdef(oid) LIKE '%kind%'
 LOOP
  EXECUTE format('ALTER TABLE transfer_commission DROP CONSTRAINT %I', c);
 END LOOP;
 ALTER TABLE transfer_commission
  ADD CONSTRAINT transfer_commission_kind_check
  CHECK (kind IN ('DRIVER','ADMIN','PENALTY'));
END $$;
