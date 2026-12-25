# Curated Engineering Pattern Highlights

Because the full Android and backend production codebases are maintained in private repositories, this folder shares small, self-contained, sanitized design patterns illustrating how tricky production edge cases are handled across the platform.

- **[Android Reliability Patterns (`Kotlin`)](android-patterns.md)**
  - Answering `startForegroundService()` safely with `shortService` fallback
  - Separating transient network retries from permanent rejections in the GPS road-gap bridge queue
  - Cancellable OkHttp execution for strict trip-finish latency budgets
  - Monotonic jammer outage duration tracking (`elapsedRealtime()`)
- **[Backend & Ops Patterns (`Node.js / PostgreSQL`)](backend-patterns.md)**
  - Bounded `SKIP LOCKED` session pruning without forced sign-outs
  - Serialisable transaction retry (`40001` / `40P01`) with per-client promise serialization
  - Staged container readiness gate before syncing live deployment directories

For full standalone runnable open-source code extracted from this platform, see **[ywtzdev/pg-lease-queue](https://github.com/ywtzdev/pg-lease-queue)**.
