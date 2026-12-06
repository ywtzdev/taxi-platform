-- v0.1 prototype tables are replaced by schema "app" (production data model, run by the original code).
DROP TABLE IF EXISTS order_offers, order_events, trips, ledger_entries, chat_messages, driver_locations, sessions, orders, accounts, app_settings CASCADE;
DROP SEQUENCE IF EXISTS order_display_seq;
DROP TYPE IF EXISTS account_role, order_kind, order_status, offer_status, ledger_account;
