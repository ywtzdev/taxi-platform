# GPS Anti-Spoofing Shield & Meter Integrity

Operating real-time taximeters in Yangon presents an unusual field challenge: localized **GNSS jamming and GPS spoofing** combined with intermittent mobile data dropouts. Under jamming, raw Android fused locations can either stall completely for minutes or teleport kilometers away to spoofed coordinates—causing naive taximeters to either undercount real distance or overcharge passengers with synthetic jumps.

This document describes the multi-layer defense architecture designed and deployed across both backends, the dedicated Geo VPS, and the Android `:core` meter pipeline.

---

## Defense-in-Depth Pipeline

```mermaid
flowchart LR
  subgraph Device["Android Meter Engine (:core + App)"]
    RAW["Fused GPS + Raw GNSS<br/>+ Network Location<br/>+ Accelerometer Motion"]
    SHIELD["YangonShieldEvaluator<br/>Monotonic Clock Span<br/>Cross-Check & Motion Gate"]
    STAB["TripGpsStabilizer<br/>Stationary Drift Filter<br/>Roundabout Preservation<br/>Jump Rejection"]
    Q["PendingGapBridgeQueue<br/>Single-Apply Dedup<br/>Exponential Backoff (2s..30s)<br/>Waiting Gap = 0m"]
  end

  subgraph Backend["Company Backend API"]
    VAL["Road-Gap Validator<br/>Straight-Line vs Road Sanity<br/>Shadow Mode Isolation"]
    EV["Device Meter Evidence V2<br/>Trusted km / Bridged km<br/>Rejected Jumps / Jam Secs<br/>Confidence Grade"]
  end

  subgraph Geo["Dedicated Geo VPS (Isolated)"]
    ORS["Self-Hosted OpenRouteService<br/>Road Snap + Multi-Waypoint"]
    RADAR["Yangon Shield Radar<br/>Rolling Consensus Window<br/>Advisory Telemetry"]
  end

  RAW --> SHIELD --> STAB
  STAB -- "Normal Fix" --> EV
  STAB -- "GPS Outage Gap" --> Q
  Q -- "Cancellable HTTPS<br/>(2.5s Finish Guard)" --> VAL
  VAL -- "mTLS + Token" --> ORS
  VAL -. "Advisory Lookup" .-> RADAR
  VAL --> EV
```

---

## Key Engineering Controls

### 1. Stationary Drift, Roundabout Accuracy & Jump Filtering
- **Stationary drift elimination:** Tightened displacement and accuracy gating prevents GPS jitter while parked from accumulating phantom meter distance (reproduced and fixed from 120 m drift in testing to 0 m).
- **Roundabout distance preservation:** Tuned turn-angle and chord filtering so tight circular trajectories (Yangon roundabouts) retain true road distance instead of clipping segments.
- **Monotonic jammer duration clock:** Outage/jamming spans use Android's monotonic `SystemClock.elapsedRealtime()` with explicit `jammedSpanOpen` state tracking—preventing wall-clock adjustments or `0 ms` edge timestamps from inflating jam duration or falsely flagging clean trips.

### 2. Resilient, Cancellable ORS Road-Gap Bridging
When genuine GPS drops out mid-trip and later recovers cleanly:
- The client queues the `(startPoint, endPoint)` bridge request in a shared `:core` `PendingGapBridgeQueue` persisted across app restarts.
- **Transient vs. permanent failure separation:** Temporary network/5xx errors retry with bounded exponential backoff (`2 s → 30 s`) instead of abandoning distance after a fixed retry count; permanent `400/422` rejections drop cleanly so bad coordinates never stall the queue.
- **Zero-cost waiting gaps:** Gaps where the driver remained stationary/waiting apply `0 m` immediately.
- **Strict finish-time cancellation:** Bridge calls execute via `suspendCancellableCoroutine` wrapping OkHttp `call.enqueue` with `invokeOnCancellation { call.cancel() }`. When a driver taps **Finish Trip**, a 2.5-second budget aborts in-flight socket reads immediately so trip completion never hangs.
- **Server-side distance sanity:** The backend rejects physically impossible road snaps (e.g., an ORS detour shorter than a fraction of straight-line separation or implausible highway detours) so corrupted waypoints cannot distort fares.

### 3. Shadow-Mode Billing Isolation & Privacy-Preserving Radar
- **Zero accidental fare inflation:** Experimental network-assisted multi-waypoint routing runs strictly in **shadow mode** (`affectBilling = false`)—logged for side-by-side comparison against real vehicle odometers without altering customer fares.
- **Advisory-only radar consensus:** Anonymized anomaly reports aggregate on the dedicated Geo VPS using rolling time-window consensus across distinct hashed reporters (preventing single-driver spoofing or stale-cache blocking when upstream connectivity blinks). Radar output remains advisory rather than silently zeroing out valid trips.

### 4. Device Meter Evidence V2 (Auditability for Disputes)
Every trip can record structured meter evidence alongside the receipt:
- `trustedGpsKm` — distance accumulated from verified GPS fixes
- `orsBridgedKm` — distance recovered via road-gap bridging
- `rejectedJumpKm` — distance explicitly discarded as GPS jumps/spoofs
- `gpsOutageSeconds` — monotonic outage duration
- `meterConfidence` — explicit confidence indicator (`HIGH` / `MEDIUM` / `LOW` / `UNKNOWN`, never defaulting missing legacy data to fake `HIGH`)

---

## Verification & Honest Boundaries

- **Verified in automated testing:** 846 Android unit tests (`:core` 130, Call Me 373, Mingalarpar 336), 48 backend geo/radar/meter/receipt tests, and 32 additional meter scenarios covering stationary drift, roundabouts, 12+ transient outage retries, finish-timeout cancellation, and shadow-mode isolation.
- **Pending real-world validation:** The latest client-side GNSS/motion/evidence improvements live in signed field-test APKs undergoing physical-vehicle odometer validation in Yangon before Play Store rollout. No speculative "% anti-jamming guarantee" is claimed until field telemetry confirms real-world accuracy.
