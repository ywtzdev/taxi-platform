package com.christayza.pickuptaxi.feature.chat

import android.content.Context
import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatReadState

object ChatPushReadGate {
    fun suppress(data: Map<String, String>): Boolean {
        val stamp = SessionEventGate.snapshot() ?: return true
        val messageType = data["chatMessageType"].orEmpty().trim().lowercase()
        if (messageType in setOf("chat_bell", "admin_connect_request")) return false
        val category = data["chatCategory"].orEmpty()
        if (category !in setOf("support_chats", "private_messages", "admin_group_chat", "group_chat")) return false
        val channel = data["chatChannelId"].orEmpty()
        val documentId = data["chatDocumentId"].orEmpty()
        val probe = ChatMessage(id = data["chatCustomId"].orEmpty().ifBlank { documentId },
            documentId = documentId, timestamp = data["chatTimestamp"]?.toLongOrNull() ?: 0L)
        val role = SessionEventGate.appContext()?.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
            ?.getString("USER_ROLE", "").orEmpty()
        val staff = ChatReadPolicy.isStaff(role)
        if (ChatReadState.isRead(stamp.phone, category, channel, probe, staff)) return true
        if (category != "support_chats") return false
        // Support team read may have changed while this device was backgrounded.
        // Never display an unverified delayed Support notification; the conversation is recovered on next sync.
        if (documentId.isBlank()) return true
        val live = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(3_000L) {
                try {
                    val row = AppwriteClient.databases.getDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_CHATS, documentId)
                    if (row.data["chatCategory"] != category || row.data["channelId"] != channel) null
                    else ChatStreams.message(row.data, row.id)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
        } ?: return true
        if (!SessionEventGate.isCurrent(stamp.epoch)) return true
        runCatching { ChatReadState.observeShared(stamp.phone, channel, listOf(live)) }
        if (live.isRead) return true
        return !ChatReadPolicy.incoming(live, category, channel, stamp.userId, stamp.phone, staff) ||
            ChatReadState.isRead(stamp.phone, category, channel, live, staff)
    }
}
