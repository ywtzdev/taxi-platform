-- Testing-only application feature; no foreign keys into another company's data.
CREATE TABLE federation_transfer (
 id text PRIMARY KEY, local_role text NOT NULL CHECK(local_role IN ('origin','destination')),
 origin text NOT NULL, destination text NOT NULL, local_order_id text NOT NULL UNIQUE,
 remote_order_id text NOT NULL, state text NOT NULL CHECK(state IN
 ('transferring','pending','accepting','accepted','in_progress','completed','cancelled','expired')),
 version bigint NOT NULL DEFAULT 1, peer_version bigint NOT NULL DEFAULT 0,
 target_sequence bigint NOT NULL DEFAULT 0, creator jsonb NOT NULL, driver jsonb,
 order_data jsonb NOT NULL, expires_at timestamptz NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX federation_transfer_state ON federation_transfer(state,expires_at);
CREATE TABLE federation_outbox (
 sequence bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 id text NOT NULL UNIQUE, transfer_id text NOT NULL REFERENCES federation_transfer(id),
 kind text NOT NULL, data jsonb NOT NULL, attempts integer NOT NULL DEFAULT 0,
 run_at timestamptz NOT NULL DEFAULT now(), lease_until timestamptz,
 delivered_at timestamptz, last_error text
);
CREATE INDEX federation_outbox_due ON federation_outbox(run_at) WHERE delivered_at IS NULL;
CREATE TABLE federation_inbox (
 sender text NOT NULL, id text NOT NULL, body_hash char(64) NOT NULL,
 result jsonb NOT NULL, received_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY(sender,id)
);
CREATE TABLE federation_nonce (
 sender text NOT NULL, nonce text NOT NULL, expires_at timestamptz NOT NULL,
 PRIMARY KEY(sender,nonce)
);
CREATE TABLE federation_accept_intent (
 id text PRIMARY KEY, transfer_id text NOT NULL REFERENCES federation_transfer(id),
 driver_id text NOT NULL, request_hash char(64) NOT NULL,
 state text NOT NULL CHECK(state IN ('pending','committed','aborted')),
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE federation_operation (
 actor_id text NOT NULL, operation_key text NOT NULL, order_id text NOT NULL,
 transfer_id text NOT NULL REFERENCES federation_transfer(id), PRIMARY KEY(actor_id,operation_key)
);
CREATE TABLE federation_media_acl (
 transfer_id text NOT NULL REFERENCES federation_transfer(id), bucket text NOT NULL, file_id text NOT NULL,
 PRIMARY KEY(transfer_id,bucket,file_id)
);
CREATE TABLE federation_chat (
 transfer_id text NOT NULL REFERENCES federation_transfer(id), message_id text NOT NULL,
 sender_tenant text NOT NULL, local_message_id text NOT NULL, PRIMARY KEY(sender_tenant,message_id)
);
DO $$
DECLARE field text;
BEGIN
 IF to_regclass('app."RideOrder"') IS NOT NULL THEN
  FOREACH field IN ARRAY ARRAY['transferId','transferDirection','transferOrigin','transferDestination','transferStatus','transferCreatorPhone','transferDriverPhone'] LOOP
   EXECUTE format('ALTER TABLE app."RideOrder" ADD COLUMN IF NOT EXISTS %I varchar(128)',field);
   UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||
    jsonb_build_array(jsonb_build_object('key',field,'type','string','status','available','required',false,'array',false,'size',128,'default',null)))
    WHERE collection='RideOrder' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'=field);
  END LOOP;
 END IF;
 IF to_regclass('app."ChatMessage"') IS NOT NULL THEN
  ALTER TABLE app."ChatMessage" ADD COLUMN IF NOT EXISTS "transferId" varchar(128);
  UPDATE app._schema SET schema=jsonb_set(schema,'{attributes}',coalesce(schema->'attributes','[]'::jsonb)||
   jsonb_build_array(jsonb_build_object('key','transferId','type','string','status','available','required',false,'array',false,'size',128,'default',null)))
   WHERE collection='ChatMessage' AND NOT EXISTS(SELECT 1 FROM jsonb_array_elements(coalesce(schema->'attributes','[]'::jsonb)) a WHERE a->>'key'='transferId');
 END IF;
 IF EXISTS(SELECT 1 FROM pg_roles WHERE rolname='mingalarpar_app') THEN
  GRANT SELECT,INSERT,UPDATE,DELETE ON federation_transfer,federation_outbox,federation_inbox,federation_nonce,
   federation_accept_intent,federation_operation,federation_media_acl,federation_chat TO mingalarpar_app;
  GRANT USAGE,SELECT ON SEQUENCE federation_outbox_sequence_seq TO mingalarpar_app;
 END IF;
END $$;
