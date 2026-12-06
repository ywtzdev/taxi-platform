package com.chris.mingalarpar.feature.chat

import com.taxi.core.models.ChatMessage
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.screens.chat.isPrivateChatOrderParticipant
import com.chris.mingalarpar.ui.screens.chat.isPrivateChatStaffRole
import com.chris.mingalarpar.ui.screens.chat.isPrivateChatStaffSenderRole
import com.chris.mingalarpar.ui.screens.chat.privateChatSenderName
import com.chris.mingalarpar.ui.screens.chat.privateChatStaffBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import com.chris.mingalarpar.brand.MingalarparCorePorts
import org.junit.Before
import com.taxi.core.feature.chat.ChatReadState

class PrivateChatAdminAndBellPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
        Brand.installPorts(MingalarparCorePorts)
    }


    @Test
    fun chatBellMessagesAreNeverCountedAsIncomingOrSupportUnread() {
        val bellFromCustomer = ChatMessage(
            id = "bell-1",
            documentId = "doc-bell-1",
            senderId = "D100",
            senderPhone = "09111",
            senderRole = "Driver",
            text = "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ",
            type = "chat_bell",
            timestamp = 1_000L,
            isRead = false
        )
        val bellUppercase = bellFromCustomer.copy(id = "bell-2", documentId = "doc-bell-2", type = " CHAT_BELL ")
        val realMsg = bellFromCustomer.copy(id = "msg-1", documentId = "doc-msg-1", type = "text", text = "Hello")

        for (category in listOf("support_chats", "private_messages", "admin_group_chat", "group_chat")) {
            assertFalse(
                "chat_bell must not be incoming in $category (staff)",
                ChatReadPolicy.incoming(bellFromCustomer, category, "09111", "A01", "09999", staff = true)
            )
            assertFalse(
                "CHAT_BELL must not be incoming in $category (driver)",
                ChatReadPolicy.incoming(bellUppercase, category, "09111", "D200", "09222", staff = false)
            )
        }

        assertTrue(ChatReadPolicy.incoming(realMsg, "support_chats", "09111", "A01", "09999", staff = true))
        assertTrue(ChatReadPolicy.incoming(realMsg, "private_messages", "order-1", "D200", "09222", staff = false))

        val supportUnread = ChatReadState.countSupportUnread(
            phone = "09999",
            channel = "09111",
            messages = listOf(bellFromCustomer, bellUppercase, realMsg)
        )
        assertEquals(1, supportUnread)
    }

    @Test
    fun staffRolesBadgesAndSenderNamesMatchPrivateChatRules() {
        assertTrue(isPrivateChatStaffRole("Admin"))
        assertTrue(isPrivateChatStaffRole("SuperAdmin"))
        assertTrue(isPrivateChatStaffRole("Super Admin"))
        assertTrue(isPrivateChatStaffRole("Monitor"))
        assertFalse(isPrivateChatStaffRole("Driver"))
        assertFalse(isPrivateChatStaffRole("Customer"))

        assertTrue(isPrivateChatStaffSenderRole("Staff"))
        assertTrue(isPrivateChatStaffSenderRole("Super Admin"))
        assertEquals("👁️ Monitor • ID: M01", privateChatStaffBadge("Monitor", "M01"))
        assertEquals("🛡️ Admin • ID: A02", privateChatStaffBadge("Admin", "A02"))
        assertEquals("🛡️ Staff • ID: SA1", privateChatStaffBadge("Super Admin", "SA1"))

        assertEquals("Monitor", privateChatSenderName("Monitor", "M01", null))
        assertEquals("Staff", privateChatSenderName("Super Admin", "SA1", null))
        assertEquals("Admin", privateChatSenderName("Admin", "A02", null))
    }

    @Test
    fun orderParticipantCheckHandlesTenantPrefixedTransferIdentities() {
        val transferredOrder = RideOrder(
            id = "ord-t1",
            creatorId = "callme:0084",
            createdBy = "callme:09111111",
            acceptedById = "mingalarpar:0099",
            acceptedBy = "mingalarpar:09222222",
            transferCreatorPhone = "09111111",
            transferDriverPhone = "09222222"
        )
        assertTrue(isPrivateChatOrderParticipant(transferredOrder, "0084", "09111111"))
        assertTrue(isPrivateChatOrderParticipant(transferredOrder, "0099", "09222222"))
        assertFalse(isPrivateChatOrderParticipant(transferredOrder, "A01", "09888888"))
    }
}
