package com.christayza.pickuptaxi.feature.chat

import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import com.taxi.core.feature.chat.ChatReadState

/** Public facade keeps the existing screens, notification routing and read policy unchanged. */
object SupportCachedChats {
    private val metadata = listOf("customId", "chatCategory", "channelId", "senderId", "senderName", "senderPhone",
        "senderRole", "timestamp", "type", "isRead")
    private val details = metadata + listOf("text", "message", "imageBase64", "audioBase64")
    fun watch(channel: String?, fullDetails: Boolean,
              onNewMessage: ((String, String, ChatMessage) -> Unit)? = null): Flow<ChatStreamState> {
        val expected = SessionEventGate.snapshot()
        val spec = SupportFeedSpec(AppwriteClient.COL_CHATS, if (fullDetails) details else metadata,
            "support_chats", channel)
        return SupportCachedFeed.watch(spec, if (onNewMessage == null) null else { row ->
            onNewMessage("support_chats", (row.data["channelId"] as? String).orEmpty(), ChatStreams.message(row.data, row.id))
        }).map { cached ->
            if (expected != null && SessionEventGate.isCurrent(expected.epoch) && cached.sessionEpoch.isBlank())
                return@map ChatStreamState(loading = false, sessionEpoch = expected.epoch)
            if (expected == null || !SessionEventGate.isCurrent(expected.epoch) || cached.sessionEpoch != expected.epoch)
                return@map ChatStreamState(loading = false)
            val rows = cached.rows.map { row -> ChatRow((row.data["channelId"] as? String).orEmpty(), ChatStreams.message(row.data, row.id)) }
                .sortedWith(compareBy<ChatRow> { it.message.timestamp }.thenBy { it.message.documentId })
            expected.let { stamp ->
                rows.groupBy { it.channel }.forEach { (ch, values) ->
                    runCatching { ChatReadState.observeShared(stamp.phone, ch, values.map { it.message }) }
                        .onFailure { android.util.Log.w("SupportCache", "Shared read cache save failed") }
                }
            }
            if (SessionEventGate.isCurrent(expected.epoch)) ChatStreamState(rows, cached.loading, cached.error, expected.epoch)
            else ChatStreamState(loading = false)
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }
    /** Explicit repair is Support-only: no global Order/Trip/Settings refresh. */
    fun refresh() = SupportCachedFeed.requestRefresh()
}
