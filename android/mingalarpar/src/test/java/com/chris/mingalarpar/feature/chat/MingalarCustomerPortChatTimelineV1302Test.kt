package com.chris.mingalarpar.feature.chat

import com.taxi.core.models.ChatMessage
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.feature.chat.ChatTimelinePolicy

class MingalarCustomerPortChatTimelineV1302Test {
    @Test fun timestampTiesUseServerDocumentIdEvenWhenCustomIdsDuplicate() {
        val a = ChatMessage(id = "same", documentId = "a", timestamp = 10L)
        val b = ChatMessage(id = "same", documentId = "b", timestamp = 10L)
        val old = ChatMessage(id = "late-arrival", documentId = "z", timestamp = 9L)
        assertEquals(listOf(old, a, b), ChatTimelinePolicy.chronological(listOf(b, old, a)))
        assertNotEquals(ChatTimelinePolicy.key(a), ChatTimelinePolicy.key(b))
    }
    @Test fun onlyPixelsInsideViewportCountAsViewed() {
        assertFalse(ChatTimelinePolicy.intersects(-100, 100, 0, 500))
        assertFalse(ChatTimelinePolicy.intersects(500, 50, 0, 500))
        assertFalse(ChatTimelinePolicy.intersects(30, 0, 0, 500))
        assertTrue(ChatTimelinePolicy.intersects(-10, 11, 0, 500))
        assertTrue(ChatTimelinePolicy.intersects(499, 100, 0, 500))
    }
    @Test fun newMessagesFollowOnlyPinnedReadersOrInitialEntry() {
        assertTrue(ChatTimelinePolicy.shouldFollow(positioned = false, pinned = false))
        assertTrue(ChatTimelinePolicy.shouldFollow(positioned = true, pinned = true))
        assertFalse(ChatTimelinePolicy.shouldFollow(positioned = true, pinned = false))
    }
    @Test fun receiptsDoNotMergeDuplicateCustomIdsAcrossServerDocuments() {
        val viewed = ChatMessage(id = "duplicate", documentId = "visible")
        val belowViewport = ChatMessage(id = "duplicate", documentId = "below")
        val receipt = ChatTimelinePolicy.receiptIds(viewed)
        assertEquals(setOf("visible"), receipt)
        assertTrue(ChatTimelinePolicy.receiptIds(belowViewport).intersect(receipt).isEmpty())
        assertTrue(ChatTimelinePolicy.receiptIds(ChatMessage(id = "", documentId = "")).isEmpty())
    }
}
