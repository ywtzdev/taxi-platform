package com.christayza.pickuptaxi.feature.chat

import com.taxi.core.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import com.christayza.pickuptaxi.brand.CallMeCorePorts
import com.taxi.core.brand.Brand
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatReadState
import org.junit.Before

class ChatBellAndReadPolicyTest {
    @Before
    fun installBrandAndPorts() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
        Brand.installPorts(CallMeCorePorts)
    }

    @Test
    fun chatReadPolicyIgnoresChatBellAcrossAllCategories() {
        val bell = ChatMessage(
            id = "bell-1",
            documentId = "doc-bell-1",
            senderId = "other-user",
            senderPhone = "0911111111",
            senderRole = "Driver",
            text = "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
            type = "chat_bell",
            timestamp = 1_000L
        )
        val bellUpper = bell.copy(id = "bell-2", type = "  CHAT_BELL  ")

        for (category in listOf("private_messages", "support_chats", "group_chat", "admin_group_chat")) {
            assertFalse(
                "chat_bell must not count as incoming for $category (staff=false)",
                ChatReadPolicy.incoming(bell, category, "chan-1", "me-id", "0999999999", staff = false)
            )
            assertFalse(
                "chat_bell must not count as incoming for $category (staff=true)",
                ChatReadPolicy.incoming(bell, category, "chan-1", "me-id", "0999999999", staff = true)
            )
            assertFalse(
                "uppercase chat_bell must not count as incoming for $category",
                ChatReadPolicy.incoming(bellUpper, category, "chan-1", "me-id", "0999999999", staff = true)
            )
        }
    }

    @Test
    fun chatReadPolicyStillCountsRealIncomingMessages() {
        val normal = ChatMessage(
            id = "msg-1",
            documentId = "doc-msg-1",
            senderId = "driver-2",
            senderPhone = "0911111111",
            senderRole = "Driver",
            text = "Hello",
            type = "text",
            timestamp = 1_000L
        )
        assertTrue(ChatReadPolicy.incoming(normal, "private_messages", "order-1", "me-id", "0999999999", staff = false))
        assertTrue(ChatReadPolicy.incoming(normal, "support_chats", "0911111111", "staff-1", "0988888888", staff = true))
    }

    @Test
    fun chatReadStateCountSupportUnreadIgnoresChatBell() {
        val bell = ChatMessage(
            id = "bell-1",
            documentId = "doc-bell-1",
            senderId = "driver-1",
            senderPhone = "0912345678",
            senderRole = "Driver",
            text = "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
            type = "chat_bell",
            isRead = false,
            timestamp = 1_000L
        )
        val bellMixedCase = bell.copy(id = "bell-2", documentId = "doc-bell-2", type = " Chat_Bell ")
        val unreadDriverMsg = ChatMessage(
            id = "msg-1",
            documentId = "doc-msg-1",
            senderId = "driver-1",
            senderPhone = "0912345678",
            senderRole = "Driver",
            text = "Need help",
            type = "text",
            isRead = false,
            timestamp = 2_000L
        )
        val readDriverMsg = unreadDriverMsg.copy(id = "msg-2", documentId = "doc-msg-2", isRead = true)
        val staffReply = ChatMessage(
            id = "msg-3",
            documentId = "doc-msg-3",
            senderId = "admin-1",
            senderPhone = "0900000000",
            senderRole = "Admin",
            text = "Helping now",
            type = "text",
            isRead = false,
            timestamp = 3_000L
        )

        assertEquals(
            0,
            ChatReadState.countSupportUnread("0900000000", "0912345678", listOf(bell, bellMixedCase, readDriverMsg, staffReply))
        )
        assertEquals(
            1,
            ChatReadState.countSupportUnread("0900000000", "0912345678", listOf(bell, bellMixedCase, unreadDriverMsg, readDriverMsg, staffReply))
        )
    }
}
