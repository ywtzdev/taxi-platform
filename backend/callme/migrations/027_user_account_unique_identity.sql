-- One account per phone and per user number (Mingalarpar already enforces both).
-- On 2026-10-29 the Appwrite import created two pairs of same-phone accounts; every login for those phones
-- then failed with "UserAccount.phone must identify one record" (IDENTITY_AMBIGUOUS). The never-used copies
-- were removed on 2026-12-02 (backup: /var/backups/callme/manual-20261202-duplicate-accounts). A racing
-- double registration now gets 409 document_already_exists instead of creating a second account.
DO $$ BEGIN
  IF to_regclass('app."UserAccount"') IS NULL THEN RETURN; END IF;
  CREATE UNIQUE INDEX IF NOT EXISTS "UserAccount_ua_phone_unique_v1" ON app."UserAccount" (phone);
  CREATE UNIQUE INDEX IF NOT EXISTS callme_user_id_unique ON app."UserAccount" ("userId");
END $$;
