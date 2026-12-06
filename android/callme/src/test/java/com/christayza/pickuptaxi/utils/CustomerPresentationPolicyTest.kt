package com.christayza.pickuptaxi.utils

import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.utils.CustomerContactPolicy
import com.taxi.core.utils.CustomerNotificationScope

class CustomerPresentationPolicyTest {
    @Test fun dialerUsesOnlyTheAssignedPhone() {
        assertEquals("+959123456789", CustomerContactPolicy.dialPhone("+95 (9) 123-456-789"))
        assertEquals("09123456789", CustomerContactPolicy.dialPhone("09123456789"))
        listOf("", "CID-001", "tel:09123456789", "09;12345", "++959123456", "1234", "1234567890123456")
            .forEach { assertNull(CustomerContactPolicy.dialPhone(it)) }
    }
    @Test fun globalAndOtherCustomersRemoteEventsAreHidden() {
        assertFalse(CustomerNotificationScope.remoteRelevant("Register", "global", "0911", "CID-001"))
        assertFalse(CustomerNotificationScope.remoteRelevant("ACCEPT_NOTI_V4|CS-M001|0010|0922|ride1|0933", "global", "0911", "CID-001"))
        assertTrue(CustomerNotificationScope.remoteRelevant("ACCEPT_NOTI_V4|CS-M001|0010|0922|ride1|0911", "global", "0911", "CID-001"))
        assertTrue(CustomerNotificationScope.remoteRelevant("FREEZE_NOTI|CS-M001|0911", "global", "0911", "CID-001"))
        assertTrue(CustomerNotificationScope.remoteRelevant("Wallet update", "CID-001", "0911", "CID-001"))
        assertFalse(CustomerNotificationScope.remoteRelevant("Notice", "", "", ""))
    }
    @Test fun customerScopeRequiresOwnOrderAndAccount() {
        val events = listOf("ORDER_ACCEPTED", "ORDER_CANCELLED", "DRIVER_ARRIVED", "TRIP_STARTED", "TRIP_COMPLETED")
        repeat(100) { index ->
            val phone = "09${10000000 + index}"
            events.forEach { action ->
                assertTrue(CustomerNotificationScope.localRelevant(action, "", phone, phone, phone, ""))
                assertFalse(CustomerNotificationScope.localRelevant(action, "", phone, "other", phone, ""))
                assertFalse(CustomerNotificationScope.localRelevant(action, "", "other", phone, phone, ""))
            }
        }
    }
    @Test fun onlyPersonalChatAndWalletRemain() {
        assertTrue(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "private_messages", "0911", "", "0911", "order-chat"))
        assertTrue(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "support_chats", "0911", "", "0911", "support"))
        assertFalse(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "admin_group_chat", "0911", "", "0911", "global"))
        assertFalse(CustomerNotificationScope.localRelevant("CHAT_MESSAGE", "private_messages", "0911", "", "0911", ""))
        assertTrue(CustomerNotificationScope.localRelevant("WALLET_EVENT", "", "0911", "", "0911", ""))
        assertFalse(CustomerNotificationScope.localRelevant("NEW_ORDER", "", "0911", "0911", "0911", ""))
        assertFalse(CustomerNotificationScope.localRelevant("TEST_ORDER_ACCEPTED", "", "0911", "0911", "0911", ""))
        assertTrue(CustomerNotificationScope.localRelevant("ORDER_CANCELLED", "", "0911", "", "0911", "", true))
        assertTrue(CustomerNotificationScope.localRelevant("ORDER_FROZEN", "", "0911", "", "0911", "", true))
        assertFalse(CustomerNotificationScope.localRelevant("ORDER_CANCELLED", "", "0911", "", "0911", "", false))
        assertFalse(CustomerNotificationScope.localRelevant("ORDER_CANCELLED", "", "0911", "other", "0911", "", true))
    }
}
