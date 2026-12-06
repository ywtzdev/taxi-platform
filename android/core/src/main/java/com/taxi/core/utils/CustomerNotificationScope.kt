package com.taxi.core.utils

/** Presentation scope only; server permissions and chat participant checks remain authoritative. */
object CustomerNotificationScope {
    fun remoteRelevant(text: String, channelId: String, phone: String, userId: String): Boolean {
        val p = phone.trim()
        val id = userId.trim()
        if (p.isBlank()) return false
        return when {
            text.startsWith("ACCEPT_NOTI_V4|") -> text.split("|").getOrNull(5) == p
            text.startsWith("FREEZE_NOTI|") -> text.split("|").getOrNull(2) == p
            text.startsWith("ACCEPT_NOTI") || text.startsWith("CANCEL_NOTI|") -> false
            else -> channelId == p || (id.isNotBlank() && channelId == id)
        }
    }

    fun localRelevant(action: String, category: String, ownerPhone: String, creatorPhone: String,
                      phone: String, channelId: String, knownOwnedOrder: Boolean = false): Boolean {
        val p = phone.trim()
        if (p.isBlank() || ownerPhone != p) return false
        return when (action.trim().uppercase()) {
            "ORDER_ACCEPTED", "ORDER_FROZEN", "ORDER_CANCELLED", "ORDER_CANCELED", "DRIVER_ARRIVED",
            "ORDER_STARTED", "TRIP_STARTED", "TRIP_COMPLETED", "SYNC_ORDER" ->
                creatorPhone == p || (creatorPhone.isBlank() && knownOwnedOrder)
            "CHAT_MESSAGE" -> category in setOf("private_messages", "support_chats") && channelId.isNotBlank()
            "WALLET_EVENT" -> true
            else -> false
        }
    }
}
