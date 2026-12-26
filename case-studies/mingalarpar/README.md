# Mingalarpar Taxi: Multi-Role Ride-Hailing App, Engineering Case Study

> A ride-hailing platform live in production for customers, drivers and staff, with vehicle classes, an SOS channel, a coin rewards economy and automatic order recovery.
> Its backend is **callme-core**, the self-hosted platform designed for [Call Me Taxi](../callme/), extended with Mingalarpar's own product rules, on its own server.

![Kotlin](https://img.shields.io/badge/Android-Kotlin%20%7C%20Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Node.js](https://img.shields.io/badge/Platform-Node.js%2022%20%7C%20Fastify-339933?logo=node.js&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/Data-PostgreSQL%2016%20%7C%20PostGIS-4169E1?logo=postgresql&logoColor=white)
![Docker](https://img.shields.io/badge/Ops-Docker%20Compose%20%7C%20Caddy%20mTLS-2496ED?logo=docker&logoColor=white)
![Tests](https://img.shields.io/badge/Tests-338%20Android%20%2B%20134%20core%20%2B%20PostgreSQL%20backend-success)
[![Google Play](https://img.shields.io/badge/Google%20Play-Mingalarpar%20Taxi-01875F?logo=googleplay&logoColor=white)](https://play.google.com/store/apps/details?id=com.chris.mingalarpar)

This repository is the **public case study** of the project: product scope, architecture, and the rules that make dispatch and money safe. The application and backend source are private. Qualified reviewers can ask for a guided code walkthrough.

---

## At a glance

| | |
|---|---|
| Users and data (Dec 2026) | 936 accounts, 9,930+ orders, 5,820+ completed trips, 6,150+ media files |
| Android app | Kotlin + Jetpack Compose with shared `:core` module, 2 languages, 3 role families (customer, driver, staff) |
| Server rules | 9 server-side services: business actions (~115), settlement, push, alerts, dispatch control, order expiry (scheduler, worker, watchdog), top-up guard |
| Platform | callme-core: Node.js 22, PostgreSQL 16 + PostGIS, WebSocket realtime, durable job queue, **85** shared backend modules enforced byte-identical with the sister product; its own 4 vCPU / 8 GB VPS (Call Me, with more users, runs on 6 vCPU / 12 GB) |
| Verification | **338 Mingalarpar + 134 `:core` Android unit tests** (0 Release Lint errors); **422+** backend tests on real PostgreSQL across both products; **42-check customer POV end-to-end suite** (register → approval → fare → booking → nearest driver → accept → tracking → cancel fees → SOS → delete → re-register); **80-order continuous FCM/realtime audit** (0 failed, 0 suppressed, 0 dead jobs); 200-driver load test with 0 errors |

---

## Product features that set it apart

- **Vehicle classes.** Drivers declare their class once (EV or standard) and the lock is server-enforced. Customers pick a class with a transparent surcharge, and dispatch offers an order only to matching vehicles.
- **SOS channel.** Riders and drivers can raise an emergency. Staff get a dedicated red banner and an alarm-grade notification, with an acknowledgement ledger so no alert is silently lost.
- **Coin rewards.** Every coin movement goes to a ledger. Redemption has a threshold and staff approval, and redeem codes and admin tools sit on the same idempotent finance path as wallet operations.
- **Automatic order recovery.**
  - An order nobody accepts within **3 minutes** is frozen automatically.
  - A customer order waiting for staff review moves to citywide dispatch after **30 s**.
  - Both are race-safe: a driver accepting at the same moment always wins (see [docs/DISPATCH_AND_RECOVERY.md](docs/DISPATCH_AND_RECOVERY.md)).
- **Server-owned dispatch settings.** Staff tune ring timing (1–30 s) and the staff-review window from the app. Values are validated and stored on the server, not in the phone.
- **Scheduled orders (independent category).** Bookings for later run in a separate dispatch/accept category from regular rides — drivers on an active regular trip can still receive and accept scheduled bookings, and holding a scheduled booking never blocks taking regular trips. Reminders fire 30 and 20 minutes before pickup through chat and push, with delivery recovery if a reminder is missed.
- **Wallets.** Driver and customer wallets with top-up review, direct deposit and withdrawal, transfers and low-balance alerts. All are server-authoritative and replay-safe.

---

## Architecture

```mermaid
flowchart LR
  A[Android app<br/>Kotlin + Compose] -- HTTPS --> C[Caddy TLS]
  A <-. WebSocket .-> C
  subgraph VPS["Product VPS (Docker Compose)"]
    C --> API[api<br/>documents, business actions,<br/>storage, admin console]
    C --> RT[realtime]
    API --> PG[(PostgreSQL 16)]
    W[worker<br/>dispatch, push,<br/>expiry, schedules] --> PG
    PG -- NOTIFY --> RT
    PG -- NOTIFY --> W
  end
  W -- FCM --> A
```

- Mingalarpar runs the **same platform code** as Call Me with its own database, Firebase project, settings and server rules. Each product gets its own VPS and domain, so an incident in one product cannot touch the other.
- Product-specific rules (vehicle classes, coins, SOS, expiry) plug into the same transaction, session and policy framework.

Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Engineering highlights

- **Race-safe automation.** The 3-minute auto-freeze stages its write inside a transaction that also read the order. If a driver accepts in between, the commit fails with a conflict and the freeze is abandoned, never overwritten. A once-a-minute watchdog re-checks only bounded pages of candidates, so a lost timer cannot strand an order.
- **Evidence-based audit of every server service.** Every deployed server function was exported, hashed and compared with the repository. The audit found a production service that had been **silently failing**: the top-up identity guard addressed a stale project id, so every call was rejected with 401 ([docs/ENGINEERING_CASE_STUDY.md](docs/ENGINEERING_CASE_STUDY.md)).
- **A measured comparison with the sister app.** Source trees were diffed with package names normalised: 57 identical files, 203 diverged (about 25,000 changed lines), 71 Mingalarpar-only files. The diff produced a porting plan: shared fixes are re-applied deliberately, product modules stay separate.
- **Security baseline** on the product server:
  - firewall with only 22/80/443 open;
  - fail2ban, which banned its first brute-force IP within seconds;
  - secrets entered only through hidden prompts and stored root-only;
  - read-only, least-privilege export keys.

## November 2026: what the customer-side audit changed

A scripted run through everything a customer can do found rules that did not match the owner's intent, and each was fixed and re-verified:

- **SOS** was refused until the car had moved 100 m; it now works from the moment a driver has accepted and lands in the staff support chat.
- **Delete** now really deletes (it used to archive), so the phone number can be used again, while a permanent ban survives deletion. Deleted User IDs are never reused, so a new customer can never inherit someone else's rides or wallet ledger.
- **One live account per phone**, recognised in any format, for customers and drivers alike.
- **The newest sign-in wins**: signing in on a new phone signs the old one out instead of locking the account.
- **The terms screen** no longer needed a manual refresh before "Accept" unlocked (a cancelled duplicate load overwrote the fresh one).

---

## November 2026: two companies, one network

- **Cross-company order transfer with commission settlement.** A driver or staff member can hand an unaccepted order to the sister company. The original company fixes the commission by its own rules and sends it with the order; the accepting driver pays it from their wallet exactly as for a local order and collects it in the fare. A driver who created the order is credited at once; for staff orders the commission is kept as a record. Both companies keep a mirrored ledger, and settlement nets the two directions while storing the original totals next to the net. An Admin of each company must approve; Super Admins can only view.
- **Money over an unreliable link.** Companies talk over an HMAC-signed, replay-protected peer link with an ordered outbox: a peer outage delays a message but never loses or doubles money, and a settlement the other side cannot match exactly is refused and released.
- **Verified with both real backends.** A simulation boots both companies' real code against a temporary PostgreSQL and drives transfers, wallets, settlement and re-delivered messages through the signed link.
- **Edge network.** Traffic now enters through a CDN/WAF edge. The servers accept web traffic only from the edge, the real client IP is restored for rate limits, and health checks verify the origin certificate directly. This also fixed riders whose mobile network could not reach the server address.
- **Worst-case burst test.** 200 drivers online with live sockets and GPS; at the same instant 30 app orders, 50 manual trips and 20 customer bookings, each driven to the end of the trip, on a scratch copy of production data. It found three problems, now fixed: order-number allocation retried itself into failures (now taken in turns), dispatch jobs waiting between waves used up the worker slots (12 → 48), and a 15 s socket timeout dropped queued requests.
  - Mingalarpar: **100 of 100 flows completed, 0 errors**; app orders accepted after ~28 s median, which includes the deliberate 30 s staff window. The live system stayed responsive during the test (~0.2 s median).

---

## Late November 2026: push reliability, staff in trip chats, distance transfers

- **An 80-order push audit.** 40 app orders and 40 customer bookings went through offer, accept, chat, cancel and complete on an isolated scratch stack, with every push captured instead of sent. The fixes it led to: the recipient cache is refreshed the moment someone signs in, one-driver-at-a-time offers carry their real expiry time, chat pushes keep their message type, popups close on other phones when an order is cancelled or frozen, and a phone's push token belongs to one account at a time. The rerun had 0 failed pushes, 0 worker errors and 0 suppressed recipients.
- **Staff can join a trip chat.** A driver or customer taps *Connect with Admin* in the trip chat. Super Admin, Admin and Monitor get a push and a list of open requests and can reply inside the chat, also for trips handed over from Call Me. The request closes when the trip ends.
- **Distance orders can move between companies.** A transferred distance order carries its pickup point and runs under the receiving company's rules: on Mingalarpar that means its D1–D7 rings and its vehicle classes. The sending company clears the popups its drivers still had open.
- **One cancellation rule for every order.** After a driver is found, a cancel is either free, pays the driver 2,000 Ks, or deducts the commission. Transfer penalties have their own ledger, and the server locks the choice once the driver has arrived or set off.
- **Smaller fixes.** The server accepts web traffic only from Cloudflare, checked with mutual TLS on IPv4 and IPv6. In the app, tapping a notification on a cold start now opens the right screen, unread badges no longer show phantom counts, the chat bell behaves the same as on Call Me, and media is decoded off the main thread. 241 Android unit tests pass.

---

## December 2026: independent scheduled dispatch, session retention & Android 1.8.5

- **Scheduled vs. regular category separation:** Decoupled scheduled bookings from the single-active-regular-order guard across dispatch offers and `ACCEPT_ORDER`, verified on real PostgreSQL without requiring an app update.
- **Session retention catch-up:** Bounded `SKIP LOCKED` pruning drained 31,828 expired and 26,000+ redundant same-device sessions (56,832 → ~2,100 active rows) with zero sign-outs, eliminating the 500-session phone-switch lockout risk.
- **Android 1.8.5 parity:** Automatic phone-call audio silence (zero extra permissions), daily transfer commission/penalty detail breakdown with live completed trip fares, single pending deposit guard, and 325 Mingalarpar + 96 `:core` Android unit tests passing.
- **Interactive multi-VPS monitoring:** Mingalarpar Telegram alerts now carry the full 6-button live dashboard via an IP-locked, HMAC-SHA256-authenticated Unix-socket RPC behind Caddy.
- **Staff Repeat & Active Orders parity:** SuperAdmin/Admin/Monitor Repeat dispatch strictly capped by race-safe Auto-Cancel deadlines, Driver-screen active order sheet parity (repeat, cancel, inline audio, call, chat), safe force-update deferral, instant Chat read/unread sync, and 9-digit phone cascade delete cleanup.
- **Two-stage arrival/departure parity, scheduled transfers & verified DR (10,000+ orders):** Aligned Private Chat lifecycle notices to `START_ORDER` → Arrived & Waiting (with Maps link) followed by >100 m → Departed (text only) with zero Android app update; enabled cross-company scheduled order transfers (`isScheduled` / `scheduledAt`); enforced English-only auto-Title-Case identity normalization with driver-safe cascade renames; verified off-site Dropbox backup via isolated ephemeral PostGIS restore drill (27.8 MB dump, **0 errors in 7 s**, SHA-256 & 5/5 media parity) plus an offline `age`-encrypted DR vault.
- **Late December 2026 hardening (v1.8.6):** Expanded shared backend parity to **85** byte-identical modules; deployed GPS anti-spoofing, cancellable ORS road-gap bridging (`PendingGapBridgeQueue`), stationary-drift & roundabout accuracy fixes, shadow-mode billing isolation, and Device Meter Evidence V2 ([GPS Shield & Meter Integrity](../../architecture/GPS_SHIELD_AND_METER_INTEGRITY.md)); verified **912/912** cross-company transfers (**334/334** commissions, 0 discrepancies); and moved production deploys to isolated `STAGE` builds with zero-leftover automatic rollback.

---

## Repository guide

| Document | What it covers |
|---|---|
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | Platform, product modules, data, deployment |
| [DISPATCH_AND_RECOVERY.md](docs/DISPATCH_AND_RECOVERY.md) | Staff review, rings, vehicle classes, 3-minute auto-freeze, watchdog |
| [ENGINEERING_CASE_STUDY.md](docs/ENGINEERING_CASE_STUDY.md) | Audit findings and design decisions |
| [MIGRATION.md](docs/MIGRATION.md) | Moving a live product onto its own backend safely |
| [SECURITY.md](SECURITY.md) | What this public repository deliberately does not contain |

Platform design, security model and production incidents are documented in the [Call Me Taxi case study](../callme/).

---

© 2026. Portfolio material, see [Portfolio & License](../../README.md#portfolio--license). The production application and backend are proprietary.
