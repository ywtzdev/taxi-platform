package com.christayza.pickuptaxi.core.orders

import android.content.Context
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore
import kotlin.math.ceil

/**
 *
 * Acceptance is locked only once per order for the first three seconds after
 * that order is first registered on this device. Audio completion/replay is NOT
 * part of the lock state. Once the three-second window expires, this order stays
 * accept-ready permanently in this app install.
 */
object OrderAcceptGate {
    private const val PREFS = "callmetaxi_order_accept_gate_v2"
    private const val PERMANENTLY_READY = 0L
    const val FIRST_WINDOW_MS = 3_000L

    data class Status(
        val ready: Boolean,
        val waitingForAudio: Boolean,
        val remainingMs: Long
    ) {
        fun buttonText(): String = when {
            ready -> "လက်ခံမည်"
            else -> "${ceil(remainingMs / 1000.0).toInt().coerceAtLeast(1)} sec စောင့်ပါ"
        }

        fun blockedMessage(): String =
            "Order စဝင်ပြီး 3 sec ကြာမှ လက်ခံနိုင်ပါမည်။"
    }

    @Synchronized
    fun register(
        context: Context,
        orderId: String,
        @Suppress("UNUSED_PARAMETER") hasAudio: Boolean,
        now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()
    ): Status {
        if (orderId.isBlank()) return Status(false, false, FIRST_WINDOW_MS)
        val preferences = prefs(context)
        val key = key(orderId)

        // One-time only. A later audio replay, screen reopen or recovery must not
        // move this timestamp forward and must never re-lock an expired order.
        if (!preferences.contains(key)) {
            preferences.edit().putLong(key, now + FIRST_WINDOW_MS).apply()
        }

        return currentStatus(context, orderId, now)
    }

    @Synchronized
    fun markAudioCompleted(
        context: Context,
        orderId: String,
        @Suppress("UNUSED_PARAMETER") now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()
    ) {
        if (orderId.isBlank()) return
        SmartDispatchOfferStore.markAudioCompleted(context, orderId, now)
        val preferences = prefs(context)
        val key = key(orderId)

        // Compatibility for a completion callback that somehow arrives before
        // register(): completion proves the intro already happened, so unlock.
        // Existing gate timestamps are intentionally NEVER extended here.
        if (!preferences.contains(key)) {
            preferences.edit().putLong(key, PERMANENTLY_READY).apply()
        }
    }

    fun currentStatus(
        context: Context,
        orderId: String,
        now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()
    ): Status {
        if (orderId.isBlank()) return Status(false, false, FIRST_WINDOW_MS)
        if (SmartDispatchOfferStore.isSequential(context, orderId)) {
            if (!SmartDispatchOfferStore.isOffered(context, orderId, now)) return Status(false, false, 0L)
            val remaining = (SmartDispatchOfferStore.acceptNotBefore(context, orderId) - now).coerceAtLeast(0L)
            return Status(remaining == 0L, false, remaining)
        }
        if (SmartDispatchOfferStore.isSmart(context, orderId)) {
            // The same rule on every surface (popup, in-app, Active Orders list):
            // VIP: accept at once. Others: the server lock (offer + voice length + 3 s); once the voice note has
            // really finished on this phone, also that moment + 3 s. Replays never move it (set once).
            val remaining = (smartUnlockAt(context, orderId) - now).coerceAtLeast(0L)
            return if (remaining > 0L) Status(false, false, remaining) else Status(true, false, 0L)
        }
        val preferences = prefs(context)
        val key = key(orderId)
        if (!preferences.contains(key)) return Status(false, false, FIRST_WINDOW_MS)
        return statusFor(preferences.getLong(key, PERMANENTLY_READY), now)
    }

    /**
     *
     * Outside-app Smart popup timing is intentionally different from Active Orders:
     * - normal: actual local audio completion + 3 seconds
     * - GLOBAL VIP: actual local audio completion + 0 seconds
     *
     * SmartDispatchOfferStore records the local unlock boundary when audio really
     * completes. The server offer boundary remains an authoritative lower bound.
     * Active/in-app surfaces MUST keep using currentStatus(), which stays audio-free.
     */
    fun currentOutsidePopupStatus(
        context: Context,
        orderId: String,
        now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()
    ): Status {
        if (orderId.isBlank()) return Status(false, false, FIRST_WINDOW_MS)
        if (SmartDispatchOfferStore.isSequential(context, orderId)) {
            if (!SmartDispatchOfferStore.isOffered(context, orderId, now)) return Status(false, false, 0L)
            val remaining = (SmartDispatchOfferStore.acceptNotBefore(context, orderId) - now).coerceAtLeast(0L)
            return Status(remaining == 0L, false, remaining)
        }
        if (!SmartDispatchOfferStore.isSmart(context, orderId)) {
            return currentStatus(context, orderId, now)
        }

        // A VIP is never locked, not even while the voice note plays.
        if (!SmartDispatchOfferStore.isVip(context, orderId) && !SmartDispatchOfferStore.audioCompleted(context, orderId)) {
            return Status(false, true, FIRST_WINDOW_MS)
        }

        val remaining = (smartUnlockAt(context, orderId) - now).coerceAtLeast(0L)
        if (remaining > 0L) return Status(false, false, remaining)
        return Status(true, false, 0L)
    }

    /** VIP: the server lock only (0 s). Others: server lock, and local voice-note end + 3 s once it finished. */
    private fun smartUnlockAt(context: Context, orderId: String): Long {
        val serverNotBefore = SmartDispatchOfferStore.acceptNotBefore(context, orderId)
        if (SmartDispatchOfferStore.isVip(context, orderId)) return serverNotBefore
        val localNotBefore = if (SmartDispatchOfferStore.audioCompleted(context, orderId))
            SmartDispatchOfferStore.localUnlockAt(context, orderId) else 0L
        return maxOf(serverNotBefore, localNotBefore)
    }

    fun requireOutsidePopupReady(context: Context, orderId: String, hasAudio: Boolean) {
        register(context, orderId, hasAudio)
        val status = currentOutsidePopupStatus(context, orderId)
        if (!status.ready) throw IllegalStateException(status.blockedMessage())
    }

    fun requireReady(context: Context, orderId: String, hasAudio: Boolean) {
        val status = register(context, orderId, hasAudio)
        if (!status.ready) throw IllegalStateException(status.blockedMessage())
    }

    @Synchronized
    fun clear(context: Context, orderId: String) {
        if (orderId.isBlank()) return

        // Do not remove the key. Keeping the permanent-ready sentinel guarantees
        // the same order can never be re-locked by a later replay/recovery path.
        prefs(context).edit().putLong(key(orderId), PERMANENTLY_READY).apply()
    }

    internal fun statusFor(unlockAt: Long, now: Long): Status = when {
        unlockAt <= PERMANENTLY_READY -> Status(true, false, 0L)
        unlockAt <= now -> Status(true, false, 0L)
        else -> Status(false, false, unlockAt - now)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(orderId: String) = "order_${orderId.trim()}"
}
