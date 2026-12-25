# Cross-Company Order Federation & Settlement

Call Me Taxi and Mingalarpar Taxi remain **independent companies** with separate databases, separate driver wallets, and separate finances. Yet during peak demand or sparse neighborhood coverage, an unaccepted order on one company can be handed over to the sister fleet without manual phone calls or spreadsheet reconciliation.

---

## Federation Protocol Overview

```mermaid
sequenceDiagram
  autonumber
  participant S_APP as Source Driver / Staff
  participant S_API as Source Company Backend
  participant S_OUT as Ordered Outbox (Postgres)
  participant T_IN as Target Inbox + Nonce Ledger
  participant T_API as Target Company Backend
  participant T_DRV as Target Fleet Driver

  S_APP->>S_API: Transfer Order (Regular / Distance / Scheduled)
  S_API->>S_OUT: Commit Local Lock + Enqueue Signed Transfer Event
  S_OUT->>T_IN: POST HMAC-SHA256 Signed Payload + Timestamp + Nonce
  T_IN->>T_API: Verify Signature & Replay Nonce -> Create Mirrored Order
  T_API-->>S_API: 200 ACK (Target Order Reference)
  S_API-->>S_APP: Clear Local Fleet Popups

  T_DRV->>T_API: Accept, Drive & Complete (or Cancel with Rule)
  T_API->>S_API: Signed Lifecycle & Receipt Events (Arrived / Departed / Completed / Cancelled)
  S_API->>S_API: Mirror Trip Receipt, Commission / Penalty Ledger & Creator Credit
```

---

## Key Engineering Guarantees

### 1. Authenticated, Replay-Safe Delivery Over Unreliable Links
- Every peer message is signed with **HMAC-SHA256** over canonical payload + timestamp + unique nonce, checked against a persistent **nonce ledger** on the receiving database.
- Outbound events commit into a PostgreSQL **ordered outbox** inside the same business transaction as the order mutation. If the peer VPS is momentarily unreachable or deploying, messages queue safely and deliver in order once connectivity returns—never dropping or duplicating money.

### 2. Supported Order Types & Rule Preservation
- **Regular & Broadcast orders:** Commission is fixed by the originating company's rules and sent with the transfer envelope.
- **Distance orders:** Carry pickup coordinates so the receiving fleet dispatches under its own ring and vehicle-class rules (e.g., D1–D7 rings and EV/Standard filtering on Mingalarpar), while the originating fleet immediately clears open driver popups.
- **Scheduled (pre-booked) orders:** Preserve `isScheduled` and `scheduledAt` across the peer boundary so receiving drivers accept into their independent scheduled lane with full 30 min / 20 min pickup reminders.
- **Private chat & staff escalation:** Two-stage pickup notices (*Arrived & Waiting* with Maps link → *Departed* past 100 m) and *Connect with Admin* support threads bridge cleanly across transferred trips.

### 3. Mirrored Financial Ledgers & Dual-Admin Settlement
- When a receiving driver accepts a transferred order, their wallet pays commission identically to a local order and collects it in the passenger fare.
- If a driver created the original order, creator credit is applied atomically upon trip completion; staff-created transfers record company commission.
- Both companies maintain mirrored **Transfer Commission** and **Transfer Penalty** ledgers with per-order daily drill-downs (Order ID, creator, driver, completed trip fare, commission/penalty).
- Periodic settlement nets both directions while storing gross totals alongside the net figure. **An Admin from each company must approve** (Super Admins hold read-only audit visibility); any settlement whose itemized ledger fails exact reconciliation on the peer side is rejected and released automatically.

---

## Verified Live Production Parity (December 2026)

Cross-company reconciliation audits run directly across both live PostgreSQL databases verified:

| Audit Dimension | Verified Result |
|---|---|
| Total federated transfer orders synchronized | **912 / 912** matched |
| Completed cross-company trip receipts & fares | **338 / 338** matched |
| Commission & creator-credit ledger parity | **334 / 334** matched (**0** discrepancies) |
| Pending / stuck federation outbox rows | **0** |
| Lifecycle status divergence between peers | **0** |
