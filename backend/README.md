# Call Me + Mingalarpar — Primary VPS Backends

> Public showcase copy: deployment, VPS operations and backup tooling are not included.

Monorepo for the self-hosted **callme-core** taxi platform powering **Call Me Taxi** and **Mingalarpar Taxi**. Each company runs on its own isolated VPS, PostgreSQL 16 + PostGIS database, Docker Compose stack, Firebase project, and product rules; shared platform modules live in both directories and are enforced byte-identical by a pre-commit hook (`SHARED_FILES`).

```text
callme/        Call Me Taxi primary VPS backend      (https://callme.kaitykoko.net/v1)
mingalarpar/   Mingalarpar Taxi primary VPS backend  (https://api.kaitykoko.net/v1)
tools/         shared-file guard, Android phase gate and parity tools
SHARED_FILES   files enforced byte-identical across callme/ and mingalarpar/
```

## Architecture

- **Runtime:** Node.js 22, Fastify, PostgreSQL 16 + PostGIS, Docker Compose, Caddy (automatic TLS + Cloudflare Authenticated Origin Pulls mTLS).
- **Services per VPS:** `api` (`API_WORKERS=2`), `realtime` (WebSocket fan-out via Postgres `LISTEN/NOTIFY`), `worker` (durable Postgres job queue with per-attempt lease tokens), `db`, `geo-relay`, `caddy`, and explicit `migrate` profile.
- **Legacy Integrity:** Captured Appwrite business/event sources in `legacy/` are SHA-256 verified against `DEPLOYED.SHA256` and never edited directly; runtime adaptations live in guarded `scripts/legacy-exports.js` adapters and native modules under `src/native/`.
- **Cross-Company Federation (`src/federation/`):** HMAC-signed, replay-protected peer handoff supporting Global and Distance orders (preserving pickup coordinates and applying destination company dispatch rules), two-sided commission & cancellation penalty settlement, and live federated private chat (including Staff participation).

## Everyday Commands

```bash
./tools/check-shared.sh                        # verify shared files are byte-identical
./tools/check-shared.sh --sync callme          # sync shared files from callme/ -> mingalarpar/
```

### Isolated Verification (On Company VPS — Disposable `*_test` DB Only)

```bash
[COMPANY=mingalarpar] bash loadtest.sh <drivers> <seconds> [pool] [load|race|e2e|e2e-customer|fcm-audit]
bash restore-drill.sh <callme|mingalarpar>     # verify newest backup restores identically
```

> **Safety rules:** Tests refuse any non-`*_test` database. One company runs strictly on its own VPS (never mixed). Never commit `.env` files, `secrets/`, database dumps, or credentials.
