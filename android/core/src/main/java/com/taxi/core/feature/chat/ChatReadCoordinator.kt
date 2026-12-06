package com.taxi.core.feature.chat

import com.taxi.core.backend.Backend
import com.taxi.core.models.ChatMessage
import com.taxi.core.session.Session
import com.taxi.core.session.SessionStamp
import com.taxi.core.sync.Sync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

object ChatReadCoordinator {
    private val flushMutex = Mutex()
    suspend fun viewed(category: String, channel: String, messages: List<ChatMessage>, staff: Boolean,
                       expectedEpoch: String) {
        val stamp = Session.snapshot() ?: return
        if (stamp.epoch != expectedEpoch || !Sync.isForeground.value) return
        val incoming = messages.filter {
            !it.type.equals("chat_bell", ignoreCase = true) &&
                ChatReadPolicy.incoming(it, category, channel, stamp.userId, stamp.phone, staff)
        }
        currentCoroutineContext().ensureActive()
        when (category) {
            "support_chats" -> {
                Session.runIfCurrent(stamp.epoch) {
                    if (Sync.isForeground.value) {
                        ChatReadState.migrateLegacy(stamp.phone)
                        ChatReadState.enqueueSupport(stamp.phone, channel, incoming)
                    }
                }
                flushPending()
            }
            "private_messages" -> syncPrivateRead(channel, incoming, stamp)
            else -> Session.runIfCurrent(stamp.epoch) {
                if (Sync.isForeground.value) {
                    ChatReadState.migrateLegacy(stamp.phone)
                    ChatReadState.markVisible(stamp.phone, category, channel, incoming)
                }
            }
        }
    }
    private suspend fun syncPrivateRead(channel: String, messages: List<ChatMessage>, stamp: SessionStamp) {
        val ids = messages.filter {
            !it.isRead && it.documentId.isNotBlank() &&
                !ChatReadState.isRead(stamp.phone, "private_messages", channel, it, false)
        }.map { it.documentId }.distinct()
        for (batch in ids.chunked(50)) {
            currentCoroutineContext().ensureActive()
            Session.requireCurrent(stamp.epoch)
            if (!Sync.isForeground.value) return
            val response = Backend.call("PRIVATE_MARK_READ_V1",
                JSONObject().put("channelId", channel).put("documentIds", JSONArray(batch)),
                expectedSessionEpoch = stamp.epoch)
            check(response.optBoolean("privateReadReceiptV1")) { "Private read backend is not ready" }
            currentCoroutineContext().ensureActive()
            Session.runIfCurrent(stamp.epoch) {
                ChatReadState.markAcknowledged(stamp.phone, "private_messages", channel, batch.toSet())
            }
        }
        // Server receipts already present in a fresh stream need no additional write request.
        Session.runIfCurrent(stamp.epoch) {
            ChatReadState.markAcknowledged(stamp.phone, "private_messages", channel,
                messages.filter { it.isRead }.map { it.documentId }.filter { it.isNotBlank() }.toSet())
        }
    }

    suspend fun flushPending() = flushMutex.withLock {
        val stamp = Session.snapshot() ?: return@withLock
        if (!Sync.isForeground.value) return@withLock
        for ((channel, ids) in ChatReadState.pending(stamp.phone)) {
            for (batch in ids.chunked(50)) {
                currentCoroutineContext().ensureActive()
                Session.requireCurrent(stamp.epoch)
                if (!Sync.isForeground.value) return@withLock
                try {
                    val response = Backend.call("SUPPORT_MARK_READ_V1",
                        JSONObject().put("channelId", channel).put("documentIds", JSONArray(batch)),
                        expectedSessionEpoch = stamp.epoch)
                    check(response.optBoolean("supportSharedReadV1")) { "Support read backend is not ready" }
                    currentCoroutineContext().ensureActive()
                    Session.runIfCurrent(stamp.epoch) {
                        ChatReadState.markAcknowledged(stamp.phone, "support_chats", channel, batch.toSet())
                        ChatReadState.acknowledged(stamp.phone, channel, batch.toSet())
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    android.util.Log.w("ChatReadCoordinator", "Support read sync pending", failure)
                    return@withLock
                }
            }
        }
    }
}
