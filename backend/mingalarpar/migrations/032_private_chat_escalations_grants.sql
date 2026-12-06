-- Mingalarpar has no default privileges for schema public: grant the runtime and read-only console roles
-- explicit access to the escalation table created in 031 (Call Me gets this from its default ACL).
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'mingalarpar_app') THEN
    GRANT SELECT,INSERT,UPDATE,DELETE ON private_chat_escalations TO mingalarpar_app;
  END IF;
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'mingalarpar_console_ro') THEN
    GRANT SELECT ON private_chat_escalations TO mingalarpar_console_ro;
  END IF;
END $$;
