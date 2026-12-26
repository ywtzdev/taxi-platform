# System Architecture Overview

Both **Call Me Taxi** and **Mingalarpar Taxi** run on one shared platform architecture—**`callme-core`** on the backend and a unified multi-module Kotlin/Jetpack Compose repository on Android—while keeping runtime infrastructure strictly isolated per company.

---

## Core Design Principles

1. **One company = one VPS.** Call Me Taxi (6 vCPU / 12 GB) and Mingalarpar Taxi (4 vCPU / 8 GB) each run their own Docker Compose stack, PostgreSQL 16 + PostGIS database, domain, and Firebase project. A traffic spike, configuration change, or incident in one company cannot affect the other.
2. **Enforced code parity where rules match; explicit divergence where business rules differ.** Exactly **85** shared backend modules are enforced byte-identical across both company directories via a pre-commit gate (`tools/check-shared.sh`). On Android, shared infrastructure lives in `:core`, which is gated against any brand package references, permissions, or app-module dependencies.
3. **Server owns time, money, and identity.** Client clocks drift (observed up to 77 s ahead in production), and old APKs stay in the wild. All business timestamps, accept locks, cancellation fees, wallet writes, and phone uniqueness checks are authoritative on the server.
4. **PostgreSQL as the single transactional backbone.** Business state, geospatial driver presence (UNLOGGED PostGIS table), durable jobs (`FOR UPDATE SKIP LOCKED`), realtime fan-out (`LISTEN/NOTIFY`), and federation outbox records commit atomically inside the same database.

---

## Request, Realtime & Dispatch Data Flow

```mermaid
sequenceDiagram
  autonumber
  participant App as Android App (Driver / Customer)
  participant CF as Cloudflare WAF + mTLS
  participant API as Fastify API (x2 Workers)
  participant PG as PostgreSQL 16 + PostGIS
  participant RT as WebSocket Realtime
  participant W as Job Worker (SKIP LOCKED)
  participant FCM as Firebase Cloud Messaging

  App->>CF: HTTPS Business Action (Idempotency Key + Session)
  CF->>API: Mutual TLS Verified Request + Real Client IP
  API->>PG: BEGIN SERIALIZABLE (Validate Session, Role, State)
  PG-->>API: Commit Business Write + Enqueue Job + pg_notify()
  API-->>App: 200 OK + Server Clock Header

  par Live WebSocket Fan-Out
    PG-->>RT: LISTEN/NOTIFY (rt channel)
    RT-->>App: Per-Socket Policy-Filtered Event
  and Durable Push & Dispatch Waves
    PG-->>W: LISTEN/NOTIFY (jobs channel)
    W->>PG: UPDATE ... FOR UPDATE SKIP LOCKED (Fresh Lease Token)
    W->>FCM: Restricted-Package Data Push
    FCM-->>App: Incoming Order / Chat / Status Alert
  end
```

---

## Multi-Module Android Architecture

```
TaxiAndroid (private monorepo)
├── :core            Shared Kotlin primitives (134 unit tests; zero brand/permission leaks)
│                    - Foreground-service promotion & shortService fallback guard
│                    - Idempotent main-thread overlay window guard
│                    - Pending GPS gap-bridge queue & exponential backoff policy
│                    - Update policy (explicit Google Play intent + active-trip deferral)
│                    - Keystore-only AES-256-GCM revocable session store (`SecureSessionStore`, zero plaintext login proofs), server clock offset, backend error normalization
├── :callme          Call Me Taxi APK (374 unit tests, 0 Release Lint errors)
│                    - Fair voice-locked dispatch, wallet/redeem codes, transfer ledger
└── :mingalarpar     Mingalarpar Taxi APK (338 unit tests, 0 Release Lint errors)
                     - EV/Standard classes, SOS emergency channel, coins, auto-freeze, scheduled lane
```

Every Android release candidate runs through a unified phase gate checking:
- All **846** Android unit tests (`:core` 134 + `:callme` 374 + `:mingalarpar` 338).
- Android Release Lint (**0 errors** on both APKs).
- Manifest, permission, and signing-certificate drift against stored baselines.
- Persistence safety: verifying that every persisted SharedPreferences key, notification channel ID, WorkManager tag, and intent action remains intact across upgrades.

---

## Backend Component Responsibilities

| Component | Role | Reliability Mechanism |
|---|---|---|
| **Caddy (mTLS)** | TLS termination, Cloudflare Authenticated Origin Pulls, strict security headers, internal RPC gateway | Rejects direct non-edge web traffic on IPv4 & IPv6 |
| **Fastify API (`×2`)** | REST document surface, business action dispatcher, media storage, Argon2-protected admin console | Serialisable transaction runner with automatic `40001`/`40P01` conflict retry and per-client query serialization |
| **Realtime (WS)** | Live order offers, trip chat, driver tracking, admin alerts | Per-socket collection authorization on every message; per-driver GPS write coalescing |
| **Worker** | Multi-wave dispatch, FCM push fan-out, scheduled reminders, 3-min auto-freeze, bounded session pruning | `FOR UPDATE SKIP LOCKED` with per-attempt UUID lease tokens (published open-source as [`pg-lease-queue`](https://github.com/ywtzdev/pg-lease-queue)) |
| **Dedicated Geo VPS** | Self-hosted OpenRouteService (road routing & multi-waypoint snap) + privacy-preserving Yangon Shield anomaly index | Isolated third host authenticated via mTLS client certificates and per-company HMAC/bearer tokens |
