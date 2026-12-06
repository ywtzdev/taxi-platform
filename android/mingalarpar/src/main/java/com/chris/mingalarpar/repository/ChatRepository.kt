package com.chris.mingalarpar.repository

import android.util.Base64
import android.util.Log
import com.taxi.core.models.ChatMessage
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.NotificationFanout
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import java.io.FileOutputStream

class ChatRepository {

    /** Upload must succeed before a ChatMessage can advertise the attachment. */
    private suspend fun uploadAttachment(encoded: String, prefix: String, suffix: String): String {
        if (encoded.isEmpty()) return ""
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        require(bytes.isNotEmpty()) { "Empty chat attachment" }
        val tempFile = File.createTempFile(prefix, suffix)
        return try {
            FileOutputStream(tempFile).use { it.write(bytes) }
            val file = AppwriteClient.storage.createFile(
                bucketId = AppwriteClient.BUCKET_ID,
                fileId = ID.unique(),
                file = InputFile.fromFile(tempFile)
            )
            require(file.id.isNotBlank()) { "Attachment upload returned no file ID" }
            "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${file.id}/view?project=${AppwriteClient.PROJECT_ID}"
        } finally {
            // Never leave private base64-decoded media in the temporary folder after an error.
            if (!tempFile.delete() && tempFile.exists()) Log.w("ChatRepo", "ATTACHMENT_TEMP_CLEANUP_FAILED")
        }
    }

    fun sendChatMessage(category: String, channelId: String, msg: ChatMessage, onComplete: (Boolean) -> Unit) {
        CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            val delivered = try {
                val imgUrl = uploadAttachment(msg.imageBase64, "chat_img_", ".jpg")
                val audioUrl = uploadAttachment(msg.audioBase64, "chat_audio_", ".m4a")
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
                // A committed chat row is delivered even if the ancillary push request fails.
                // Do not induce a duplicate resend by reporting a committed message as failed.
                try {
                    NotificationFanout.notifyChat(
                        category = category,
                        channelId = channelId,
                        message = msg.copy(imageBase64 = imgUrl, audioBase64 = audioUrl)
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w("ChatRepo", "CHAT_STORED_PUSH_NOT_CONFIRMED")
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.e("ChatRepo", "CHAT_SEND_FAILED; attachment or database write was not confirmed")
                false
            }
            // Exactly one completion; an exception in UI callback is not a second send failure.
            withContext(Dispatchers.Main) { onComplete(delivered) }
        }
    }

    // Metadata-only background feeds, full cursor pagination.
    fun getMessagesFlow(category: String, onNewMessage: ((String, String, ChatMessage) -> Unit)? = null): Flow<List<ChatMessage>> =
        com.chris.mingalarpar.feature.chat.ChatStreams.watch(category, onNewMessage = onNewMessage)
            .map { it.rows.map { row -> row.message } }.distinctUntilChanged()

    fun getGroupedMessagesFlow(category: String, onNewMessage: ((String, String, ChatMessage) -> Unit)? = null,
                               onlyChannel: String? = null): Flow<Map<String, List<ChatMessage>>> =
        com.chris.mingalarpar.feature.chat.ChatStreams.watch(category, onlyChannel, onNewMessage = onNewMessage)
            .map { it.rows.groupBy({ row -> row.channel }, { row -> row.message }) }.distinctUntilChanged()

    // Read state is recorded only by the visible conversation, never by route entry or list viewing.
    fun markMessagesAsRead(category: String, channelId: String, currentUserId: String) = Unit

    suspend fun clearOldMessages() {
        try {
            val oneDayAgo = System.currentTimeMillis() - (24 * 60 * 60 * 1000L)
            val oldObjects = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_CHATS,
                queries = listOf(
                    Query.lessThan("timestamp", oneDayAgo),
                    Query.limit(100),
                    Query.select(listOf("timestamp"))
                )
            )

            oldObjects.documents.forEach { doc ->
                AppwriteClient.databases.deleteDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    documentId = doc.id
                )
            }
        } catch (e: Exception) {}
    }
}
