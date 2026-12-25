# Android Reliability Patterns (Sanitized Excerpts)

Representative patterns used inside the shared `:core` Kotlin module powering both Call Me Taxi and Mingalarpar Taxi.

---

## 1. Transient vs. Permanent Failure Separation in GPS Road-Gap Bridging

When mobile data drops out for minutes in a GPS-jammed zone, a naive fixed retry counter (e.g., drop after 12 attempts) silently discards valid trip distance right before signal returns. Separating transient I/O errors from permanent validation errors fixes this cleanly:

```kotlin
sealed interface GapBridgeOutcome {
    data class Applied(val bridgedMeters: Double) : GapBridgeOutcome
    data class TransientFailure(val reason: String) : GapBridgeOutcome   // IO / timeout / HTTP 5xx -> retry with backoff
    data class PermanentFailure(val reason: String) : GapBridgeOutcome   // HTTP 400 / 422 -> drop without blocking queue
}

fun nextBackoffMs(attempt: Int): Long {
    val shift = attempt.coerceIn(0, 4) // 2s, 4s, 8s, 16s, capped at 30s
    return (2_000L shl shift).coerceAtMost(30_000L)
}
```

- **Waiting gaps** (vehicle stationary during outage) short-circuit immediately to `0 m` without an API call.
- **Single-apply deduplication** ensures a recovered bridge segment is never added twice across app restarts.

---

## 2. Cancellable OkHttp Calls Under a Strict Finish-Trip Budget

Blocking `call.execute()` inside a coroutine ignores `withTimeoutOrNull(2500)` until the underlying socket times out. Wrapping `call.enqueue()` inside `suspendCancellableCoroutine` aborts both header and body reads immediately when the driver finishes a trip:

```kotlin
suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            if (!cont.isActive) {
                response.close()
                return
            }
            cont.resume(response) { response.close() }
        }
    })
}
```

---

## 3. Monotonic Clock Span Tracking for GPS Outage Duration

Wall-clock time (`System.currentTimeMillis()`) jumps backwards or forwards on NTP sync and OEM clock drift (observed up to 77 s ahead in production). Outage duration tracking uses Android's monotonic clock paired with an explicit `jammedSpanOpen` state flag so `0 ms` initial states never masquerade as closed spans:

```kotlin
fun onShieldStateChanged(isJammed: Boolean, nowElapsedMs: Long) {
    if (isJammed && !jammedSpanOpen) {
        jammedSpanOpen = true
        jamStartElapsedMs = nowElapsedMs
    } else if (!isJammed && jammedSpanOpen) {
        accumulatedJamMs += (nowElapsedMs - jamStartElapsedMs).coerceAtLeast(0L)
        jammedSpanOpen = false
    }
}
```

---

## 4. Foreground-Service Start Contract Guard

On Android 12–15, calling `startForegroundService()` and then stopping without calling `startForeground()` triggers `ForegroundServiceDidNotStartInTimeException` crashes—particularly on OEM ROMs that refuse `location` type temporarily in the background.

Key invariants enforced by the shared `:core` guard:
1. Never call `stopService()` while a `startForegroundService()` promotion is still pending.
2. If the primary foreground service type throws `SecurityException` / `ForegroundServiceStartNotAllowedException`, immediately promote with `FOREGROUND_SERVICE_TYPE_SHORT_SERVICE` to satisfy the OS contract before stopping cleanly.
3. Never demote an already-promoted foreground service.
4. Re-verify session state and location permission *after* promotion completes.
