package com.christayza.pickuptaxi.core.orders

/** Fake presentation only. No real order acceptance or dispatch uses this clock. */
class FakeOrderAcceptWindow(serverDelayMs: Long?) {
    // CALLMETAXI_FAKE_ORDER_REALISM_V2: creator-chosen take time, 1-30 whole seconds.
    val postUnlockDelayMs = serverDelayMs?.takeIf { it in 1_000L..30_000L && it % 1_000L == 0L } ?: 2_000L
    var unlockElapsedMs: Long? = null
        private set

    fun audioFinished(nowElapsedMs: Long) {
        if (unlockElapsedMs == null) unlockElapsedMs = nowElapsedMs + COUNTDOWN_MS
    }

    fun remainingCountdownMs(nowElapsedMs: Long): Long =
        remainingCountdownMs(unlockElapsedMs, nowElapsedMs)

    fun remainingPresentationMs(nowElapsedMs: Long): Long =
        unlockElapsedMs?.let { (it + postUnlockDelayMs - nowElapsedMs).coerceAtLeast(0L) }
            ?: Long.MAX_VALUE

    fun canPresentAccepted(nowElapsedMs: Long, serverOutcomeKnown: Boolean): Boolean =
        serverOutcomeKnown && unlockElapsedMs != null && remainingPresentationMs(nowElapsedMs) == 0L

    companion object {
        const val COUNTDOWN_MS = 3_000L
        fun remainingCountdownMs(unlockElapsedMs: Long?, nowElapsedMs: Long): Long =
            unlockElapsedMs?.let { (it - nowElapsedMs).coerceAtLeast(0L) } ?: COUNTDOWN_MS
    }
}
