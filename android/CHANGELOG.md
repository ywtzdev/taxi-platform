# TaxiAndroid — Release Changelog

Single Gradle workspace (`:core`, `:callme`, `:mingalarpar`) for both production apps.
Newest first. `versionCode` is authoritative for Google Play Console and Firebase Crashlytics.

## 1.8.3 — 2026-12-06
- **Call Me Taxi** (`com.christayza.pickuptaxi`): `versionCode = 62`, `versionName = "1.8.3"`
- **Mingalar Par Taxi** (`com.chris.mingalarpar`): `versionCode = 56`, `versionName = "1.8.3"`

### Highlights (both apps)
- **App Update Store Launch (`00af094`):** Update prompt explicitly targets Google Play Store (`com.android.vending`) instead of letting OEM default app stores hijack `market://`.
- **Phase H4 — Foreground Service Start-Contract Sweep (`e8dfa16`, `a9ae94e`):** Shared `ForegroundStartContract` (`shortService` on API 34+, plain `startForeground` below API 34, minimal notification fallback) plus `onTimeout()` overrides across every FGS (`DriverPresenceLocationService`, `AppRunningService`, `FloatingWidgetService`, `IncomingOrderOverlayService`, `AnnouncementPlaybackService`, and Call Me's `CustomerPickupLocationService`, `DriverSnapshotService`, `TestOrderOverlayService`).
- **Mingalarpar AppRunningService WakeLock Hardening (`fea4ba4`):** Synchronized non-reference-counted `ServiceWakeLockController` preventing post-`onDestroy` watchdog re-acquire races.
- **Overlay Window Detach & Map Disposal Guard (`957200b`):** Shared `OverlayWindowManagerGuard` enforcing idempotent main-thread `isAttachedToWindow`-checked `WindowManager` removal/layout updates across all overlay services, plus Call Me `SelfHostedCustomerMap` disposal guard.
- **Ticker Cache Ordering Fix (`cf88080`):** `TickerBannerController` persists cache before publishing new state version inside `stateLock`, eliminating flaky async cache-write races.

## 1.8.2 — 2026-12-03 … 2026-12-04
- **Call Me Taxi** (`com.christayza.pickuptaxi`): `versionCode = 61`, `versionName = "1.8.2"`
- **Mingalar Par Taxi** (`com.chris.mingalarpar`): `versionCode = 55`, `versionName = "1.8.2"` (bumped `54 -> 55` on 2026-12-04)

### Highlights (both apps)
- **Feature F1 — Admin Ticker Banner ("နဖူးစည်း"):** Admin/SuperAdmin-controlled scrolling top announcement banner visible on every screen (signed in or signed out), public `TICKER_BANNER_GET` polling + `TickerBannerV1` realtime + `TICKER_BANNER_CACHE_V1` cache + 409 conflict reload.
- **Phase H1 (a/b/c) — Navigation & Session Reliability:** Preserved back stack/drawer/scroll across `am kill` & config changes; migrated Call Me to `DeviceIdentityStore` + `SecureLoginStore` + `BackendSessionRestorer`; offline cold start stays on home with non-blocking reconnecting banner and auto-reconnects via un-gated `networkAvailableVersion`.
- **Phase H3a / H3a-fix — Crashlytics Fixes:** Shared `ForegroundServiceLifecycleGuard` (promote-first + `stopSelf(latestStartId)` + location FGS precheck + Call Me in-place `refreshMode()` for 3–5 s live ride tracking) fixing `ForegroundServiceDidNotStartInTimeException` on Android 15; OkHttp error normalizer fixing Appwrite `Client.kt:501` NPE.
- **Phase H3 — Order Delivery Reliability:** Shared `FcmPushPipeline` for killed-state FCM order overlay + sound; Mingalarpar `markSessionReady` awaits `requireToken()` before opening realtime.

## 1.8.1 — 2026-12-02
- **Call Me Taxi:** `versionCode = 60`, `versionName = "1.8.1"`
- **Mingalar Par Taxi:** `versionCode = 53`, `versionName = "1.8.1"`
- Initial unified `TaxiAndroid` shared-module baseline (`:core` + `:callme` + `:mingalarpar`).
