-- TRANSFER_COMMISSION_V1: commission owed between the two companies for transferred orders,
-- and the two-sided settlement (netting) of those records. Both companies keep their own copy.
CREATE TABLE IF NOT EXISTS transfer_commission (
 transfer_id text PRIMARY KEY REFERENCES federation_transfer(id),
 kind text NOT NULL CHECK(kind IN ('DRIVER','ADMIN')),
 payer text NOT NULL CHECK(payer IN ('callme','mingalarpar')),
 payee text NOT NULL CHECK(payee IN ('callme','mingalarpar') AND payee<>payer),
 amount_ks bigint NOT NULL CHECK(amount_ks>0 AND amount_ks<=10000000),
 creator_credit_ks bigint NOT NULL DEFAULT 0 CHECK(creator_credit_ks>=0),
 origin_display text NOT NULL DEFAULT '', destination_display text NOT NULL DEFAULT '',
 creator jsonb NOT NULL, driver jsonb,
 settlement_id text,
 completed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS transfer_commission_open ON transfer_commission(completed_at) WHERE settlement_id IS NULL;
CREATE INDEX IF NOT EXISTS transfer_commission_settlement ON transfer_commission(settlement_id);
CREATE INDEX IF NOT EXISTS transfer_commission_month ON transfer_commission(kind,completed_at);
CREATE TABLE IF NOT EXISTS transfer_settlement (
 id text PRIMARY KEY, created_tenant text NOT NULL CHECK(created_tenant IN ('callme','mingalarpar')),
 created_by jsonb NOT NULL, status text NOT NULL CHECK(status IN ('pending','completed','rejected')),
 callme_owes bigint NOT NULL, mingalarpar_owes bigint NOT NULL,
 net_payer text NOT NULL DEFAULT '', net_amount bigint NOT NULL,
 item_count integer NOT NULL, transfer_ids text[] NOT NULL, note text NOT NULL DEFAULT '',
 approvals jsonb NOT NULL DEFAULT '[]', rejection jsonb,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(), completed_at timestamptz
);
CREATE UNIQUE INDEX IF NOT EXISTS transfer_settlement_one_pending ON transfer_settlement((true)) WHERE status='pending';
CREATE TABLE IF NOT EXISTS transfer_settlement_outbox (
 sequence bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, id text NOT NULL UNIQUE,
 settlement_id text NOT NULL REFERENCES transfer_settlement(id), kind text NOT NULL, data jsonb NOT NULL,
 attempts integer NOT NULL DEFAULT 0, run_at timestamptz NOT NULL DEFAULT now(), lease_until timestamptz,
 delivered_at timestamptz, last_error text
);
CREATE INDEX IF NOT EXISTS transfer_settlement_outbox_due ON transfer_settlement_outbox(sequence) WHERE delivered_at IS NULL;
DO $$
DECLARE r text;
BEGIN
 FOREACH r IN ARRAY ARRAY['callme_app','mingalarpar_app'] LOOP
  IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname=r) THEN
   EXECUTE format('GRANT SELECT,INSERT,UPDATE ON transfer_commission,transfer_settlement,transfer_settlement_outbox TO %I',r);
   EXECUTE format('GRANT USAGE,SELECT ON SEQUENCE transfer_settlement_outbox_sequence_seq TO %I',r);
  END IF;
 END LOOP;
 FOREACH r IN ARRAY ARRAY['callme_console_ro','mingalarpar_console_ro'] LOOP
  IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname=r) THEN
   EXECUTE format('GRANT SELECT ON transfer_commission,transfer_settlement TO %I',r);
  END IF;
 END LOOP;
END $$;
