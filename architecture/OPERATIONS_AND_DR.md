# Operations, Staged Deploys & 3-2-1 Disaster Recovery

Running two live production dispatch platforms on lean VPS infrastructure demands zero-guesswork deployments, verifiable backups, and fast incident visibility without exposing extra attack surface.

---

## 1. Staged Zero-Leftover Rollback Deploys

Production deploys follow a strict automated pipeline (`tools/deploy-backend.sh`) validated by an automated test harness (`10/10` passing scenarios):

```mermaid
flowchart LR
  A["1. Pre-Deploy<br/>pg_dump Snapshot"] --> B["2. Isolated STAGE<br/>Build Directory"]
  B --> C["3. Build Image &<br/>Swap Container"]
  C --> D{"4. Readiness Gate<br/>(Health + Smoke)"}
  D -- "PASS" --> E["5. Sync STAGE -> Live App<br/>(Preserve Secrets / Envs / Compose)"]
  D -- "FAIL" --> F["Automatic Rollback to<br/>Previous Image<br/>(Zero New Files Left Behind)"]
```

- **Why staged build directories matter:** Previously, copying new source directly over the live app tree before container readiness meant a failed deploy rolled back the container image while leaving newer source files on disk. Building inside an isolated `STAGE` directory and syncing to the live app path **only after readiness passes** (while preserving `docker-compose.yml`, `secrets/`, `.*.env`, and `deploy/` inodes) makes rollbacks truly clean.

---

## 2. Verified 3-2-1 Backup & Disaster Recovery

| Layer | Implementation | Verification |
|---|---|---|
| **Daily DB & Media Off-Site** | Zero-VPS-disk RAM streaming snapshots (`pg_dump` custom format) + incremental media sync to off-site cloud storage with 14–30 day dated retention and post-upload size checks. | Automated systemd timers + Telegram age/size alerts. |
| **Isolated Ephemeral Restore Drills** | Spin up a clean temporary PostgreSQL 16 + PostGIS container, create least-privilege roles (`*_app`, `*_console_ro`), enable `pg_stat_statements`, run `pg_restore`, and diff table counts, wallet totals, SHA-256 hashes, and media files against production. | **Call Me:** 71.2 MB dump restored in **15 s**, **0 errors**, 5/5 media parity.<br/>**Mingalarpar:** 27.8 MB dump restored in **7 s**, **0 errors**, 5/5 media parity. |
| **Offline Encrypted Secrets Vault** | One-command RAM-only vault exporter stages static VPS `.env` files, Firebase service accounts, mTLS Geo certificates, Android Play upload keys, and SSH configs inside `/dev/shm`, encrypts directly with **`age`** (passphrase stored separately in password manager), verifies checksum & decryption in RAM, and wipes staging. | Full 71-file / 114-entry encrypted vault verified with zero plaintext disk residue. |

---

## 3. Multi-VPS Monitoring With Zero Extra Ports

Telegram Bot API allows only a single `getUpdates` poller per bot token. To give operations staff one unified interactive Telegram console across **two strictly isolated VPSs** without opening new firewall ports or storing cross-host SSH keys:

- The secondary VPS exposes a **read-only Unix-socket RPC** behind IP-restricted Caddy on existing HTTPS port 443.
- Every status request is authenticated with **HMAC-SHA256** and short timestamp replay windows.
- Health timers run every 5 minutes, alerting on container restarts, dead jobs, worker heartbeat lag, disk/memory thresholds, backup age, and API p95 latency.

---

## 4. Database Hygiene & Host Hardening

- **Bounded session retention (`SKIP LOCKED`):** Periodic 15-minute jobs prune expired, revoked, and redundant same-device sessions (retaining the newest 5 sessions per device plus a 10-minute grace window). Reduced live session tables from 50k–57k rows down to ~2.1k–2.4k rows with zero forced user sign-outs.
- **Host baseline:** Key-only SSH, `ufw` restricted to ports `22/80/443`, Cloudflare Authenticated Origin Pulls (mTLS on IPv4/IPv6), `fail2ban`, root-only secret storage, and read-only SQL role for the Argon2-protected admin console.
