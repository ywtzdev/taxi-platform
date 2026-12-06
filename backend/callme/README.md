# Call Me Taxi — Primary VPS Backend

Self-hosted **callme-core** backend serving the **Call Me Taxi** Android application (`com.christayza.pickuptaxi`), live on Call Me's dedicated VPS (`callme-core`, PostgreSQL 16 + PostGIS, Node.js 22, Fastify, WebSocket realtime, durable job worker, Caddy mTLS).

## Overview

| Component | Details |
|---|---|
| Public API | `https://callme.kaitykoko.net/v1` |
| Realtime WebSocket | `wss://callme.kaitykoko.net/v1/realtime` (`LISTEN/NOTIFY` per-socket ACL) |
| Database Console | `https://callme.kaitykoko.net/console` (Argon2 + DB-backed sessions) |
| Compose Project | `callme-core` (`/opt/callme-backend/docker-compose.yml`) |
| Services | `db`, `api` (`API_WORKERS=2`), `worker`, `realtime`, `geo-relay`, `caddy`, `migrate` (tools profile) |
| Edge Security | Cloudflare Authenticated Origin Pulls (mTLS), HSTS, strict origin firewall, SSH key-only |

## Key Capabilities

- **Dispatch & Realtime:** GLOBAL (online drivers within 5 min + Staff) and DISTANCE (`D1S–D4S` 1–4 km bands → `GLOBAL` fallback) smart dispatch with server-enforced accept locks, `DispatchOffer` realtime visibility, and fresh-login atomic `fcmToken` ownership.
- **Push & Notification Reliability:** Recipient-bound restricted FCM delivery (`recipientMessaging`), full SmartOffer metadata on GLOBAL + DISTANCE `SYNC_ORDER`, `chat_bell` manual nudge, silent `ORDER_UNAVAILABLE` bystander popup dismissal, and Customer `ownOrder` lifecycle delivery (verified via 80-order continuous FCM/Noti audit: 0 failures, 0 suppressed).
- **Private Chat Live Admin Escalation:** `PRIVATE_CHAT_REQUEST_ADMIN` & `LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS` alert Admin/SuperAdmin/Monitor via FCM + Notification Center + live Support Chat feed (entries auto-disappear immediately when trips complete or cancel; Staff can chat live in both local and transferred Private Chats).
- **Order Cancellation & Finance:** Universal cancellation finance flow (`NO_FEE`, `COMPENSATE_2000`, `DEDUCT_COMMISSIONS`) locked after driver arrival or departure, idempotent wallet ledgers, Argon2id passcodes, permanent phone ban registry, and retired User ID protection.
- **Cross-Company Order Transfer:** HMAC-signed federation with Mingalarpar supporting both Global and Distance orders (carrying pickup coordinates and applying destination distance rules), two-sided commission & cancellation penalty settlement, and live relayed private chat.
- **Self-Hosted Geo:** Road routing, fixed-fare quotes, and address search relayed via `/v1/geo` to the dedicated self-hosted geo server.

## Operations & Deployment

Docker Compose reads root-owned private env files (`.database.env`, `.app.env`, `.worker.env`, `.realtime.env`, `.migration.env`, mode `600`) and `secrets/` (Firebase service account, console password hash, geo mTLS certs). Runtime uses least-privilege role `callme_app`; migrations run explicitly under `--profile tools`.

```bash
# Safe deploy with automatic pre-deploy backup, readiness gate & rollback:
./tools/deploy-backend.sh callme <release-label>

# Verify running stack on VPS:
cd /opt/callme-backend
docker compose -p callme-core config --quiet
python3 ops/primary-readiness.py
```

## Verification Policy

- Unit tests (`node --test`) and isolated load / FCM-audit runs execute strictly against disposable `*_test` databases and never touch live data.
- Automated backend/FCM capture checks complement—never replace—real-device verification of Google FCM transport, OEM Doze/overlay permissions, and audio playback.
