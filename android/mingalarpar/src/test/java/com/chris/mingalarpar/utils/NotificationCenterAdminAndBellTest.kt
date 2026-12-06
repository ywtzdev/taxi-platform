package com.chris.mingalarpar.utils

import com.taxi.core.core.notification.NotificationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class NotificationCenterAdminAndBellTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }


    @Test
    fun parseAdminChatRequestParsesForStaffAndRejectsNonStaff() {
        val raw = "ADMIN_CHAT_REQ|ord-123|MP-045|D009|Ko Kyaw|Driver"

        for (role in listOf("Admin", "SuperAdmin", "Super Admin", "Monitor")) {
            val item = AppNotificationCenter.parseAdminChatRequest(
                id = "noti-1",
                text = raw,
                timestamp = 1_700_000_000_000L,
                role = role
            )
            assertNotNull("Expected parsed item for role=$role", item)
            assertEquals("🔔 Admin ချိတ်ဆက်မှု (MP-045)", item!!.title)
            assertEquals(
                "Ko Kyaw (Driver) မှ Private Chat (MP-045) ထဲသို့ ဝင်ရောက်ဖြေရှင်းပေးရန် တောင်းဆိုထားပါသည်",
                item.body
            )
            assertEquals("PRIVATE_CHAT_SCREEN_WITH_ID/ord-123", item.route)
            assertEquals("admin_chat_req:ord-123", item.groupKey)
            assertEquals("admin_connect_request", item.chatMessageType)
            assertEquals("appwrite", item.source)
        }

        assertNull(AppNotificationCenter.parseAdminChatRequest("noti-2", raw, 100L, "Driver"))
        assertNull(AppNotificationCenter.parseAdminChatRequest("noti-3", raw, 100L, "Customer"))
        assertNull(AppNotificationCenter.parseAdminChatRequest("noti-4", "ADMIN_CHAT_REQ|bad", 100L, "Admin"))
    }

    @Test
    fun localPushRouteSendsStaffSupportChatToAdminSupportChatScreen() {
        val adminIdentity = NotificationIdentity(userId = "A01", phone = "09999", role = "Admin")
        val superAdminIdentity = NotificationIdentity(userId = "SA01", phone = "09998", role = "Super Admin")
        val monitorIdentity = NotificationIdentity(userId = "M01", phone = "09997", role = "Monitor")
        val driverIdentity = NotificationIdentity(userId = "D01", phone = "09111", role = "Driver")
        val customerIdentity = NotificationIdentity(userId = "C01", phone = "09222", role = "Customer")

        assertEquals(
            "ADMIN_SUPPORT_CHAT_SCREEN/09111",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "support_chats",
                chatChannelId = "09111",
                chatMessageType = "text",
                orderId = "",
                creatorPhone = "",
                identity = adminIdentity
            )
        )
        assertEquals(
            "ADMIN_SUPPORT_CHAT_SCREEN/09111",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "support_chats",
                chatChannelId = "09111",
                chatMessageType = "chat_bell",
                orderId = "",
                creatorPhone = "",
                identity = superAdminIdentity
            )
        )
        assertEquals(
            "ADMIN_SUPPORT_CHAT_SCREEN/09111",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "support_chats",
                chatChannelId = "09111",
                chatMessageType = "text",
                orderId = "",
                creatorPhone = "",
                identity = monitorIdentity
            )
        )
        assertEquals(
            "CHAT_SCREEN",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "support_chats",
                chatChannelId = "09111",
                chatMessageType = "text",
                orderId = "",
                creatorPhone = "",
                identity = driverIdentity
            )
        )
        assertEquals(
            "CHAT_SCREEN",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "support_chats",
                chatChannelId = "09222",
                chatMessageType = "text",
                orderId = "",
                creatorPhone = "",
                identity = customerIdentity
            )
        )
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord-99",
            AppNotificationCenter.resolveLocalPushRoute(
                action = "CHAT_MESSAGE",
                chatCategory = "private_messages",
                chatChannelId = "ord-99",
                chatMessageType = "admin_connect_request",
                orderId = "ord-99",
                creatorPhone = "",
                identity = adminIdentity
            )
        )
    }

    @Test
    fun hiddenLifecyclePushIsFilteredBeforeUnreadBadgeCountAndAdminReqDeduplicates() {
        val hiddenLifecycle = AppNotificationItem(
            id = "push_hidden_1",
            title = "ကားရောက်ရှိစောင့်ဆိုင်းနေသည်",
            body = "ယာဉ်မောင်း ရောက်ရှိစောင့်ဆိုင်းနေပါသည်။",
            timestamp = 3_000L,
            source = "fcm"
        )
        val remoteAdminReq = AppNotificationCenter.parseAdminChatRequest(
            id = "remote_1",
            text = "ADMIN_CHAT_REQ|ord-7|MP-007|D07|Mg Mg|Driver",
            timestamp = 2_000L,
            role = "Admin"
        )!!
        val fcmAdminReq = AppNotificationItem(
            id = "push_admin_req_7",
            title = "Admin ချိတ်ဆက်မှု",
            body = "Mg Mg requested admin",
            timestamp = 2_500L,
            route = "PRIVATE_CHAT_SCREEN_WITH_ID/ord-7",
            orderId = "ord-7",
            groupKey = "admin_chat_req:ord-7",
            source = "fcm",
            chatCategory = "private_messages",
            chatChannelId = "ord-7",
            chatMessageType = "admin_connect_request"
        )

        assertTrue(AppNotificationCenter.isHiddenLifecyclePush(hiddenLifecycle))
        assertFalse(AppNotificationCenter.isHiddenLifecyclePush(remoteAdminReq))

        val published = AppNotificationCenter.computePublishedNotifications(
            rawItems = listOf(hiddenLifecycle, remoteAdminReq, fcmAdminReq),
            isReadLookup = { false }
        )
        assertEquals(1, published.size)
        assertEquals("admin_chat_req:ord-7", published.single().groupKey)
        assertEquals(1, published.count { !it.isRead })
    }
}
