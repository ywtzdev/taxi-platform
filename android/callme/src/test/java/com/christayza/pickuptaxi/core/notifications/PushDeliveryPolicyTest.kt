package com.christayza.pickuptaxi.core.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.notifications.PushDeliveryPolicy

class PushDeliveryPolicyTest {
    @Test
    fun offlineSuppressesOrdersAndSystemNotifications() {
        assertFalse(PushDeliveryPolicy.shouldDeliver(true, "SYNC_ORDER", ""))
        assertFalse(PushDeliveryPolicy.shouldDeliver(true, "ORDER_CANCELLED", ""))
        assertFalse(PushDeliveryPolicy.shouldDeliver(true, "CHAT_MESSAGE", "support_chats"))
    }

    @Test
    fun offlineAllowsOnlyPrivateChat() {
        assertTrue(PushDeliveryPolicy.shouldDeliver(true, "CHAT_MESSAGE", "private_messages"))
    }

    @Test
    fun onlineAllowsAllPushTypes() {
        assertTrue(PushDeliveryPolicy.shouldDeliver(false, "SYNC_ORDER", ""))
        assertTrue(PushDeliveryPolicy.shouldDeliver(false, "WALLET_EVENT", ""))
    }
}
