# Mingalarpar Taxi — Product & Platform Tour

<p align="left">
  <img src="../assets/mingalarpar-icon.png" alt="Mingalarpar Taxi icon" width="72" height="72" />
</p>

- **Status:** Live in Yangon, Myanmar
- **Google Play:** [Mingalarpar Taxi (`com.chris.mingalarpar`)](https://play.google.com/store/apps/details?id=com.chris.mingalarpar)
- **Android Stack:** Kotlin, Jetpack Compose, Material 3, Coroutines/Flow, Google Maps SDK, FCM, shared `:core` module (`v1.8.6`)
- **Backend Stack:** Isolated `callme-core` deployment (Node.js 22, Fastify, PostgreSQL 16 + PostGIS, WebSocket realtime, durable Postgres job queue, Caddy mTLS) sharing **83** byte-identical backend modules with Call Me Taxi
- **Full Technical Postmortem:** [case-studies/mingalarpar/](../case-studies/mingalarpar/)

---

## Built on One Core, Tailored to Distinct Operations

Mingalarpar Taxi shares the same reliability core, security model, and `:core` Android foundation as Call Me Taxi, while running on its own dedicated server, database, and Firebase project to enforce its own business rules:

| Feature Area | Mingalarpar Implementation |
|---|---|
| **Vehicle Classes (EV / Standard)** | Drivers declare vehicle class once with server-enforced lock. Riders select a class with transparent surcharge; dispatch filters offers strictly to matching vehicles. |
| **Dedicated SOS Channel** | Drivers or riders can raise an emergency alert as soon as a trip is accepted. Operations staff receive a red banner and alarm-grade notification backed by an acknowledgement ledger. |
| **Coin Rewards Economy** | Every coin earn/spend writes to an append-only ledger; redemptions require threshold validation and staff approval on the same idempotent finance path as wallets. |
| **Automatic Order Recovery** | Unaccepted orders auto-freeze at **3 minutes** via race-safe serialisable transaction plus a bounded 1-minute watchdog. Customer orders waiting for staff review auto-release citywide after **30 seconds**. |
| **Independent Scheduled Lane** | Pre-booked rides run in a separate category from regular trips: drivers currently on a regular trip can still receive and accept scheduled rides, and holding a scheduled booking never blocks regular dispatch. Reminders fire at 30 min and 20 min before pickup. |
| **Staff Repeat & Active Orders** | Operations staff (Super Admin, Admin, Monitor) can repeat dispatch or inspect active orders directly from the driver screen (inline audio, phone call, trip chat, cancel), with Repeat strictly capped by race-safe Auto-Cancel deadlines. |

---

## Shared Platform Parity with Call Me Taxi

- **Two-stage pickup chat flow:** `START_ORDER` posts *Arrived & Waiting* (with Google Maps link) in private trip chat; crossing 100 m transitions to *Departed* (text-only) cleanly across both local and transferred trips.
- **Cross-company order federation:** Regular, distance (D1–D7 rings + vehicle class rules), and scheduled orders transfer seamlessly between Mingalarpar Taxi and Call Me Taxi with mirrored ledgers, dual-Admin commission settlement, and automatic popup clearing on the sending fleet.
- **Unified identity & security rules:** Permanent delete (retired archive mode) frees the phone number while preserving trip history as `<Name> (Deleted)` and enforcing permanent HMAC phone bans; newest login automatically signs out the older device.
- **Phone-call audio silence, safe force-update deferral, instant chat read/unread sync, and GPS anti-spoofing / road-gap meter protection** shared directly through the unified Android repo and 83 shared backend modules.

---

## Production Verification Snapshot

- **Live scale:** 930+ accounts, 10,000+ orders, 5,800+ completed trips, 6,150+ stored media files.
- **Android unit tests:** 336 Mingalarpar + 130 shared `:core` tests passing, 0 Release Lint errors.
- **End-to-end verification:** 42-check customer POV integration suite (registration → approval → fare → booking → nearest driver → accept → tracking → cancel fees → SOS → permanent delete → re-registration), 80-order continuous FCM/realtime audit (0 failures), and 100/100 concurrent burst test (0 errors).
- **Backup verification:** Isolated ephemeral PostGIS restore drill completed in **7 seconds with 0 errors**, verified against live row counts, wallet sums, SHA-256 checksums, and media parity.
