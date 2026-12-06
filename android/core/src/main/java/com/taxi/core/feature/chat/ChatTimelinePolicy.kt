package com.taxi.core.feature.chat

import com.taxi.core.models.ChatMessage

/** Pure rules shared by the timeline renderer, viewport observer and regression tests. */
object ChatTimelinePolicy {
    fun key(message: ChatMessage): String = message.documentId.ifBlank { message.id }
    fun chronological(messages: List<ChatMessage>): List<ChatMessage> =
        messages.sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { key(it) })
    fun intersects(offset: Int, size: Int, start: Int, end: Int): Boolean =
        size > 0 && end > start && offset.toLong() + size > start && offset < end
    fun shouldFollow(positioned: Boolean, pinned: Boolean): Boolean = !positioned || pinned
    fun receiptIds(message: ChatMessage): Set<String> = setOf(key(message)).filter { it.isNotBlank() }.toSet()
}
