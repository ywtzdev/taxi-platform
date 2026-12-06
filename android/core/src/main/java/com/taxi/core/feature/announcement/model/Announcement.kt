package com.taxi.core.feature.announcement.model

import org.json.JSONObject

data class Announcement(
    val id: String,
    val audioFileId: String,
    val audioUrl: String,
    val audioDurationMs: Long,
    val audioMimeType: String,
    val audioSha256: String,
    val text: String,
    val createdById: String,
    val createdByName: String,
    val createdByRole: String,
    val createdAt: Long,
    val broadcastRevision: Int,
    val broadcastSequence: Long,
    val lastBroadcastAt: Long,
    val repeatCount: Int,
    val status: String,
    val deletedAt: Long
) {
    val playbackKey: String get() = "$id:$broadcastRevision"
    val active: Boolean get() = status.equals("ACTIVE", ignoreCase = true)

    fun toIntentMap(): Map<String, String> = mapOf(
        "announcementId" to id,
        "audioFileId" to audioFileId,
        "audioUrl" to audioUrl,
        "audioDurationMs" to audioDurationMs.toString(),
        "audioMimeType" to audioMimeType,
        "audioSha256" to audioSha256,
        "text" to text,
        "createdById" to createdById,
        "createdByName" to createdByName,
        "createdByRole" to createdByRole,
        "createdAt" to createdAt.toString(),
        "broadcastRevision" to broadcastRevision.toString(),
        "broadcastSequence" to broadcastSequence.toString(),
        "lastBroadcastAt" to lastBroadcastAt.toString(),
        "repeatCount" to repeatCount.toString(),
        "status" to status,
        "deletedAt" to deletedAt.toString()
    )

    companion object {
        fun fromJson(obj: JSONObject): Announcement = Announcement(
            id = obj.optString("\$id").ifBlank { obj.optString("id") }.ifBlank { obj.optString("announcementId") },
            audioFileId = obj.optString("audioFileId"),
            audioUrl = obj.optString("audioUrl"),
            audioDurationMs = obj.optLong("audioDurationMs", 0L),
            audioMimeType = obj.optString("audioMimeType", "audio/mp4"),
            audioSha256 = obj.optString("audioSha256"),
            text = obj.optString("text"),
            createdById = obj.optString("createdById"),
            createdByName = obj.optString("createdByName"),
            createdByRole = obj.optString("createdByRole"),
            createdAt = obj.optLong("createdAt", 0L),
            broadcastRevision = obj.optInt("broadcastRevision", 1),
            broadcastSequence = obj.optLong("broadcastSequence", 0L),
            lastBroadcastAt = obj.optLong("lastBroadcastAt", 0L),
            repeatCount = obj.optInt("repeatCount", 0),
            status = obj.optString("status", "ACTIVE"),
            deletedAt = obj.optLong("deletedAt", 0L)
        )

        fun fromStringMap(data: Map<String, String>): Announcement = Announcement(
            id = data["announcementId"].orEmpty(),
            audioFileId = data["audioFileId"].orEmpty(),
            audioUrl = data["audioUrl"].orEmpty(),
            audioDurationMs = data["audioDurationMs"]?.toLongOrNull() ?: 0L,
            audioMimeType = data["audioMimeType"].orEmpty().ifBlank { "audio/mp4" },
            audioSha256 = data["audioSha256"].orEmpty(),
            text = data["announcementText"].orEmpty().ifBlank { data["text"].orEmpty() },
            createdById = data["createdById"].orEmpty(),
            createdByName = data["createdByName"].orEmpty(),
            createdByRole = data["createdByRole"].orEmpty(),
            createdAt = data["createdAt"]?.toLongOrNull() ?: 0L,
            broadcastRevision = data["broadcastRevision"]?.toIntOrNull() ?: 1,
            broadcastSequence = data["broadcastSequence"]?.toLongOrNull() ?: 0L,
            lastBroadcastAt = data["lastBroadcastAt"]?.toLongOrNull() ?: 0L,
            repeatCount = data["repeatCount"]?.toIntOrNull() ?: 0,
            status = data["announcementStatus"].orEmpty().ifBlank { data["status"].orEmpty().ifBlank { "ACTIVE" } },
            deletedAt = data["deletedAt"]?.toLongOrNull() ?: 0L
        )
    }
}
