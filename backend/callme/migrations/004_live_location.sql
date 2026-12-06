-- Live tracking (native). Ride GPS points are short-lived: UNLOGGED = no WAL fsync per update;
-- after a crash they are empty and the phones re-publish within seconds.
CREATE UNLOGGED TABLE live_customer_points (
  order_id text PRIMARY KEY,
  customer_user_id text NOT NULL,
  driver_user_id text NOT NULL,
  lat double precision NOT NULL, lng double precision NOT NULL, accuracy double precision NOT NULL,
  fix_at bigint NOT NULL, received_at bigint NOT NULL
);
CREATE TABLE live_location_requests (
  request_id text PRIMARY KEY,
  order_id text NOT NULL, creator_user_id text NOT NULL, driver_user_id text NOT NULL,
  requested_at bigint NOT NULL, expires_at bigint NOT NULL, next_allowed_at bigint NOT NULL,
  state text NOT NULL CHECK (state IN ('PENDING','READY')),
  url text, fix_at bigint
);
CREATE INDEX live_location_requests_order ON live_location_requests (order_id, requested_at DESC);
CREATE TABLE live_driver_capability (user_id text PRIMARY KEY, registered_at bigint NOT NULL);
