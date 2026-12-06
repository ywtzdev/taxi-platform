package com.christayza.pickuptaxi.utils

import android.content.Context
import com.christayza.pickuptaxi.R

object SystemNotificationAudio {
    fun hasCustomChatSound(type: String, text: String): Boolean = resolve(type, text) != 0

    fun playForChat(context: Context, type: String, text: String): Boolean {
        if (DriverLifecycleForceAudio.wasRecentlyForced(type)) return true
        val resId = resolve(type, text)
        if (resId == 0) return false
        // customer/arrival/departure/end are app-owned raw audio. No default or
        // user-selected notification sound may replace them on playback failure.
        return if (isDedicatedLifecycleType(type)) {
            AppAudioRegistry.playRawOnly(context.applicationContext, resId)
        } else {
            AppAudioRegistry.playRaw(context.applicationContext, resId)
            true
        }
    }

    fun isDedicatedLifecycleType(type: String): Boolean =
        type.trim().lowercase() in setOf(
            "customer_contacting",
            "driver_arrived",
            "trip_departed",
            "trip_completed"
        )

    fun shouldPlayLifecycleAudio(
        type: String,
        currentPhone: String,
        creatorPhone: String,
        driverPhone: String
    ): Boolean = when (type.trim().lowercase()) {
        "customer_contacting" ->
            currentPhone.isNotBlank() && creatorPhone.isNotBlank() &&
                currentPhone.trim() == creatorPhone.trim()
        "trip_completed" ->
            currentPhone.isNotBlank() && driverPhone.isNotBlank() &&
                currentPhone.trim() == driverPhone.trim()
        else -> true
    }

    fun isNewDepositNotice(text: String): Boolean {
        val compact = text.filterNot { it.isWhitespace() }
        return compact.contains("ငွေသွင်းလွှာအသစ်")
    }

    private fun resolve(type: String, text: String): Int = when (type.trim().lowercase()) {
        "customer_contacting" -> R.raw.customer
        "driver_arrived" -> R.raw.youkshi
        "trip_departed" -> R.raw.satinhtwetkhwar
            "trip_completed" -> R.raw.end
            "money_sound" -> if (isNewDepositNotice(text)) R.raw.money else 0
        "low_balance_2000" -> R.raw.balance2000
        else -> if (isLowBalanceWarning(text)) R.raw.balance2000 else 0
    }

    private fun isLowBalanceWarning(value: String): Boolean {
        val text = value.lowercase()
        val mentionsBalance = text.contains("ငွေလက်ကျန်") || text.contains("wallet balance")
        val mentionsThreshold = text.contains("၂၀၀၀") || text.contains("2000")
        val mentionsLow = text.contains("အောက်") || text.contains("နှင့်အောက်") || text.contains("နည်းနေ") || text.contains("low")
        return mentionsBalance && mentionsThreshold && mentionsLow
    }
}
