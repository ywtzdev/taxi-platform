package com.christayza.pickuptaxi.feature.chat

import com.taxi.core.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class SupportUnreadScopeTest {
    private fun reply(id: String, sender: String = "staff-2", role: String = "Admin") =
        ChatMessage(id = id, senderId = sender, senderPhone = "staff-phone", senderRole = role)
    @Test fun staffInboxOfOtherDriversDoesNotLeakIntoDriverBadge() {
        val foreign = (1..100).map { reply("foreign-$it", "driver-other", "Driver") }
        assertEquals(0, SupportUnreadScope.driverCount(mapOf("other-phone" to foreign), "my-phone", "staff-1") { false })
    }
    @Test fun ownIncomingRepliesCountEvenWhenAccountIsStaff() {
        val threads = mapOf("my-phone" to listOf(reply("1"), reply("2", role = "Monitor")), "other-phone" to listOf(reply("3")))
        assertEquals(2, SupportUnreadScope.driverCount(threads, "my-phone", "staff-1") { false })
    }
    @Test fun ownSentAndReadMessagesAreExcluded() {
        val rows = listOf(reply("mine", sender = "staff-1"), reply("read"), reply("unread"))
        assertEquals(1, SupportUnreadScope.driverCount(mapOf("my-phone" to rows), "my-phone", "staff-1") { it.id == "read" })
    }
    @Test fun driverMessagesFromAnotherThreadAndChatBellsDoNotCount() {
        val bell = reply("bell").copy(type = "chat_bell")
        val mine = ChatMessage(id = "sent", senderId = "driver-1", senderPhone = "my-phone", senderRole = "Driver")
        assertEquals(0, SupportUnreadScope.driverCount(mapOf("my-phone" to listOf(bell, mine)), "my-phone", "driver-1") { false })
    }
    @Test fun switchingAccountSelectsOnlyNewExactPhoneChannel() {
        val rows = mapOf("a" to listOf(reply("a-1")), "b" to listOf(reply("b-1"), reply("b-2")))
        assertEquals(1, SupportUnreadScope.driverCount(rows, "a", "id-a") { false })
        assertEquals(2, SupportUnreadScope.driverCount(rows, "b", "id-b") { false })
        assertEquals(0, SupportUnreadScope.driverCount(rows, "", "") { false })
    }
}
