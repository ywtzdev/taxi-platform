ALTER TABLE jobs ADD COLUMN IF NOT EXISTS locked_at timestamptz;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS locked_by text;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS dead_at timestamptz;
CREATE INDEX IF NOT EXISTS jobs_ready_idx ON jobs (run_at,id) WHERE dead_at IS NULL;
CREATE TABLE IF NOT EXISTS worker_heartbeat (
  worker_id text PRIMARY KEY, updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS command_receipts (
  actor_id text NOT NULL, function_id text NOT NULL, operation_key text NOT NULL,
  payload_hash text NOT NULL, response jsonb, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(actor_id,function_id,operation_key)
);
ALTER TABLE app._files ADD COLUMN IF NOT EXISTS owner_id text;
ALTER TABLE app._files ADD COLUMN IF NOT EXISTS deleted_at timestamptz;
