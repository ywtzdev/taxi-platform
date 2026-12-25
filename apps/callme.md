# Call Me Taxi — Product & Platform Tour

<p align="left">
  <img src="../assets/callme-icon.png" alt="Call Me Taxi icon" width="72" height="72" />
</p>

- **Status:** Live in Yangon, Myanmar
- **Google Play:** [Call Me Taxi (`com.christayza.pickuptaxi`)](https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi)
- **Android Stack:** Kotlin, Jetpack Compose, Material 3, Coroutines/Flow, Google Maps SDK, FCM, shared `:core` module (`v1.8.6`)
- **Backend Stack:** Self-hosted `callme-core` (Node.js 22, Fastify, PostgreSQL 16 + PostGIS, WebSocket realtime, durable Postgres job queue, Caddy mTLS)
- **Full Technical Postmortem:** [case-studies/callme/](../case-studies/callme/)

---

## One APK, Five Operational Roles

Call Me Taxi ships a single production Android APK whose navigation, permissions, and server-side collection policies adapt dynamically to the signed-in role:

| Role | Core Capabilities |
|---|---|
| **Customer** | Book pickup-only (metered) or pickup + destination (fixed road-route price); live driver map tracking; trip chat with voice/photo support; live surcharge visibility (cargo, airport, waiting); trip receipts & history. |
| **Driver** | Online availability foreground service; incoming order audio popup with server-enforced fair accept lock; live GPS + road-gap-bridged trip meter; two-stage Arrived/Departed chat updates; in-app wallet, top-up receipts, redeem codes, and daily earnings reports. |
| **Monitor** | Live dispatch oversight; customer order review and release; driver-screen active orders sheet (repeat, cancel, inline voice playback, direct call, trip chat join). |
| **Admin** | Account approval & permanent deletion; wallet/deposit review & direct adjustments; redeem code issuance; cross-company transfer commission settlement approval; pricing and boost configuration. |
| **Super Admin** | Full platform governance, read-only oversight of cross-company settlements, role management, and system-wide announcements. |

---

## Key Workflows & Product Rules

### 1. Fair Real-Time Dispatch
- **Two-wave global broadcast:** Free and VIP drivers hear new orders first; busy drivers already on a trip receive the offer 5 seconds later.
- **Server-enforced accept lock:** Normal drivers hear the order intro + voice note + 3-second countdown before `ACCEPT` unlocks (VIP drivers have 0 s lock). The lock deadline is checked on the server so modified or outdated clients cannot accept early.
- **Expanding distance rings:** Distance orders probe `1 km → 2 km → 3 km → 4 km` before expanding citywide, skipping empty rings automatically.
- **Nearest-driver customer offers:** Customer bookings offer to one nearest eligible driver at a time instead of flooding the fleet.

### 2. Trip Meter & Private Chat Lifecycle
- **Two-stage pickup confirmation:** Starting an order posts an *Arrived & Waiting* notice with a Google Maps link into private trip chat; once the vehicle moves past 100 m, it automatically transitions to *Departed* and locks cancellation fees.
- **Unified cancellation policy:** Free cancel while searching; once a driver is assigned, cancel selects Free, 2,000 Ks driver compensation, or commission deduction—locked upon driver arrival/departure.
- **Phone-call audio silence:** Order alerts, intros, and voice recordings mute automatically while a cellular or VoIP call is active (`AudioManager.mode`, zero extra permissions) without disrupting countdown timers or user preferences.
- **Safe force-update deferral:** Mandatory app updates defer politely when a driver is mid-trip or holds an upcoming scheduled ride, triggering only after the trip closes.

### 3. Wallet, Identity & Cross-Company Transfers
- **Server-owned finance:** Wallet balances, trip commissions, redeem codes, and top-up reviews run inside serialisable PostgreSQL transactions with idempotency keys. Both client and server block duplicate pending deposit requests until staff review the open request.
- **Strict identity hygiene:** One live account per phone number across all Myanmar formats (`09…`, `+959…`), permanent phone-ban enforcement via HMAC registry, retired User IDs never reused, and English-only Title-Case normalization with driver-safe live cascade rename.
- **Sister-company transfer network:** Unaccepted local, distance, or scheduled orders can be transferred to **Mingalarpar Taxi** over an HMAC-signed peer link with mirrored commission/penalty ledgers (see [Cross-Company Federation](../architecture/CROSS_COMPANY_FEDERATION.md)).

---

## Production Verification Snapshot

- **Android unit tests:** 373 Call Me + 130 shared `:core` tests passing, 0 Release Lint errors.
- **Backend integration tests:** Real PostgreSQL 16 + PostGIS test suite covering dispatch, serialisable accept races, wallets, identity rules, federation, and GPS road-gap recovery.
- **Load & push audits:** 100/100 concurrent burst flows with 0 errors; 80-order continuous FCM + WebSocket audit with 0 failed pushes and 0 suppressed recipients.
