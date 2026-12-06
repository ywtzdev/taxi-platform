package com.christayza.pickuptaxi.feature.chat

import com.taxi.core.models.ChatMessage
import com.taxi.core.feature.chat.ChatReadPolicy

/** Driver's personal Support badge must never aggregate the staff Support inbox. */
object SupportUnreadScope {
    fun driverCount(threads: Map<String, List<ChatMessage>>, phone: String, userId: String,
                    alreadyRead: (ChatMessage) -> Boolean): Int {
        if (phone.isBlank()) return 0
        return threads[phone].orEmpty().count { msg ->
            !msg.type.equals("chat_bell", ignoreCase = true) &&
                ChatReadPolicy.incoming(msg, "support_chats", phone, userId, phone, staff = false) &&
                !alreadyRead(msg)
        }
    }
}
