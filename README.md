# Taxi Platform — Call Me Taxi & Mingalarpar Taxi

Production ride-hailing platform for two taxi companies in Yangon, Myanmar. It has two Android apps (customer, driver, staff and admin roles in one APK each) and a self-hosted backend for each company. Both run in production today.

This repository is a **public showcase snapshot** of the current source. Development happens in private repositories, and infrastructure, deployment and operational material is not included (see [What is not here](#what-is-not-here)).

## Case studies

Written engineering case studies of the two production systems: architecture, dispatch, migration from the hosted backend, security design and operations.

- [Call Me Taxi](case-studies/callme/): about 1,000 drivers. A new order reaches the last of ~1,090 drivers in 1.0 s (was 4.3 s).
- [Mingalarpar Taxi](case-studies/mingalarpar/): vehicle classes, SOS, coins and automatic order recovery.

## Layout

```
case-studies/     Engineering case studies (Call Me, Mingalarpar)
android/          Multi-module Gradle project
  core/           Shared Kotlin module used by both apps (no brand code, no permissions)
  callme/         Call Me Taxi app        (com.christayza.pickuptaxi)
  mingalarpar/    Mingalarpar Taxi app    (com.chris.mingalarpar)
backend/
  callme/         Call Me backend   (Node.js 22, PostgreSQL 16 + PostGIS, Docker)
  mingalarpar/    Mingalarpar backend
  SHARED_FILES    Files that must stay byte-identical between the two backends
  tools/          Android phase gate, parity and shared-file checks
```

## Android

- **Kotlin + Jetpack Compose.** Each app ships one APK for the customer, driver, staff, admin and super-admin roles.
- **Shared `:core` module.** It holds update policy, foreground-service lifecycle guard, backend error normalisation, ticker banner, session primitives and more. Brand differences stay in the app modules. A gate keeps `:core` free of brand package references, permissions and app-module dependencies.
- **Driver availability and meter run as foreground services.** They use a shared lifecycle guard that:
  - Always answers `startForegroundService()` before stopping. If the primary type is refused, it falls back to `shortService`. A service that is already in the foreground is never demoted.
  - Never calls `stopService()` while a start is still pending.
  - Re-checks session and permission after promotion.
- **Overlay windows** (incoming-order popups, trip widget) are added and removed through an idempotent, main-thread guard.
- **In-app updates open Google Play explicitly.** They target `com.android.vending` and try the HTTPS URL first, because some OEM ROMs redirect `market://` links to their own stores.
- **Phase gate.** Every change passes one gate that covers:
  - Unit tests: `:core` 70, Call Me 344, Mingalarpar 317.
  - Manifest, permission and signing-certificate drift against a stored baseline.
  - A check that every persisted identifier (prefs keys, channels, work names, intent actions) still exists.
  - `:core` rules.

## Backend

- **One backend per company:** Node.js 22 API, worker and realtime processes, with PostgreSQL 16 + PostGIS behind Caddy.
- **An Appwrite-compatible REST surface**, so existing app builds keep working while logic moves into native handlers.
- **Dispatch** uses geospatial queries on live driver positions, with server-side freshness and clock-skew handling.
- **Functions run under a serialisable runner** that retries `40001` / `40P01` conflicts.
- **Security:**
  - Argon2id passcode proofs, with uniform timing for unknown phone numbers.
  - Layered login rate limits.
  - Per-session fencing.
  - Push delivery via restricted-package FCM.
- **Federation between the two companies:** cross-company chat and transfers, with signed operations, a nonce ledger and outbox/inbox tables.
- **Deploys** take a pre-deploy backup, check readiness and roll back automatically. The deploy tooling itself is not published.

## Building

Android (JDK 21; Gradle downloads the toolchain):

```bash
cp android/local.properties.example android/local.properties   # set sdk.dir
cd android && ./gradlew :core:testDebugUnitTest :callme:testReleaseUnitTest :mingalarpar:testReleaseUnitTest
```

Release builds need each app's own `google-services.json` and signing configuration. Neither is part of this repository.

Backend tests (Node.js 22):

```bash
cd backend/callme && npm ci && node --test --test-concurrency=1 test/*.test.js
```

Tests that need PostgreSQL are skipped unless `DATABASE_URL` is set.

## What is not here

- Signing keys, Firebase configuration, service accounts, `.env` files and every other secret.
- Server addresses, deployment scripts, VPS operations, backup and monitoring tooling.
- Internal planning documents and git history (this is a single snapshot commit).
- Contact and payment phone numbers. They are replaced with placeholders.

## License

Source is published for portfolio and review purposes. All rights reserved. No licence to use, copy or redistribute is granted.
