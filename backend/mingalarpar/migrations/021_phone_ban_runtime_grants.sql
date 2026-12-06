-- New ban registry tables must be usable by the existing restricted runtime
-- role. Grant only this feature's DML; no schema/DDL or production DB grants.
DO $$ BEGIN
 IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname='mingalarpar_app') THEN
  GRANT SELECT,INSERT,UPDATE,DELETE ON backend_permanent_phone_ban,
   backend_permanent_phone_ban_account TO mingalarpar_app;
  GRANT SELECT,INSERT ON backend_phone_ban_audit TO mingalarpar_app;
  GRANT USAGE,SELECT ON SEQUENCE backend_phone_ban_audit_id_seq TO mingalarpar_app;
 END IF;
END $$;
