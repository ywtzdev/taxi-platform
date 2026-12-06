package com.chris.mingalarpar.navigation

import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ChatNotificationTapTarget(
    val category: String,
    val channelId: String,
    val nonce: Long
)

object NotificationTapRouteStore {
    private val mutableTarget = MutableStateFlow<ChatNotificationTapTarget?>(null)
    val target = mutableTarget.asStateFlow()

    fun capture(intent: Intent?) {
        if (intent == null) return
        if (com.chris.mingalarpar.utils.SessionEventGate.isActive() &&
            !com.chris.mingalarpar.utils.SessionEventGate.owns(intent)
        ) return
        if (intent.getStringExtra("FCM_ACTION").orEmpty() != "CHAT_MESSAGE") return
        val category = intent.getStringExtra("OPEN_CHAT_CATEGORY").orEmpty().trim()
        val channelId = intent.getStringExtra("OPEN_CHAT_CHANNEL_ID").orEmpty().trim()
        if (channelId.isBlank()) return
        if (category != "private_messages" && category != "support_chats") return
        mutableTarget.value = ChatNotificationTapTarget(
            category = category,
            channelId = channelId,
            nonce = SystemClock.elapsedRealtimeNanos()
        )
    }

    fun consume(nonce: Long) {
        if (mutableTarget.value?.nonce == nonce) mutableTarget.value = null
    }

    fun clear() {
        mutableTarget.value = null
    }
}
