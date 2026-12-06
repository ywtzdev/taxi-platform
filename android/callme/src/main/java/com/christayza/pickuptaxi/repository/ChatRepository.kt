package com.christayza.pickuptaxi.repository

import android.util.Base64
import android.util.Log
import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.models.InputFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import java.io.FileOutputStream

class ChatRepository {

    fun sendChatMessage(category: String, channelId: String, msg: ChatMessage, onComplete: (Boolean) -> Unit) {
        val epoch = com.christayza.pickuptaxi.utils.SessionEventGate.snapshot()?.epoch
        if (epoch == null) { onComplete(false); return }
        CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            var delivered = false
            try {
                val attachments = com.christayza.pickuptaxi.feature.chat.ChatAttachmentPreparation.prepare(
                    msg.imageBase64, msg.audioBase64,
                    { com.christayza.pickuptaxi.utils.SessionEventGate.requireCurrent(epoch) }
                ) { kind, payload ->
                    val bytes = Base64.decode(payload, Base64.DEFAULT)
                    require(bytes.isNotEmpty()) { "CHAT_ATTACHMENT_EMPTY" }
                    val temp = File.createTempFile("chat_${kind}_", if (kind == "image") ".jpg" else ".m4a")
                    try {
                        FileOutputStream(temp).use { it.write(bytes) }
                        com.christayza.pickuptaxi.utils.SessionEventGate.requireCurrent(epoch)
                        val uploaded = AppwriteClient.storage.createFile(
                            bucketId = AppwriteClient.BUCKET_ID, fileId = ID.unique(), file = InputFile.fromFile(temp))
                        "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploaded.id}/view?project=${AppwriteClient.PROJECT_ID}"
                    } finally { temp.delete() }
                }
                val imgUrl = attachments.image
                val audioUrl = attachments.audio
                com.christayza.pickuptaxi.utils.SessionEventGate.requireCurrent(epoch)
                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    documentId = ID.unique(),
                    data = mapOf(
                        "customId" to msg.id,
                        "chatCategory" to category,
                        "channelId" to channelId,
                        "senderId" to msg.senderId,
                        "senderName" to com.taxi.core.utils.ChatSenderNamePolicy.normalize(msg.senderName, "User"),
                        "senderPhone" to msg.senderPhone,
                        "senderRole" to msg.senderRole,
                        "text" to msg.text,
                        "message" to msg.message,
                        "timestamp" to msg.timestamp,
                        "type" to msg.type,
                        "isRead" to false,
                        "imageBase64" to imgUrl,
                        "audioBase64" to audioUrl
                    )
                )
                delivered = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.e("ChatRepo", "Chat send/upload failed", error) }
            withContext(Dispatchers.Main) {
                com.christayza.pickuptaxi.utils.SessionEventGate.runIfCurrent(epoch) { onComplete(delivered) }
            }
        }
    }

    // Metadata-only background feeds, full cursor pagination.
    fun getMessagesFlow(category: String, onNewMessage: ((String, String, ChatMessage) -> Unit)? = null): Flow<List<ChatMessage>> =
        com.christayza.pickuptaxi.feature.chat.ChatStreams.watch(category, onNewMessage = onNewMessage)
            .map { it.rows.map { row -> row.message } }.distinctUntilChanged()

    fun getGroupedMessagesFlow(category: String, onNewMessage: ((String, String, ChatMessage) -> Unit)? = null,
                               onlyChannel: String? = null): Flow<Map<String, List<ChatMessage>>> =
        com.christayza.pickuptaxi.feature.chat.ChatStreams.watch(category, onlyChannel, onNewMessage = onNewMessage)
            .map { it.rows.groupBy({ row -> row.channel }, { row -> row.message }) }.distinctUntilChanged()

    // Read state is recorded only by the visible conversation, never by route entry or list viewing.
    fun markMessagesAsRead(category: String, channelId: String, currentUserId: String) = Unit

    // Compatibility entry point only. Retention belongs to reviewed server maintenance,
    // never an arbitrary device deleting shared conversations on behalf of everyone.
    suspend fun clearOldMessages() = Unit
}
