# Porting status (v0.1)

## Done and tested
| Area | Status | Proof |
|---|---|---|
| Schema (accounts, sessions, orders, offers, trips, ledger, chat, jobs) | ✅ | migrations/001_init.sql |
| Login: argon2id(sha256 proof), device lock + takeover, ban, role-from-DB | ✅ | test/core.test.js |
| Order lifecycle: create (app/manual/customer) → offer → accept → arrived → start → complete → slip | ✅ | core + load tests |
| Dispatch D1–D4 (1 km bands, ≤4 km, exclusive) → GLOBAL (no GPS needed) | ✅ | core test, PostGIS KNN |
| Atomic accept, one live order per driver (DB unique index) | ✅ | 40-driver race test |
| Commission rules | ✅ identical to Appwrite | 20,000-case differential test vs original source |
| Meter fare validation (start, distance steps, waiting >10 min, extras, demand, minus) | ✅ | core test |
| Idempotent settlement + ledger (driver balance may go negative; customer wallet ≥ 0) | ✅ | 5 concurrent completes → 1 settlement |
| Customer wallet payment split min(balance, total) | ✅ | core test |
| Chat (order / support / private), de-duplicated sends | ✅ | core test |
| Realtime WebSocket (NOTIFY after commit), live map tick, order tracking | ✅ | realtime test |
| Reports as SQL aggregates | ✅ | REPORT_DAILY |
| FCM push (offers, accept, chat, complete) | ✅ code, needs real credentials on VPS | |

## Not ported yet (from the Appwrite functions)
- Dong fixed customer fare, special pricing capture, multi-stop fare, legacy "full preset commission" cost.
- Customer cancel compensation rules, staff-first 30 s for customer orders, VIP dispatch, ice/freeze flows.
- Withdrawals / top-up review / redeem codes / admin commission clear & approvals (ledger is ready for them).
- Announcements (audio), app-update push, guide/terms content, saved places, fare quote + road route.
- Scheduled order T-30 / T-20 alerts (job queue is ready: add a `scheduled_alert` handler).
- Remaining staff actions (114 server actions exist in business-ops; 24 are ported).

## Android changes needed
1. `V39BusinessApi.execute()` → POST `https://API_DOMAIN/v1/action` with the same JSON (contract kept).
2. Replace 236 direct `databases.*` calls (65 files) with actions — repository by repository.
3. Replace Appwrite Realtime (16 places) with one WebSocket `/v1/ws` (`sub`, `area`, `loc` messages).
4. Driver GPS: send `{t:'loc',lat,lng,h,s,acc}` on the socket (3 s on trip, 5 s idle); `/v1/location` as fallback.
5. Login: stop reading `UserAccount.passcode` on the phone; only `ISSUE_SESSION`.

## Data migration (Appwrite → Postgres)
Export each collection through the Appwrite API, keep `$id` in `legacy_id`, import passcodes as
`argon2id(stored sha256)` (plain-text legacy passcodes: hash with sha256 first). Re-run 3× as a
dry run, compare balance totals and trip counts before the real cutover.
