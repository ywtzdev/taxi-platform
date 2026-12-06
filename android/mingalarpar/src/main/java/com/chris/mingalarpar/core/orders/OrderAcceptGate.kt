package com.chris.mingalarpar.core.orders

import android.content.Context
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore
import kotlin.math.ceil

/**
 *
 * Call Me parity: every recipient must finish the order audio (when present)
 * and then wait three seconds before accepting. Orders without audio use one
 * three-second first-seen window. The persisted order deadline is shared by
 * popup, in-app order details, Active Orders and notification actions.
 *
 * There is deliberately no VIP bypass. Reopening/replaying an order never
 * moves an expired deadline forward and never re-locks that order.
 */
object OrderAcceptGate {
    private const val PREFS = "mingalarpar_callme_global_accept_gate_v1_1"
    private const val PERMANENTLY_READY = 0L
    const val FIRST_WINDOW_MS = 3_000L

    data class Status(
        val ready: Boolean,
        val waitingForAudio: Boolean,
        val remainingMs: Long,
        val expired: Boolean = false
    ) {
        fun buttonText(): String = when {
            expired -> "ကမ်းလှမ်းချိန် ကုန်ဆုံးပါပြီ"
            ready -> "လက်ခံမည်"
            waitingForAudio -> "အသံပြီးမှ လက်ခံနိုင်မည်"
            else -> "${ceil(remainingMs / 1000.0).toInt().coerceAtLeast(1)} sec စောင့်ပါ"
        }

        fun blockedMessage(): String = when {
            expired -> "ဤ Order ကမ်းလှမ်းချိန် ကုန်ဆုံးပါပြီ။"
            waitingForAudio -> "Order အသံပြီးဆုံးပြီး 3 sec ကြာမှ လက်ခံနိုင်ပါမည်။"
            else -> "Order စဝင်ပြီး 3 sec ကြာမှ လက်ခံနိုင်ပါမည်။"
        }
    }

    @Synchronized
    fun register(
        context: Context,
        orderId: String,
        hasAudio: Boolean,
        now: Long = System.currentTimeMillis()
    ): Status {
        if (orderId.isBlank()) return Status(false, false, FIRST_WINDOW_MS)
        val preferences = prefs(context)
        val key = key(orderId)
        if (!preferences.contains(key)) {
            preferences.edit()
                .putLong(key, now + FIRST_WINDOW_MS)
                .putBoolean(hasAudioKey(orderId), hasAudio)
                .putBoolean(audioDoneKey(orderId), !hasAudio)
                .apply()
        } else if (hasAudio && !preferences.getBoolean(hasAudioKey(orderId), false)) {
            preferences.edit()
                .putBoolean(hasAudioKey(orderId), true)
                .putBoolean(audioDoneKey(orderId), false)
                .apply()
        }

        // No-audio smart orders complete presentation immediately but still
        // retain the mandatory three-second window.
        if (SmartDispatchOfferStore.isSmart(context, orderId) && !hasAudio) {
            SmartDispatchOfferStore.markAudioCompleted(context, orderId, now)
        }
        return currentStatus(context, orderId, now)
    }

    @Synchronized
    fun markAudioCompleted(
        context: Context,
        orderId: String,
        now: Long = System.currentTimeMillis()
    ) {
        if (orderId.isBlank()) return
        SmartDispatchOfferStore.markAudioCompleted(context, orderId, now)
        val preferences = prefs(context)
        val key = key(orderId)

        // Legacy audio follows the same actual-audio-finished +3 sec rule.
        if (!SmartDispatchOfferStore.isSmart(context, orderId)) {
            if (preferences.getBoolean(audioDoneKey(orderId), false)) return
            val current = preferences.getLong(key, Long.MAX_VALUE)
            val editor = preferences.edit()
                .putBoolean(hasAudioKey(orderId), true)
                .putBoolean(audioDoneKey(orderId), true)
            if (!preferences.contains(key)) {
                editor.putLong(key, now + FIRST_WINDOW_MS).apply()
            } else {
                editor.putLong(key, maxOf(current, now + FIRST_WINDOW_MS)).apply()
            }
        }
    }

    fun currentStatus(
        context: Context,
        orderId: String,
        now: Long = System.currentTimeMillis()
    ): Status {
        if (orderId.isBlank()) return Status(false, false, FIRST_WINDOW_MS)
        if (SmartDispatchOfferStore.isSmart(context, orderId)) {
            val audioDone = SmartDispatchOfferStore.audioCompleted(context, orderId)
            val sequential = SmartDispatchOfferStore.wave(context, orderId) == "D1S"
            if (sequential && !CustomerOfferWindow.visible(context, orderId, now)) return Status(false, false, 0L, expired = true)
            if (sequential && audioDone && !CustomerOfferWindow.confirmed(context, orderId)) {
                CustomerOfferWindow.completePresentation(context, orderId)
                return Status(false, false, FIRST_WINDOW_MS)
            }
            val serverNotBefore = if (sequential) CustomerOfferWindow.acceptAt(context, orderId)
                else SmartDispatchOfferStore.acceptNotBefore(context, orderId)
            val localNotBefore = SmartDispatchOfferStore.localUnlockAt(context, orderId)
            val deviceNotBefore = prefs(context).getLong(key(orderId), now + FIRST_WINDOW_MS)
            val unlockAt = maxOf(serverNotBefore, localNotBefore, deviceNotBefore)
            val remaining = (unlockAt - now).coerceAtLeast(0L)
            if (!audioDone) return Status(false, true, remaining.coerceAtLeast(FIRST_WINDOW_MS))
            if (remaining > 0L) return Status(false, false, remaining)
            return Status(true, false, 0L)
        }

        val preferences = prefs(context)
        val key = key(orderId)
        if (!preferences.contains(key)) return Status(false, false, FIRST_WINDOW_MS)
        if (
            preferences.getBoolean(hasAudioKey(orderId), false) &&
            !preferences.getBoolean(audioDoneKey(orderId), false)
        ) {
            return Status(false, true, FIRST_WINDOW_MS)
        }
        return statusFor(preferences.getLong(key, PERMANENTLY_READY), now)
    }

    fun requireReady(context: Context, orderId: String, hasAudio: Boolean) {
        val status = register(context, orderId, hasAudio)
        if (!status.ready) throw IllegalStateException(status.blockedMessage())
    }

    @Synchronized
    fun clear(context: Context, orderId: String) {
        if (orderId.isBlank()) return
        prefs(context).edit()
            .putLong(key(orderId), PERMANENTLY_READY)
            .putBoolean(audioDoneKey(orderId), true)
            .apply()
    }

    internal fun statusFor(unlockAt: Long, now: Long): Status = when {
        unlockAt <= PERMANENTLY_READY -> Status(true, false, 0L)
        unlockAt <= now -> Status(true, false, 0L)
        else -> Status(false, false, unlockAt - now)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(orderId: String) = "order_${orderId.trim()}"
    private fun hasAudioKey(orderId: String) = "has_audio_${orderId.trim()}"
    private fun audioDoneKey(orderId: String) = "audio_done_${orderId.trim()}"
}
