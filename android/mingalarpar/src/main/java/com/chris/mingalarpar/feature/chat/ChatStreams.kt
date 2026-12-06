package com.chris.mingalarpar.feature.chat

import com.taxi.core.models.ChatMessage
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.taxi.core.utils.AppVisibilityPolicy
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.taxi.core.feature.chat.ChatTimelinePolicy
import com.taxi.core.feature.chat.ChatReadState

/** Pagination has no 24-hour/100/2000-row truncation. Large media is loaded only inside one chat. */
data class ChatWireRow(val id: String, val data: Map<String, Any>, val updatedAt: String)
data class ChatRow(val channel: String, val message: ChatMessage)
data class ChatStreamState(val rows: List<ChatRow> = emptyList(), val loading: Boolean = true, val error: String? = null, val sessionEpoch: String = "")

object ChatPages {
    suspend fun read(collection: String, queries: List<String>, fields: List<String> = emptyList(), pageTimeoutMillis: Long = 0L): List<ChatWireRow> {
        val stamp = SessionEventGate.snapshot() ?: error("Session closed")
        val rows = linkedMapOf<String, ChatWireRow>()
        var cursor: String? = null
        val cursors = mutableSetOf<String>()
        do {
            currentCoroutineContext().ensureActive()
            SessionEventGate.requireCurrent(stamp.epoch)
            val q = queries + Query.limit(200) +
                (if (fields.isEmpty()) emptyList() else listOf(Query.select(fields))) +
                listOfNotNull(cursor?.let { Query.cursorAfter(it) })
            val response = if (pageTimeoutMillis > 0L) {
                try {
                    kotlinx.coroutines.withTimeout(pageTimeoutMillis) {
                        AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, collection, q)
                    }
                } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    throw java.io.IOException("Chat page request timeout", timeout)
                }
            } else AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, collection, q)
            SessionEventGate.requireCurrent(stamp.epoch)
            response.documents.forEach { doc -> rows[doc.id] = ChatWireRow(doc.id, doc.data, doc.updatedAt.orEmpty()) }
            if (response.documents.size < 200) break
            cursor = response.documents.last().id
            check(cursors.add(cursor)) { "Repeated pagination cursor; refresh required" }
        } while (true)
        return rows.values.toList()
    }
}

object ChatStreams {
    private val metadata = listOf("customId", "channelId", "senderId", "senderName", "senderPhone",
        "senderRole", "timestamp", "type", "isRead")
    fun message(data: Map<String, Any>, id: String): ChatMessage = ChatMessage(
        id = (data["customId"] as? String).orEmpty().ifBlank { id }, documentId = id,
        senderId = (data["senderId"] as? String).orEmpty(),
        senderName = AppVisibilityPolicy.publicSenderName((data["senderName"] as? String).orEmpty(), (data["senderRole"] as? String).orEmpty()),
        senderPhone = AppVisibilityPolicy.publicSenderPhone((data["senderPhone"] as? String).orEmpty(), (data["senderRole"] as? String).orEmpty()),
        senderRole = AppVisibilityPolicy.publicSenderRole((data["senderRole"] as? String).orEmpty()),
        text = (data["text"] as? String).orEmpty(), message = (data["message"] as? String).orEmpty(),
        imageBase64 = (data["imageBase64"] as? String).orEmpty(), audioBase64 = (data["audioBase64"] as? String).orEmpty(),
        timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
        type = (data["type"] as? String).orEmpty().ifBlank { "text" }, isRead = data["isRead"] == true)

    // Support uses one durable, shared cache per account/query. Other chat categories are unchanged.
    fun watch(category: String, onlyChannel: String? = null, details: Boolean = false,
              onNewMessage: ((String, String, ChatMessage) -> Unit)? = null): Flow<ChatStreamState> =
        if (category == "support_chats") SupportCachedChats.watch(onlyChannel, details, onNewMessage)
        else legacyWatch(category, onlyChannel, details, onNewMessage)

