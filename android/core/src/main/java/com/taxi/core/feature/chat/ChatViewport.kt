package com.taxi.core.feature.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import com.taxi.core.models.ChatMessage
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

/** One chronological list per channel/session. Loaded rows outside its pixels stay unread. */
@Composable
fun ObserveChatViewport(category: String, channel: String, messages: List<ChatMessage>, staff: Boolean,
                        listState: LazyListState, ready: Boolean, epoch: String, markRead: Boolean = true) {
    var positioned by remember(category, channel, epoch) { mutableStateOf(false) }
    var pinned by remember(category, channel, epoch) { mutableStateOf(true) }
    var knownCount by remember(category, channel, epoch) { mutableStateOf(0) }
    val keys = messages.map { ChatTimelinePolicy.key(it) }
    // Sample the old count, so appending rows cannot turn a previously pinned reader into an older reader.
    LaunchedEffect(listState, category, channel, epoch) {
        snapshotFlow {
            val info = listState.layoutInfo
            Triple(info.totalItemsCount, listState.canScrollForward, listState.isScrollInProgress)
        }.collect { (count, canForward, _) ->
            if (positioned && count == knownCount) pinned = !canForward
        }
    }
    LaunchedEffect(category, channel, epoch, keys, ready) {
        if (!ready || messages.isEmpty()) return@LaunchedEffect
        val follow = ChatTimelinePolicy.shouldFollow(positioned, pinned)
        // Wait for the list to represent these exact rows, including a same-size replacement.
        snapshotFlow { listState.layoutInfo }.first { info ->
            info.totalItemsCount == messages.size && info.visibleItemsInfo.any { it.key in keys }
        }
        if (follow) {
            listState.scrollToItem(messages.lastIndex)
            // A tall final image/text bubble needs its bottom aligned too.
            snapshotFlow { listState.layoutInfo }.first { info ->
                info.visibleItemsInfo.any { it.key == keys.last() }
            }.let { info ->
                val last = info.visibleItemsInfo.first { it.key == keys.last() }
                val remaining = last.offset.toLong() + last.size - info.viewportEndOffset
                if (remaining > 0) listState.scrollBy(remaining.toFloat())
            }
        }
        knownCount = messages.size
        pinned = !listState.canScrollForward
        positioned = true
    }
    val visibleMessages by remember(messages, listState, positioned, ready) {
        derivedStateOf {
            if (!positioned || !ready) emptyList() else {
                val info = listState.layoutInfo
                val visibleKeys = info.visibleItemsInfo.filter {
                    ChatTimelinePolicy.intersects(it.offset, it.size, info.viewportStartOffset, info.viewportEndOffset)
                }.map { it.key }.toSet()
                messages.filter { ChatTimelinePolicy.key(it) in visibleKeys }
            }
        }
    }
    if (markRead) ObserveChatRead(category, channel, visibleMessages, staff, expectedEpoch = epoch)
}
