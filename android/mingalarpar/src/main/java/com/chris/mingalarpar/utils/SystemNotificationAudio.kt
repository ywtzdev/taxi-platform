package com.chris.mingalarpar.utils

import android.content.Context
import com.chris.mingalarpar.R

object SystemNotificationAudio {
    fun isLifecycle(type: String): Boolean = LifecycleSoundOutbox.soundName(type) != null
    fun hasCustomChatSound(type: String, text: String): Boolean = isLifecycle(type) || resolveLegacy(type, text) != 0

    fun playForChat(context: Context, type: String, text: String, eventId: String = "", channelId: String = ""): Boolean {
        if (isLifecycle(type)) return LifecycleSoundPlayer.enqueue(context, type, eventId, channelId, text)
        val resId = resolveLegacy(type, text)
        if (resId == 0) return false
        return LowWalletAlerts.chat(context.applicationContext, eventId, channelId, text)
    }
    private fun resolveLegacy(type: String, text: String): Int = when (type.trim().lowercase()) {
        "low_balance_3000", "low_balance_2000" -> R.raw.low
        else -> if (isLowBalanceWarning(text)) R.raw.low else 0
    }

    private fun isLowBalanceWarning(value: String): Boolean {
        val text = value.lowercase()
        val mentionsBalance = text.contains("ငွေလက်ကျန်") || text.contains("wallet balance")
        val mentionsThreshold = text.contains("၃၀၀၀") || text.contains("3000") ||
            text.contains("၂၀၀၀") || text.contains("2000")
        val mentionsLow = text.contains("အောက်") || text.contains("နှင့်အောက်") || text.contains("နည်းနေ") || text.contains("low")
        return mentionsBalance && mentionsThreshold && mentionsLow
    }
}
