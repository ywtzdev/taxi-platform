package com.taxi.core.feature.announcement.data

import com.taxi.core.backend.Appwrite
import com.taxi.core.backend.Backend
import com.taxi.core.backend.Collections
import com.taxi.core.feature.announcement.model.Announcement
import io.appwrite.ID
import io.appwrite.models.InputFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object AnnouncementRepository {
    suspend fun publish(file: File, durationMs: Long, text: String): Announcement {
        require(file.exists() && file.length() > 0L)
        val uploaded = Appwrite.storage.createFile(
            bucketId = Collections.BUCKET_ID,
            fileId = ID.unique(),
            file = InputFile.fromFile(file)
        )
        val payload = JSONObject()
            .put("audioFileId", uploaded.id)
            .put("audioDurationMs", durationMs)
            .put("audioMimeType", "audio/mp4")
            .put("audioSha256", sha256(file))
            .put("text", text.trim())
        return try {
            Announcement.fromJson(Backend.call("ANNOUNCEMENT_PUBLISH", payload))
        } catch (t: Throwable) {
            runCatching { Appwrite.storage.deleteFile(Collections.BUCKET_ID, uploaded.id) }
            throw t
        }
    }

    suspend fun list(): List<Announcement> {
        val result = Backend.call("ANNOUNCEMENT_LIST", JSONObject().put("limit", 50))
        val array = result.optJSONArray("announcements") ?: JSONArray()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(Announcement::fromJson) }
    }

    suspend fun repeat(id: String): Announcement = Announcement.fromJson(
        Backend.call("ANNOUNCEMENT_REPEAT", JSONObject().put("announcementId", id))
    )

    suspend fun delete(id: String): Announcement = Announcement.fromJson(
        Backend.call("ANNOUNCEMENT_DELETE", JSONObject().put("announcementId", id))
    )

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
