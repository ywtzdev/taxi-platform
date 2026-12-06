-- Database console (/console): every change made from the console is recorded here.
CREATE TABLE IF NOT EXISTS console_audit (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  at         timestamptz NOT NULL DEFAULT now(),
  ip         text NOT NULL DEFAULT '',
  action     text NOT NULL,             -- create | update | delete | file.delete | passcode | login | login.failed | sql
  collection text NOT NULL DEFAULT '',
  doc_id     text NOT NULL DEFAULT '',
  before     jsonb,
  after      jsonb
);
CREATE INDEX IF NOT EXISTS console_audit_at_idx ON console_audit (at DESC);
CREATE INDEX IF NOT EXISTS console_audit_doc_idx ON console_audit (collection, doc_id, at DESC);
