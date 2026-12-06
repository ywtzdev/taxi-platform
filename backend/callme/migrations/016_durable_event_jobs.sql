ALTER TABLE jobs ADD COLUMN IF NOT EXISTS locked_at timestamptz;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS locked_by text;
ALTER TABLE jobs ADD COLUMN IF NOT EXISTS dead_at timestamptz;
CREATE INDEX IF NOT EXISTS jobs_ready_idx ON jobs(run_at,id) WHERE dead_at IS NULL;
CREATE TABLE IF NOT EXISTS worker_heartbeat (
  worker_id text PRIMARY KEY, updated_at timestamptz NOT NULL DEFAULT now()
);
