# Mingalarpar Taxi — Primary VPS Backend

Self-hosted **callme-core** backend serving the **Mingalarpar Taxi** Android application (`com.chris.mingalarpar`), live on Mingalarpar's dedicated VPS (`mingalarpar`, PostgreSQL 16 + PostGIS, Node.js 22, Fastify, WebSocket realtime, durable job worker, Caddy mTLS).

## Overview

| Component | Details |
|---|---|
| Public API | `https://api.kaitykoko.net/v1` |
| Realtime WebSocket | `wss://api.kaitykoko.net/v1/realtime` (`LISTEN/NOTIFY` per-socket ACL) |
| Database Console | `https://api.kaitykoko.net/console` (Argon2 + DB-backed sessions) |
| Compose Project | `mingalarpar` (`/opt/mingalar-backend/docker-compose.yml`) |
| Services | `db`, `api` (`API_WORKERS=2`), `worker`, `realtime`, `geo-relay`, `caddy`, `migrate` (tools profile) |
| Edge Security | Cloudflare Authenticated Origin Pulls (mTLS), HSTS, strict origin firewall, SSH key-only |

## Key Capabilities

- **Mingalarpar Product Rules:** Vehicle-class enforcement (`EV` / `FIELDER` / `OTHERS`), Staff-first 30-second priority window, configurable `D1–D7` (1–7 km) Distance dispatch with open-order continuation guards, adjustable Auto-Freeze / Auto-Cancel windows, SOS alerts, Coin rewards ledger, and scheduled order reminders (`T-30` / `T-20`).
- **Push & Notification Reliability:** Recipient-bound restricted FCM delivery (`recipientMessaging`), instant recipient-cache invalidation on fresh login (`__callmeUsersVersion`), atomic `fcmToken` ownership, `offerExpiresAt` on sequential offers, `chat_bell` 120 s TTL & brand parity, silent `ORDER_UNAVAILABLE` popup close, and Customer `ownOrder` lifecycle delivery (verified via 80-order continuous FCM/Noti audit: 0 failures, 0 worker errors, 0 suppressed).
- **Private Chat Live Admin Escalation:** `PRIVATE_CHAT_REQUEST_ADMIN` & `LIST_ACTIVE_PRIVATE_CHAT_ESCALATIONS` alert Admin/SuperAdmin/Monitor via FCM + Notification Center + live Support Chat feed (entries auto-disappear immediately when trips complete or cancel; Staff can chat live in both local and transferred Private Chats).
- **Order Cancellation & Finance:** Universal cancellation finance flow (`NO_FEE`, `COMPENSATE_2000`, `DEDUCT_COMMISSIONS`) locked after driver arrival or departure, idempotent `operationKey` command receipts (`src/commands.js`), Argon2id passcodes, permanent delete with retired User IDs, and permanent phone ban registry.
- **Cross-Company Order Transfer:** HMAC-signed federation with Call Me supporting both Global and Distance orders (carrying pickup coordinates and applying destination distance rules), two-sided commission & cancellation penalty settlement, and live relayed private chat.
- **Self-Hosted Geo:** Road routing, fixed-fare quotes, and address search relayed via `/v1/geo` to the dedicated self-hosted geo server.

## Operations & Deployment

Docker Compose reads root-owned private env files (`.database.env`, `.app.env`, `.worker.env`, `.realtime.env`, `.migration.env`, mode `600`) and `secrets/` (Firebase service account, console password hash, geo mTLS certs). Runtime uses least-privilege role `mingalarpar_app`; migrations run explicitly under `--profile tools`.

```bash
# Safe deploy with automatic pre-deploy backup, readiness gate & rollback:
./tools/deploy-backend.sh mingalarpar <release-label>

# Verify running stack on VPS:
cd /opt/mingalar-backend
docker compose -p mingalarpar config --quiet
python3 ops/primary-readiness.py
```

## Verification Policy

- Unit tests (`node --test`) and isolated load / FCM-audit runs execute strictly against disposable `*_test` databases and never touch live data.
- Automated backend/FCM capture checks complement—never replace—real-device verification of Google FCM transport, OEM Doze/overlay permissions, and audio playback.
