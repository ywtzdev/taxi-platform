package com.taxi.core.core.notifications

/** Pure policy shared by FCM notification, sound and overlay handling. */
object PushDeliveryPolicy {
    fun isNewOrder(action: String): Boolean =
        action == "SYNC_ORDER" || action == "NEW_ORDER" || action == "ORDER_NEW"

    fun shouldDeliver(
        offline: Boolean,
        action: String,
        chatCategory: String
    ): Boolean = !offline || (action == "CHAT_MESSAGE" && chatCategory == "private_messages")
}
