package com.christayza.pickuptaxi.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNotificationCenterEscalationAndFilterTest {

    @Test
    fun parseAdminChatRequestParsesValidPayloadForStaffRoles() {
        val raw = "ADMIN_CHAT_REQ|order 123/abc|App-M045|1008|Mg Mg|Driver"
        for (role in listOf("Admin", "SuperAdmin", "Super Admin", "super_admin", "Monitor")) {
            val item = AppNotificationCenter.parseAdminChatRequest(
                id = "noti-1",
                text = raw,
                timestamp = 123_456L,
                role = role
            )
            assertNotNull("Staff role $role should receive ADMIN_CHAT_REQ", item)
            item!!
            assertEquals("noti-1", item.id)
            assertEquals("order 123/abc", item.orderId)
            assertEquals("admin_chat_req:order 123/abc", item.groupKey)
            assertEquals("appwrite", item.source)
            assertEquals("admin_connect_request", item.chatMessageType)
            assertEquals("PRIVATE_CHAT_SCREEN_WITH_ID/order%20123%2Fabc", item.route)
            assertTrue(item.title.contains("App-M045"))
            assertTrue(item.body.contains("Mg Mg"))
            assertTrue(item.body.contains("Driver"))
            assertTrue(item.body.contains("App-M045"))
        }
    }

    @Test
    fun parseAdminChatRequestEnforcesStaffOnlyVisibility() {
        val raw = "ADMIN_CHAT_REQ|order-42|App-M042|1008|Mg Mg|Driver"
        for (role in listOf("Driver", "Customer", "Moderator", "", "   ")) {
            assertNull(
                "Non-escalation role '$role' must not receive ADMIN_CHAT_REQ",
                AppNotificationCenter.parseAdminChatRequest("noti-1", raw, 100L, role)
            )
        }
    }

    @Test
    fun parseAdminChatRequestRejectsMalformedPayloads() {
        assertNull(AppNotificationCenter.parseAdminChatRequest("id", "OTHER|1|2|3|4|5", 1L, "Admin"))
        assertNull(AppNotificationCenter.parseAdminChatRequest("id", "ADMIN_CHAT_REQ|only|three", 1L, "Admin"))
        assertNull(AppNotificationCenter.parseAdminChatRequest("id", "ADMIN_CHAT_REQ|   |App-M001|1|A|Driver", 1L, "Admin"))
    }

    @Test
    fun hiddenLifecyclePushesAreFilteredConsistentlyBeforePublishingAndUnreadCounting() {
        val hiddenArrived1 = AppNotificationItem(
            id = "fcm-1",
            title = "ကားရောက်ပါပြီ",
            body = "ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်းနေပါသည်။",
            timestamp = 100L,
            source = "fcm",
            customerRelevant = true
        )
        val hiddenArrived2 = AppNotificationItem(
            id = "fcm-2",
            title = "ကားရောက်ပါပြီ",
            body = "ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်းနေပါသည်။",
            timestamp = 101L,
            source = "fcm",
            customerRelevant = true
        )
        val hiddenDeparted = AppNotificationItem(
            id = "fcm-3",
            title = "ခရီးစဉ်",
            body = "စတင်ထွက်ခွာပါပြီ",
            timestamp = 102L,
            source = "fcm",
            customerRelevant = true
        )
        val hiddenCompleted = AppNotificationItem(
            id = "fcm-4",
            title = "ခရီးစဉ်ပြီးဆုံး",
            body = "ကျေးဇူးတင်ပါသည်",
            timestamp = 103L,
            source = "fcm",
            customerRelevant = true
        )
        val hiddenCustomerConnected = AppNotificationItem(
            id = "fcm-5",
            title = "Order",
            body = "Customer နှင့် ချိတ်ဆက်ပြီးပါပြီ",
            timestamp = 104L,
            source = "fcm",
            customerRelevant = true
        )
        val visibleAppwrite = AppNotificationItem(
            id = "aw-1",
            title = "ခရီးစဉ်ပြီးဆုံး",
            body = "Server persisted notice",
            timestamp = 105L,
            source = "appwrite",
            customerRelevant = true
        )
        val visibleEscalation = AppNotificationCenter.parseAdminChatRequest(
            id = "esc-1",
            text = "ADMIN_CHAT_REQ|ord-9|App-M009|1001|Aung|Driver",
            timestamp = 106L,
            role = "Admin"
        )!!
        val visibleChat = AppNotificationItem(
            id = "fcm-chat",
            title = "စာအသစ်",
            body = "Hello driver",
            timestamp = 107L,
            source = "fcm",
            customerRelevant = true
        )

        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenArrived1))
        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenArrived2))
        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenDeparted))
        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenCompleted))
        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenCustomerConnected))
        assertFalse(AppNotificationCenter.isHiddenLifecyclePush(visibleAppwrite))
        assertFalse(AppNotificationCenter.isHiddenLifecyclePush(visibleEscalation))
        assertFalse(AppNotificationCenter.isHiddenLifecyclePush(visibleChat))

        val raw = listOf(
            hiddenArrived1,
            hiddenArrived2,
            hiddenDeparted,
            hiddenCompleted,
            hiddenCustomerConnected,
            visibleAppwrite,
            visibleEscalation,
            visibleChat
        )

        val staffPublished = AppNotificationCenter.computePublishedNotifications(
            rawItems = raw,
            isCustomer = false,
            isReadLookup = { false }
        )
        assertEquals(listOf("fcm-chat", "esc-1", "aw-1"), staffPublished.map { it.id })
        assertEquals(3, staffPublished.count { !it.isRead })

        val customerPublished = AppNotificationCenter.computePublishedNotifications(
            rawItems = raw,
            isCustomer = true,
            isReadLookup = { false }
        )
        assertEquals(listOf("fcm-chat", "aw-1"), customerPublished.map { it.id })
        assertEquals(2, customerPublished.count { !it.isRead })
    }

    @Test
    fun isChatBellItemRecognizesExplicitAndLegacyBellPush() {
        val explicitBell = AppNotificationItem(
            id = "b1",
            title = "Bell",
            body = "Ping",
            timestamp = 1L,
            source = "fcm",
            chatCategory = "private_messages",
            chatChannelId = "ord-1",
            chatMessageType = "chat_bell"
        )
        val legacyBell = AppNotificationItem(
            id = "b2",
            title = "Call Me",
            body = "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
            timestamp = 2L,
            source = "fcm",
            chatCategory = "support_chats",
            chatChannelId = "0912345678",
            chatMessageType = ""
        )
        val regularChat = AppNotificationItem(
            id = "c1",
            title = "Chat",
            body = "Hello",
            timestamp = 3L,
            source = "fcm",
            chatCategory = "private_messages",
            chatChannelId = "ord-1",
            chatMessageType = "text"
        )
        assertTrue(AppNotificationCenter.isChatBellItem(explicitBell))
        assertTrue(AppNotificationCenter.isChatBellItem(legacyBell))
        assertFalse(AppNotificationCenter.isChatBellItem(regularChat))
    }
}