    private fun legacyWatch(category: String, onlyChannel: String?, details: Boolean,
              onNewMessage: ((String, String, ChatMessage) -> Unit)?): Flow<ChatStreamState> = callbackFlow {
        val stamp = SessionEventGate.snapshot()
        if (stamp == null) { trySend(ChatStreamState(loading = false, error = "Session မရသေးပါ။")); close(); return@callbackFlow }
        if (category == "private_messages" && details && onlyChannel.isNullOrBlank()) {
            trySend(ChatStreamState(loading = false, error = "Order chat ID မရသေးပါ။", sessionEpoch = stamp.epoch))
            close(); return@callbackFlow
        }
        val lock = Any()
        val mutex = Mutex()
        val documents = linkedMapOf<String, ChatWireRow>()
        val journal = linkedMapOf<String, ChatWireRow?>()
        var loading = true
        var error: String? = null
        var snapshotRunning = false
        var updatedCursor: String? = null
        var subscription: AppRealtimeHub.Subscription? = null
        var lastFull = 0L
        fun valid() = SessionEventGate.isCurrent(stamp.epoch) && AppSyncCoordinator.isForeground.value
        fun emitState() {
            if (!SessionEventGate.isCurrent(stamp.epoch)) return
            val rows = synchronized(lock) { documents.values.map { row ->
                ChatRow((row.data["channelId"] as? String).orEmpty(), message(row.data, row.id))
            }.sortedWith(compareBy<ChatRow> { it.message.timestamp }.thenBy { ChatTimelinePolicy.key(it.message) }) }
            if (category == "support_chats") rows.groupBy { it.channel }.forEach { (channel, values) ->
                runCatching { ChatReadState.observeShared(stamp.phone, channel, values.map { it.message }) }
                    .onFailure { android.util.Log.e("ChatStreams", "Read cache persistence failed", it) }
            }
            if (category == "private_messages" && details)
                ChatProbe.record("private_stream", onlyChannel, if (error != null) "ERROR" else if (loading) "LOADING" else "COMPLETE", rows.size)
            trySend(ChatStreamState(rows, loading, error, stamp.epoch))
        }
        fun stopRealtime() { synchronized(lock) { subscription?.close(); subscription = null } }
        fun attach() {
            if (!valid()) return
            synchronized(lock) {
                if (subscription != null) return
                subscription = AppRealtimeHub.subscribe("databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_CHATS}.documents") { event ->
                    if (!valid()) return@subscribe
                    @Suppress("UNCHECKED_CAST")
                    val payload = event.payload as? Map<String, Any> ?: return@subscribe
                    if (payload["chatCategory"] != category) return@subscribe
                    val channel = (payload["channelId"] as? String).orEmpty()
                    if (onlyChannel != null && channel != onlyChannel) return@subscribe
                    val id = (payload["\$id"] as? String).orEmpty()
                    if (id.isBlank()) return@subscribe
                    val deleted = event.events.any { it.endsWith(".delete") }
                    val row = if (deleted) null else ChatWireRow(id, payload, (payload["\$updatedAt"] as? String).orEmpty())
                    var created = false
                    synchronized(lock) {
                        if (snapshotRunning) journal[id] = row
                        val old = documents[id]
                        if (row == null) documents.remove(id)
                        else if (old == null || row.updatedAt >= old.updatedAt) {
                            created = old == null && event.events.any { it.endsWith(".create") }
                            documents[id] = row
                        }
                        Unit
                    }
                    emitState()
                    if (created && row != null) onNewMessage?.invoke(category, channel, message(payload, id))
                }
            }
        }
        suspend fun sync(full: Boolean) = mutex.withLock {
            if (!valid()) return@withLock
            synchronized(lock) { snapshotRunning = true; journal.clear() }
            try {
                val base = listOf(Query.equal("chatCategory", category)) +
                    listOfNotNull(onlyChannel?.let { Query.equal("channelId", it) })
                val cursor = updatedCursor
                val q = if (full || cursor == null) base + Query.orderAsc("\$id")
                    else base + Query.greaterThanEqual("\$updatedAt", cursor) + Query.orderAsc("\$updatedAt")
                val fetched = if (category == "private_messages" && details) {
                    ChatProbe.record("private_fetch", onlyChannel, "START", 0)
                    // Timeout each page, not the complete history; retain uncapped cursor pagination.
                    ChatPages.read(AppwriteClient.COL_CHATS, q, pageTimeoutMillis = 25_000L)
                } else ChatPages.read(AppwriteClient.COL_CHATS, q, if (details) emptyList() else metadata)
                if (!valid()) return@withLock
                synchronized(lock) {
                    if (full || updatedCursor == null) documents.clear()
                    fetched.forEach { row ->
                        val old = documents[row.id]
                        if (old == null || row.updatedAt >= old.updatedAt) documents[row.id] = row
                    }
                    // Events delivered during GET pagination win; deletion tombstones are retained here.
                    journal.forEach { (id, row) ->
                        if (row == null) documents.remove(id)
                        else if (documents[id]?.updatedAt.orEmpty() <= row.updatedAt) documents[id] = row
                    }
                    val newest = fetched.maxOfOrNull { it.updatedAt }
                    if (!newest.isNullOrBlank()) updatedCursor = maxOf(updatedCursor.orEmpty(), newest)
                }
                loading = false; error = null
                if (full) lastFull = System.currentTimeMillis()
                emitState()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                loading = false; error = ChatProbe.errorText(failure)
                ChatProbe.failure("chat_fetch", onlyChannel, failure)
                emitState()
            } finally { synchronized(lock) { snapshotRunning = false; journal.clear() } }
        }
        // Lifecycle cancellation and refresh requests
        // have separate owners. An order-only signal must not cancel a multi-page
        // bootstrap and restart it from page one. Relevant chat bursts become
        // one pending follow-up; a manual/full repair cannot be downgraded.
        val lifecycle = launch {
            combine(AppSyncCoordinator.isForeground, SessionEventGate.sessionEpoch)
                { foreground, epoch -> foreground to epoch }
                .distinctUntilChanged()
                .collectLatest { (foreground, epoch) ->
                    if (epoch != stamp.epoch) {
                        stopRealtime(); trySend(ChatStreamState(loading = false)); close()
                        return@collectLatest
                    }
                    if (category == "private_messages" && details)
                        ChatProbe.record("private_lifecycle", onlyChannel, if (foreground) "FOREGROUND" else "BACKGROUND", 0)
                    if (!foreground) { stopRealtime(); return@collectLatest }
                    try {
                        coroutineScope {
                            val gate = ChatSyncGate()
                            val signal = Channel<Unit>(Channel.CONFLATED)
                            fun requestSync(full: Boolean) {
                                if (!valid()) return
                                gate.request(full)
                                signal.trySend(Unit)
                            }
                            try { attach() }
                            catch (e: Exception) { android.util.Log.w("ChatStreams", "Realtime unavailable", e) }

                            // Register synchronously before bootstrapping. The current
                            // revision is covered by the initial full sync. Publisher
                            // revisions retain FCM/manual intent across conflation;
                            // each feed observes them independently.
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                var seenVersion: Long? = null
                                var seenFullVersion = 0L
                                AppSyncCoordinator.chatRefresh.collect { request ->
                                    val previousVersion = seenVersion
                                    val full = request.fullVersion > seenFullVersion
                                    seenVersion = request.version
                                    seenFullVersion = request.fullVersion
                                    if (previousVersion != null && request.version != previousVersion) {
                                        try { attach() } catch (_: Exception) { }
                                        requestSync(full)
                                    }
                                }
                            }
                            requestSync(full = true)
                            launch {
                                for (ignored in signal) {
                                    val mode = gate.take()
                                    if (mode != ChatSyncGate.NONE) {
                                        sync(mode == ChatSyncGate.FULL || lastFull == 0L)
                                    }
                                }
                            }
                            launch {
                                while (isActive) {
                                    delay(300_000L)
                                    if (valid()) {
                                        try { attach() } catch (_: Exception) { }
                                        requestSync(System.currentTimeMillis() - lastFull >= 600_000L)
                                    }
                                }
                            }
                            try { awaitCancellation() }
                            finally { gate.clear(); signal.close() }
                        }
                    } finally { stopRealtime() }
                }
        }
        awaitClose { lifecycle.cancel(); stopRealtime() }
    }.flowOn(Dispatchers.IO)
}
