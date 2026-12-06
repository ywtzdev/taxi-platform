-- Track driver-initiated order declines separately from creator-configured exclusions,
-- so RE_ALERT_ORDER (Creator Repeat) restores declined drivers while preserving creator exclusions.
CREATE TABLE IF NOT EXISTS order_driver_declines (
  order_id text NOT NULL,
  identity text NOT NULL,
  declined_at bigint NOT NULL DEFAULT (extract(epoch FROM now()) * 1000)::bigint,
  PRIMARY KEY (order_id, identity)
);

CREATE INDEX IF NOT EXISTS order_driver_declines_order_idx
  ON order_driver_declines (order_id);
