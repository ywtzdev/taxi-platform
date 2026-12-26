# Taxi Platform — Call Me Taxi & Mingalarpar Taxi

> Public architecture, product showcase, and engineering case studies for two live ride-hailing platforms operating in Yangon, Myanmar.

[![Android](https://img.shields.io/badge/Android-Kotlin%20%7C%20Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](apps/callme.md)
[![Backend](https://img.shields.io/badge/Backend-Node.js%2022%20%7C%20Fastify-339933?logo=node.js&logoColor=white)](architecture/SYSTEM_OVERVIEW.md)
[![Data](https://img.shields.io/badge/Data-PostgreSQL%2016%20%7C%20PostGIS-4169E1?logo=postgresql&logoColor=white)](architecture/SYSTEM_OVERVIEW.md)
[![Geo](https://img.shields.io/badge/Routing-OpenRouteService%20%7C%20GPS%20Shield-0A7EA4)](architecture/GPS_SHIELD_AND_METER_INTEGRITY.md)
[![Tests](https://img.shields.io/badge/Verified-839%20Android%20%2B%20422%2B%20Backend%20Tests-success)](#verified-engineering-metrics)

**Repository scope:** Anyone can explore how both production apps work, inspect the system architecture, review production incident postmortems, and read small sanitized engineering patterns here. Full application and backend source code, operational scripts, and secrets remain in private repositories (see [SECURITY.md](SECURITY.md)). Qualified engineering reviewers can request a guided code walkthrough via [cloudbytz.io](https://www.cloudbytz.io).

---

## Live Products

One shared engineering platform (`callme-core` + multi-module Android `:core`) powers two independent Yangon taxi companies. Each company runs on its own isolated VPS, PostgreSQL/PostGIS database, and Firebase project so an incident at one never cascades into the other.

<table>
  <tr>
    <td width="50%" valign="top">
      <p align="center">
        <img src="assets/callme-icon.png" alt="Call Me Taxi icon" width="84" height="84" />
      </p>
      <h3 align="center">Call Me Taxi</h3>
      <p align="center">
        <a href="https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi"><strong>View on Google Play</strong></a> ·
        <a href="apps/callme.md">Product Tour</a> ·
        <a href="case-studies/callme/">Case Study</a>
      </p>
      <ul>
        <li><strong>Scale:</strong> ~1,000 drivers, 16,100+ orders, 18,200+ completed trips.</li>
        <li><strong>Dispatch:</strong> Bulk offer fan-out reaches ~1,090 drivers in <strong>1.0–1.2 s</strong> (was 4.3 s), server-enforced voice + 3 s fair accept lock, 1 → 4 km expanding distance rings, nearest-driver sequential customer dispatch.</li>
        <li><strong>Finance:</strong> Server-authoritative driver wallets, redeem codes, single-pending-deposit guard, and transactional settlement.</li>
        <li><strong>App:</strong> Single Kotlin/Compose APK serving Customer, Driver, Monitor, Admin, and Super Admin roles (<code>v1.8.6</code>).</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <p align="center">
        <img src="assets/mingalarpar-icon.png" alt="Mingalarpar Taxi icon" width="84" height="84" />
      </p>
      <h3 align="center">Mingalarpar Taxi</h3>
      <p align="center">
        <a href="https://play.google.com/store/apps/details?id=com.chris.mingalarpar"><strong>View on Google Play</strong></a> ·
        <a href="apps/mingalarpar.md">Product Tour</a> ·
        <a href="case-studies/mingalarpar/">Case Study</a>
      </p>
      <ul>
        <li><strong>Scale:</strong> 930+ accounts, 10,000+ orders, 5,800+ completed trips, 6,150+ media files.</li>
        <li><strong>Product rules:</strong> Server-enforced EV / Standard vehicle classes, dedicated SOS emergency channel with staff acknowledgement ledger, and coin rewards economy.</li>
        <li><strong>Automation:</strong> Race-safe 3-minute auto-freeze + watchdog, independent scheduled vs. regular dispatch lanes, and deadline-capped staff Repeat dispatch.</li>
        <li><strong>App:</strong> Single Kotlin/Compose APK built from the same Gradle repo with shared <code>:core</code> primitives (<code>v1.8.6</code>).</li>
      </ul>
    </td>
  </tr>
</table>

---

## System Topology

```mermaid
flowchart TB
  subgraph Clients["Android Apps (Kotlin + Jetpack Compose · Shared :core)"]
    CM_APP["Call Me Taxi<br/>Customer · Driver · Staff"]
    MG_APP["Mingalarpar Taxi<br/>Customer · Driver · Staff"]
  end

  subgraph Edge["Cloudflare Edge (WAF + Authenticated Origin Pulls mTLS)"]
    CF["TLS Termination · Real Client IP · Rate Controls"]
  end

  subgraph CM_VPS["Call Me VPS (6 vCPU / 12 GB · Isolated)"]
    CM_C["Caddy (mTLS)"] --> CM_API["Fastify API x2"]
    CM_C --> CM_RT["WebSocket Realtime"]
    CM_API --> CM_PG[("PostgreSQL 16 + PostGIS")]
    CM_W["Worker (SKIP LOCKED)"] --> CM_PG
    CM_PG -. "LISTEN / NOTIFY" .-> CM_RT
    CM_PG -. "LISTEN / NOTIFY" .-> CM_W
  end

  subgraph MG_VPS["Mingalarpar VPS (4 vCPU / 8 GB · Isolated)"]
    MG_C["Caddy (mTLS)"] --> MG_API["Fastify API x2"]
    MG_C --> MG_RT["WebSocket Realtime"]
    MG_API --> MG_PG[("PostgreSQL 16 + PostGIS")]
    MG_W["Worker (SKIP LOCKED)"] --> MG_PG
    MG_PG -. "LISTEN / NOTIFY" .-> MG_RT
    MG_PG -. "LISTEN / NOTIFY" .-> MG_W
  end

  subgraph GEO_VPS["Dedicated Geo & Shield Service (Isolated)"]
    ORS["Self-Hosted OpenRouteService<br/>Road Routes · Multi-Waypoint Snap"]
    RADAR["Yangon Shield Radar<br/>Privacy-Preserving Anomaly Index"]
  end

  CM_APP --> CF
  MG_APP --> CF
  CF --> CM_C
  CF --> MG_C

  CM_API <== "HMAC-SHA256 Signed Federation<br/>Ordered Outbox / Inbox" ==> MG_API
  CM_API -- "mTLS + Token" --> ORS
  MG_API -- "mTLS + Token" --> ORS
  CM_API -- "Signed Reports" --> RADAR
  MG_API -- "Signed Reports" --> RADAR
```

Full architectural breakdown: **[architecture/SYSTEM_OVERVIEW.md](architecture/SYSTEM_OVERVIEW.md)**.

---

## Explore This Showcase

| Section | What You Will Find |
|---|---|
| **[Call Me Taxi — Product Tour](apps/callme.md)** | Roles (Customer, Driver, Staff), dispatch lifecycle, meter & wallet workflows, and Google Play link. |
| **[Mingalarpar Taxi — Product Tour](apps/mingalarpar.md)** | EV/Standard vehicle classes, SOS channel, coins, auto-recovery, independent scheduled lanes, and Google Play link. |
| **[System Overview](architecture/SYSTEM_OVERVIEW.md)** | Isolated single-company VPS architecture, shared `:core` + 83 byte-identical backend modules, realtime & queue design. |
| **[Cross-Company Federation](architecture/CROSS_COMPANY_FEDERATION.md)** | HMAC-signed peer transfer protocol for regular, distance & scheduled orders, mirrored ledgers, and dual-Admin settlement. |
| **[GPS Shield & Meter Integrity](architecture/GPS_SHIELD_AND_METER_INTEGRITY.md)** | Defending Yangon ride meters against GPS jamming/spoofing: ORS road-gap bridging, backoff retries, hardware/network cross-check, and Device Meter Evidence V2. |
| **[Operations & 3-2-1 Disaster Recovery](architecture/OPERATIONS_AND_DR.md)** | Staged zero-leftover rollback deploys, ephemeral PostGIS restore drills, offline `age` DR vault, and multi-VPS Telegram monitoring. |
| **[Curated Code Highlights](highlights/)** | Small, self-contained sanitized Kotlin, Node.js, and SQL reliability patterns (without exposing full proprietary source). |
| **[Call Me Engineering Case Study](case-studies/callme/)** | Deep postmortems, migration from managed BaaS, security model, dispatch design, and load-test evidence. |
| **[Mingalarpar Engineering Case Study](case-studies/mingalarpar/)** | Service hash audit, customer POV audit, race-safe auto-freeze, and multi-company parity engineering. |

---

## Verified Engineering Metrics

Every figure below comes from production telemetry, automated test runs, load tests on copies of production data, or verified restore drills. Items still pending physical-device field validation are called out explicitly in the deep-dive docs.

| Metric | Measured Result |
|---|---|
| Order broadcast to ~1,090 drivers (last driver notified) | **1.0 – 1.2 s** (reduced from 3.5 – 4.3 s) |
| Simultaneous accepts on the same order (race test) | Exactly **1 winner**, **0** double-assignments |
| Worst-case burst test (200 live drivers, 100 concurrent flows) | **100 / 100** flows completed, **0** errors (both companies) |
| 80-order continuous FCM & realtime push audit | **0** failed pushes, **0** suppressed recipients, **0** dead jobs |
| Cross-company federation live parity check | **912 / 912** transfers, **338 / 338** completed trips, **334 / 334** commissions matched (**0** discrepancies) |
| Shared backend modules kept byte-identical (`tools/check-shared.sh`) | **85** shared modules enforced by pre-commit gate |
| Automated Android unit tests & Release Lint | **846 / 846** passed (`:core` 134, Call Me 374, Mingalarpar 338), **0** release lint errors |
| Automated Backend & Deploy tests | **422+** PostgreSQL & unit tests + **32** meter/shield scenarios + **10 / 10** staged-deploy rollback tests |
| Isolated ephemeral PostGIS backup restore drills | **0 errors** in **7 s** (Mingalarpar) and **15 s** (Call Me), SHA-256 & media parity verified |

---

## Open-Source Extraction

The durable PostgreSQL job queue running dispatch and push delivery in both backends is published as a standalone MIT library: **[ywtzdev/pg-lease-queue](https://github.com/ywtzdev/pg-lease-queue)** (`FOR UPDATE SKIP LOCKED` claims, per-attempt lease tokens, `LISTEN/NOTIFY` wake-up, tested on PostgreSQL 13 & 16).

---

## Portfolio & License

- **Author:** Ye Win Tay Za — [www.cloudbytz.io](https://www.cloudbytz.io) · [LinkedIn](https://www.linkedin.com/in/yewintayza/) · [GitHub](https://github.com/ywtzdev)
- **License:** Documentation, diagrams, and sanitized excerpts are published for portfolio and engineering review only. All rights reserved; production applications and backend source code are proprietary.
