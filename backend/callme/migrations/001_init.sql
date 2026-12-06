-- Call Me Taxi backend schema v1 (PostgreSQL 16 + PostGIS 3)
-- Rules carried over from the Appwrite system:
--   * driver commission `balance` may go negative (settlement never blocks a finished trip)
--   * customer `wallet_balance` never goes below 0
--   * every money change is a ledger row with a unique idempotency key
CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TYPE account_role AS ENUM ('customer','driver','admin','monitor','moderator','superadmin');
CREATE TYPE order_kind   AS ENUM ('app','manual','customer');
CREATE TYPE order_status AS ENUM ('pending','accepted','in_progress','completed','cancelled','frozen','expired');
CREATE TYPE offer_status AS ENUM ('offered','expired','claimed','closed');

CREATE TABLE accounts (
  id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id          text NOT NULL UNIQUE,          -- visible business id (e.g. 1234, CID001)
  phone            text NOT NULL UNIQUE,
  name             text NOT NULL DEFAULT '',
  role             account_role NOT NULL,
  passcode_hash    text NOT NULL,                 -- argon2id(<legacy sha256 proof>)
  balance_ks       bigint NOT NULL DEFAULT 0 CHECK (balance_ks BETWEEN -100000000 AND 100000000),
  cash_wallet_ks   bigint NOT NULL DEFAULT 0 CHECK (cash_wallet_ks BETWEEN 0 AND 100000000),
  wallet_balance_ks bigint NOT NULL DEFAULT 0 CHECK (wallet_balance_ks BETWEEN 0 AND 100000000), -- customers
  vehicle_class    text NOT NULL DEFAULT '',
  car_no           text NOT NULL DEFAULT '',
  banned_until     timestamptz,
  current_device_id text NOT NULL DEFAULT '',
  fcm_token        text NOT NULL DEFAULT '',
  exempt_app_commission   boolean NOT NULL DEFAULT false,
  exempt_admin_commission boolean NOT NULL DEFAULT false,
  legacy_id        text UNIQUE,                   -- Appwrite $id, kept for migration/reconciliation
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX accounts_role_idx ON accounts (role);

CREATE TABLE sessions (
  token_hash   text PRIMARY KEY,                  -- sha256(token); raw token never stored
  account_id   bigint NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id    text NOT NULL,
  role         account_role NOT NULL,             -- role at issue time; change => SESSION_ROLE_CHANGED
  created_at   timestamptz NOT NULL DEFAULT now(),
  expires_at   timestamptz NOT NULL,
  revoked_at   timestamptz
);
CREATE INDEX sessions_account_live_idx ON sessions (account_id) WHERE revoked_at IS NULL;

-- One row per driver; written in 1-second batches by the API (see src/realtime/locations.js).
CREATE TABLE driver_locations (
  account_id  bigint PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
  geo         geography(Point,4326) NOT NULL,
  heading     real NOT NULL DEFAULT 0,
  speed       real NOT NULL DEFAULT 0,
  accuracy    real NOT NULL DEFAULT 0,
  online      boolean NOT NULL DEFAULT true,
  updated_at  timestamptz NOT NULL DEFAULT now()
) WITH (fillfactor = 70);
CREATE INDEX driver_locations_geo_idx ON driver_locations USING gist (geo);
CREATE INDEX driver_locations_updated_idx ON driver_locations (updated_at);

CREATE TABLE app_settings (
  id     boolean PRIMARY KEY DEFAULT true CHECK (id),
  data   jsonb NOT NULL
);
INSERT INTO app_settings (data) VALUES (jsonb_build_object(
  'appCommissionKs', 300,
  'adminOrderCommissionKs', 0,
  'driverOfferMs', 5000,
  'customerOfferMs', 10000,
  'globalOfferTtlMs', 120000,
  'pendingExpiryMs', 900000,
  'locationFreshMs', 120000
));

CREATE SEQUENCE order_display_seq;
CREATE TABLE orders (
  id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  display_id       text NOT NULL UNIQUE DEFAULT ('O' || lpad(nextval('order_display_seq')::text, 6, '0')),
  kind             order_kind NOT NULL,
  status           order_status NOT NULL DEFAULT 'pending',
  creator_id       bigint NOT NULL REFERENCES accounts(id),
  creator_is_staff boolean NOT NULL DEFAULT false,      -- legacy "isAdminOrder"
  driver_id        bigint REFERENCES accounts(id),
  pickup           geography(Point,4326),
  pickup_address   text NOT NULL DEFAULT '',
  dropoff          geography(Point,4326),
  dropoff_address  text NOT NULL DEFAULT '',
  note             text NOT NULL DEFAULT '',
  requested_vehicle_class text NOT NULL DEFAULT 'OTHERS',
  payment_method   text NOT NULL DEFAULT 'CASH' CHECK (payment_method IN ('CASH','WALLET')),
  app_commission_ks        integer NOT NULL DEFAULT 0 CHECK (app_commission_ks >= 0),
  admin_order_commission_ks integer NOT NULL DEFAULT 0 CHECK (admin_order_commission_ks >= 0),
  driver_commission_ks     integer NOT NULL DEFAULT 0 CHECK (driver_commission_ks >= 0),
  custom_commission_ks     integer NOT NULL DEFAULT 0 CHECK (custom_commission_ks >= 0),
  excluded_driver_ids      bigint[] NOT NULL DEFAULT '{}',
  dispatch_wave    text NOT NULL DEFAULT '',            -- '', D1..D4, GLOBAL, NONE
  dispatch_step_at timestamptz,
  operation_key    text UNIQUE,                          -- create idempotency
  created_at       timestamptz NOT NULL DEFAULT now(),
  accepted_at      timestamptz,
  arrived_at       timestamptz,
  started_at       timestamptz,
  finished_at      timestamptz,
  cancel_reason    text NOT NULL DEFAULT '',
  version          integer NOT NULL DEFAULT 0,
  legacy_id        text UNIQUE
);
-- The database itself guarantees a driver can hold only one live order.
CREATE UNIQUE INDEX orders_one_live_per_driver ON orders (driver_id) WHERE status IN ('accepted','in_progress');
CREATE INDEX orders_live_idx ON orders (status, created_at) WHERE status IN ('pending','accepted','in_progress');
CREATE INDEX orders_creator_idx ON orders (creator_id, created_at DESC);
CREATE INDEX orders_driver_idx ON orders (driver_id, created_at DESC);
CREATE INDEX orders_finished_idx ON orders (finished_at) WHERE status = 'completed';

CREATE TABLE order_offers (
  order_id     bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
  driver_id    bigint NOT NULL REFERENCES accounts(id),
  wave         text NOT NULL,
  distance_m   integer,
  offered_at   timestamptz NOT NULL DEFAULT now(),
  expires_at   timestamptz NOT NULL,
  status       offer_status NOT NULL DEFAULT 'offered',
  PRIMARY KEY (order_id, driver_id)
);
CREATE INDEX order_offers_driver_live_idx ON order_offers (driver_id) WHERE status = 'offered';

CREATE TABLE order_events (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  order_id   bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
  type       text NOT NULL,
  actor_id   bigint,
  data       jsonb NOT NULL DEFAULT '{}',
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX order_events_order_idx ON order_events (order_id, id);

-- Trip / slip: one per completed order. The fare audit is the receipt.
CREATE TABLE trips (
  order_id       bigint PRIMARY KEY REFERENCES orders(id),
  driver_id      bigint NOT NULL REFERENCES accounts(id),
  customer_total_ks bigint NOT NULL,
  fare_audit     jsonb NOT NULL,
  settlement_key text NOT NULL UNIQUE,
  settled_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX trips_driver_idx ON trips (driver_id, settled_at DESC);
CREATE INDEX trips_settled_idx ON trips (settled_at);

CREATE TYPE ledger_account AS ENUM ('balance','cash_wallet','wallet_balance','admin_commission');
CREATE TABLE ledger_entries (
  id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id      bigint REFERENCES accounts(id),      -- NULL for the global admin commission account
  ledger          ledger_account NOT NULL,
  amount_ks       bigint NOT NULL CHECK (amount_ks <> 0),
  balance_after_ks bigint,
  kind            text NOT NULL,
  order_id        bigint REFERENCES orders(id),
  idempotency_key text NOT NULL UNIQUE,
  description     text NOT NULL DEFAULT '',
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ledger_account_idx ON ledger_entries (account_id, id DESC);
CREATE INDEX ledger_created_idx ON ledger_entries (created_at);

CREATE TABLE chat_messages (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  order_id    bigint REFERENCES orders(id) ON DELETE CASCADE,
  channel     text NOT NULL CHECK (channel IN ('order','support','private')),
  sender_id   bigint NOT NULL REFERENCES accounts(id),
  recipient_id bigint REFERENCES accounts(id),
  body        text NOT NULL DEFAULT '' CHECK (length(body) <= 4000),
  media_url   text NOT NULL DEFAULT '',
  client_key  text UNIQUE,                                -- de-duplicates retried sends
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX chat_order_idx ON chat_messages (order_id, id) WHERE order_id IS NOT NULL;
CREATE INDEX chat_recipient_idx ON chat_messages (recipient_id, id);

-- Minimal durable job queue (FOR UPDATE SKIP LOCKED). Used for dispatch waves and timeouts.
CREATE TABLE jobs (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  kind       text NOT NULL,
  dedupe_key text UNIQUE,
  payload    jsonb NOT NULL DEFAULT '{}',
  run_at     timestamptz NOT NULL DEFAULT now(),
  attempts   integer NOT NULL DEFAULT 0,
  last_error text NOT NULL DEFAULT ''
);
CREATE INDEX jobs_run_at_idx ON jobs (run_at);

