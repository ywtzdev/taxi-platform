-- Mingalarpar has no default privileges for schema public: grant the runtime and read-only console roles
-- explicit access to order_driver_declines (034). Applied by hand on 2026-12-03 14:22 UTC right after 034;
-- this file keeps fresh databases and restores identical. GRANT is idempotent.
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'mingalarpar_app') THEN
    GRANT SELECT,INSERT,UPDATE,DELETE ON order_driver_declines TO mingalarpar_app;
  END IF;
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'mingalarpar_console_ro') THEN
    GRANT SELECT ON order_driver_declines TO mingalarpar_console_ro;
  END IF;
END $$;
