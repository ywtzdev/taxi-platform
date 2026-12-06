package com.chris.mingalarpar.feature.chat

import android.content.Context
import android.util.Log
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.Query
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import com.taxi.core.feature.chat.ChatReadPolicy

internal data class SupportFeedSpec(val collection: String, val fields: List<String>,
    val category: String? = null, val channel: String? = null) {
    val tag: String get() = "$collection\n${category.orEmpty()}\n${channel.orEmpty()}\n${fields.joinToString(",")}"
    fun filters(): List<String> = listOfNotNull(category?.let { Query.equal("chatCategory", it) }, channel?.let { Query.equal("channelId", it) })
    fun matches(data: Map<String, Any>): Boolean = (category == null || data["chatCategory"] == category) &&
        (channel == null || data["channelId"] == channel)
    fun project(id: String, data: Map<String, Any>, updated: String): ChatWireRow = ChatWireRow(id,
        data.filter { (k, v) -> k in fields && (v is String || v is Number || v is Boolean) }, updated)
}

/** Shared per account + query scope, not per screen. No successful-sync polling or full re-download timers. */
internal object SupportCachedFeed {
    private val lock = Any()
    private val entries = java.util.LinkedHashMap<String, Entry>(16, .75f, true)
    private val monitorStarted = AtomicBoolean(false)
    private val monitor = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private fun role(): String = ChatReadPolicy.role(SessionEventGate.appContext()
        ?.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)?.getString("USER_ROLE", "").orEmpty())
    private fun owner(stamp: com.taxi.core.session.SessionStamp): String = "mingalarpar:${AppwriteClient.PROJECT_ID}:${AppwriteClient.DATABASE_ID}\n${stamp.phone}\n${stamp.userId}\n${role()}"

    fun watch(spec: SupportFeedSpec, onCreated: ((ChatWireRow) -> Unit)? = null): Flow<SupportCacheState> = callbackFlow {
        val stamp = SessionEventGate.snapshot()
        if (stamp == null) { trySend(SupportCacheState(loading = false)); close(); return@callbackFlow }
        val owner = owner(stamp)
        val needsStaff = spec.category == null || spec.channel == null || spec.channel != stamp.phone
        ChatProbe.record("support_gate", spec.channel, if (needsStaff && !ChatReadPolicy.isStaff(role())) "DENIED_LOCAL_ROLE" else "ALLOWED", 0)
        if (needsStaff && !ChatReadPolicy.isStaff(role())) {
            trySend(SupportCacheState(loading = false, error = "Support permission unavailable", sessionEpoch = stamp.epoch)); close(); return@callbackFlow
        }
        if (monitorStarted.compareAndSet(false, true)) monitor.launch {
            SessionEventGate.sessionEpoch.collect { epoch ->
                synchronized(lock) {
                    val stale = entries.filterValues { it.stamp.epoch != epoch }.keys.toList()
                    stale.forEach { entries.remove(it)?.close() }
                }
            }
        }
        val key = "${stamp.epoch}\n$owner\n${spec.tag}"
        val entry = synchronized(lock) {
            entries.getOrPut(key) { Entry(stamp, owner, spec) }.also { it.readers++; trim() }
        }
        val receiver = launch { entry.state.collect { value ->
            trySend(if (SessionEventGate.isCurrent(stamp.epoch) && SupportCachedFeed.owner(stamp) == owner) value else SupportCacheState(loading = false))
        } }
        val notifications = if (onCreated != null) launch { entry.creates.collect { row ->
            if (SessionEventGate.isCurrent(stamp.epoch) && SupportCachedFeed.owner(stamp) == owner) runCatching { onCreated(row) }
                .onFailure { Log.w("SupportCache", "New-message consumer failed") }
        } } else null
        awaitClose { receiver.cancel(); notifications?.cancel(); synchronized(lock) { entry.readers--; trim() } }
    }.flowOn(Dispatchers.IO)

    private fun trim() {
        while (entries.size > 16) {
            val idle = entries.entries.firstOrNull { it.value.readers == 0 } ?: break
            entries.remove(idle.key)?.close()
        }
    }
    fun requestRefresh() { synchronized(lock) { entries.values.forEach { it.request(reconcile = true) } } }

    private class Entry(val stamp: com.taxi.core.session.SessionStamp, private val owner: String, private val spec: SupportFeedSpec) {
        private val diskKey = "$owner\n${spec.tag}"
        // Entry construction happens upstream on Dispatchers.IO.
        // Hydrate the durable snapshot before the first StateFlow emission so reopening a cached
        // Support screen never flashes the first-load banner while disk data is already available.
        private val bootImage = runCatching { SupportDiskCache.read(diskKey) }.getOrElse { SupportCacheImage() }
        private var book = SupportCacheBook(bootImage, preserveRead = spec.category == "support_chats")
        var readers = 0
        val state = MutableStateFlow(SupportCacheState(
            rows = bootImage.rows,
            loading = !bootImage.complete && bootImage.rows.isEmpty(),
            complete = bootImage.complete,
            sessionEpoch = stamp.epoch
        ))
        val creates = MutableSharedFlow<ChatWireRow>(extraBufferCapacity = 64)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
        private val dataLock = Mutex()
        private val signal = Channel<Unit>(Channel.CONFLATED)
        private val reconcileWanted = AtomicBoolean(false)
        private val events = Channel<AppRealtimeHub.Event>(Channel.UNLIMITED)
        private var subscription: AppRealtimeHub.Subscription? = null
        private var failure: String? = null
        private var cacheFailure = false
        private var retry: Job? = null
        private var retryDelay = 3_000L
        private fun valid() = SessionEventGate.isCurrent(stamp.epoch) && SupportCachedFeed.owner(stamp) == owner
        private fun online() = valid() && AppSyncCoordinator.isForeground.value
        init { scope.launch { start() } }
        fun request(reconcile: Boolean = false) {
            if (reconcile) reconcileWanted.set(true)
            signal.trySend(Unit)
        }
        fun close() {
            state.value = SupportCacheState(loading = false)
            subscription?.close(); subscription = null
            scope.cancel(); signal.close(); events.close()
        }
        /** Called under dataLock, exclusively on IO. Nothing here runs in a UI/realtime callback. */
        private fun publish(save: Boolean) {
            if (!valid()) return
            if (save) {
                try { SupportDiskCache.write(diskKey, book.image()); cacheFailure = false }
                catch (_: Exception) { cacheFailure = true; Log.w("SupportCache", "Disk save failed; displaying memory snapshot") }
            }
            val image = book.image()
            ChatProbe.record("support_state", spec.channel, if (failure != null) "ERROR" else if (image.complete) "COMPLETE" else "LOADING", image.rows.size)
            state.value = SupportCacheState(image.rows, !image.complete && image.rows.isEmpty() && failure == null,
                failure ?: if (cacheFailure) "Local cache could not be saved" else null, image.complete, stamp.epoch)
        }
        private suspend fun start() = coroutineScope {
            // bootImage was already loaded before state became observable. A cold/incomplete cache
            // bootstraps once below; a complete cache is immediately usable without a screen-entry GET.
            launch {
                for (first in events) {
                    delay(75L) // merge read-receipt/event bursts without repeated sorting or disk writes
                    val batch = mutableListOf(first)
                    repeat(255) { events.tryReceive().getOrNull()?.let(batch::add) }
                    if (!online()) continue
                    dataLock.withLock {
                        var changed = false
                        for (event in batch) {
                            @Suppress("UNCHECKED_CAST")
                            val payload = event.payload as? Map<String, Any> ?: continue
                            val id = (payload["\$id"] as? String).orEmpty(); if (id.isBlank()) continue
                            val old = book.rows[id]
                            val deleted = event.events.any { it.endsWith(".delete") }
                            if (deleted) { changed = book.event(id, null) || changed; continue }
                            if (!spec.matches(payload)) {
                                // A full update can move a document out of this query scope.
                                if (old != null && payload.containsKey("chatCategory") && payload.containsKey("channelId"))
                                    changed = book.event(id, null) || changed
                                continue
                            }
                            val row = spec.project(id, payload, (payload["\$updatedAt"] as? String).orEmpty())
                            if (row.updatedAt.isBlank()) { request(); continue }
                            val applied = book.event(id, row)
                            // Wallet/presence-only changes may update a directory document timestamp.
                            // Track that timestamp in memory, but do not re-render/save unchanged selected data.
                            changed = (applied && old?.data != row.data) || changed
                            if (applied && old == null && event.events.any { it.endsWith(".create") }) {
                                // Never persist media in the metadata cache.
                                val transient = if (spec.category == "support_chats" &&
                                    (payload["type"] as? String).orEmpty().trim().equals("sos", true))
                                    row.copy(data = row.data + payload.filterKeys { it == "text" || it == "message" }) else row
                                creates.tryEmit(transient)
                            }
                        }
                        if (changed) { failure = null; publish(true) }
                    }
                }
            }
            launch {
                for (ignored in signal) {
                    if (!online()) continue
                    val reconcile = reconcileWanted.getAndSet(false)
                    try { sync(reconcile); retryDelay = 3_000L; retry?.cancel(); retry = null }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (problem: Exception) {
                        ChatProbe.failure("support_fetch", spec.channel, problem)
                        dataLock.withLock { book.failed(); failure = ChatProbe.errorText(problem); publish(false) }
                        if (online() && retry?.isActive != true) {
                            val wait = retryDelay; retryDelay = minOf(60_000L, retryDelay * 2)
                            retry = scope.launch { delay(wait); request(reconcile) }
                        }
                    }
                }
            }
            launch {
                var visible = false
                // Do not replay an old lifecycle request just because a screen/Entry was created now.
                // Existing entries keep their previous request and therefore still receive the next
                // real foreground/network/FCM delta.
                var lastRequest: Any? = AppSyncCoordinator.lastRequest.value
                combine(AppSyncCoordinator.isForeground, AppSyncCoordinator.lastRequest, SessionEventGate.sessionEpoch)
                    { foreground, request, epoch -> Triple(foreground, request, epoch) }
                    .collect { (foreground, request, epoch) ->
                        if (epoch != stamp.epoch || !valid()) { close(); return@collect }
                        if (!foreground) {
                            visible = false; subscription?.close(); subscription = null; retry?.cancel(); retry = null
                            return@collect
                        }
                        if (subscription == null) subscription = runCatching { AppRealtimeHub.subscribe(
                            "databases.${AppwriteClient.DATABASE_ID}.collections.${spec.collection}.documents"
                        ) { event -> if (online()) events.trySend(event) } }.getOrNull()
                        val entered = !visible; visible = true
                        val requestChanged = lastRequest != request
                        val needsBootstrap = dataLock.withLock { !book.complete }
                        when {
                            // Only a truly cold/incomplete cache may bootstrap because a screen became
                            // visible. Unrelated ORDER/SETTINGS refresh storms must never restart it.
                            entered && needsBootstrap -> this@Entry.request(reconcile = false)
                            // Navigation/recomposition alone never performs HTTP work once the durable
                            // snapshot is complete. A real app lifecycle / FCM / network request may
                            // do a quiet UPDATED-AT delta so missed changes are repaired without
                            // downloading unchanged message bodies or showing the loading banner.
                            requestChanged && request.refreshChat && request.reason == "MANUAL_REFRESH" ->
                                this@Entry.request(reconcile = true)
                            requestChanged && request.refreshChat && request.reason in setOf(
                                "APP_FOREGROUND", "AUTH_READY", "NETWORK_AVAILABLE",
                                "FCM_CHAT_MESSAGE_SUPPORT_FOREGROUND"
                            ) -> this@Entry.request(reconcile = false)
                            requestChanged && request.refreshChat && request.reason.startsWith("FCM_CHAT_MESSAGE") ->
                                this@Entry.request(reconcile = false)
                            entered -> Unit // completed cache entry: local only; attach realtime, no GET
                        }
                        lastRequest = request
                    }
            }
        }
        private suspend fun <T> remote(block: suspend () -> T): T = try {
            withTimeout(25_000L) { block() }
        } catch (timeout: TimeoutCancellationException) {
            throw java.io.IOException("Support request timed out", timeout)
        }
        private suspend fun pages(queries: List<String>, fields: List<String>, block: suspend (List<ChatWireRow>) -> Unit) {
            var cursor: String? = null; val cursors = mutableSetOf<String>()
            do {
                currentCoroutineContext().ensureActive(); check(online()) { "Session/background changed" }
                val result = remote {
                    AppwriteClient.databases.listDocuments(AppwriteClient.DATABASE_ID, spec.collection,
                        queries + Query.limit(200) + Query.select(fields) + listOfNotNull(cursor?.let { Query.cursorAfter(it) }))
                }
                check(online()) { "Session/background changed" }
                val rows = result.documents.map { spec.project(it.id, it.data, it.updatedAt.orEmpty()) }
                block(rows)
                if (rows.size < 200) break
                cursor = rows.last().id; check(cursors.add(cursor)) { "Repeated Support pagination cursor" }
            } while (true)
        }
        private suspend fun sync(reconcile: Boolean) {
            if (!online()) return
            val full = dataLock.withLock { book.begin(); !book.complete }
            var newest = dataLock.withLock { book.cursor }
            var inventory: Set<String>? = null
            if (!full) {
                // Warm sync always checks IDs + update times FIRST, even an FCM refresh hint.
                // Cached bodies never get re-downloaded just because their realtime update
                // occurred after the last HTTP checkpoint. Full ID inventory is gap/repair only.
                val known = linkedMapOf<String, String>()
                val checkQueries = spec.filters() + if (reconcile || newest.isBlank())
                    listOf(Query.orderAsc("\$id")) else listOf(Query.greaterThanEqual("\$updatedAt", overlap(newest)),
                        Query.orderAsc("\$updatedAt"), Query.orderAsc("\$id"))
                pages(checkQueries, listOf("\$id", "\$updatedAt")) { rows ->
                    rows.forEach { known[it.id] = it.updatedAt }
                }
                val changedIds = dataLock.withLock { known.filter { (id, update) ->
                    val old = book.rows[id]; old == null || old.updatedAt < update
                }.keys.toList() }
                for (batch in changedIds.chunked(100)) {
                    check(online())
                    // ID-batched delta: no N+1 request per old message and no arbitrary history cutoff.
                    pages(spec.filters() + Query.equal("\$id", batch) + Query.orderAsc("\$id"), spec.fields) { rows ->
                        dataLock.withLock { check(online()); if (book.page(rows)) publish(false) }
                    }
                }
                newest = maxOf(newest, known.values.maxOrNull().orEmpty())
                if (reconcile) inventory = known.keys
            } else {
                val initialIds = mutableSetOf<String>()
                val queries = spec.filters() + listOf(Query.orderDesc("\$createdAt"), Query.orderAsc("\$id"))
                pages(queries, spec.fields) { rows ->
                    newest = maxOf(newest, rows.maxOfOrNull { it.updatedAt }.orEmpty())
                    initialIds.addAll(rows.map { it.id })
                    dataLock.withLock { check(online()); if (book.page(rows)) publish(true) }
                }
                inventory = initialIds
            }
            dataLock.withLock { check(online()); book.finish(newest, inventory); failure = null; publish(true) }
        }

    }
    /** Re-read a small server-time overlap. Realtime events never advance the GET checkpoint. */
    private fun overlap(cursor: String): String = try {
        val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US)
        parser.timeZone = java.util.TimeZone.getTimeZone("UTC")
        parser.format(java.util.Date(maxOf(0L, checkNotNull(parser.parse(cursor)).time - 5_000L)))
    } catch (_: Exception) { cursor }
}
