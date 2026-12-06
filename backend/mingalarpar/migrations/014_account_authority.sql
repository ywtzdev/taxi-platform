CREATE TABLE IF NOT EXISTS backend_audit (
  id bigserial PRIMARY KEY, actor_id text NOT NULL, action text NOT NULL,
  target_id text NOT NULL, detail jsonb NOT NULL DEFAULT '{}', created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS backend_audit_target ON backend_audit(target_id,created_at);
CREATE UNIQUE INDEX IF NOT EXISTS mingalar_user_id_unique ON app."UserAccount"("userId");
ALTER TABLE app."UserAccount" ADD CONSTRAINT mingalar_customer_wallet_nonnegative CHECK(coalesce("customerTripBalance",0)>=0);
ALTER TABLE app."UserAccount" ADD CONSTRAINT mingalar_coins_nonnegative CHECK(coalesce("coinBalance",0)>=0);
