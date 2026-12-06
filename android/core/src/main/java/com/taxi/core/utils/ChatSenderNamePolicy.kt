package com.taxi.core.utils

/**
 *
 * New Android chat writes must never persist a blank or literal-null senderName.
 * Historical rows remain untouched; readers keep their existing fallbacks.
 */
object ChatSenderNamePolicy {
    fun normalize(candidate: String?, fallback: String = "User"): String {
        val clean = candidate?.trim().orEmpty()
        if (clean.isNotEmpty() && !clean.equals("null", ignoreCase = true)) return clean
        return fallback.trim().ifBlank { "User" }
    }

    fun forOrderParticipant(
        currentUserId: String?,
        creatorId: String?,
        creatorName: String?,
        acceptedDriverId: String?,
        acceptedDriverName: String?
    ): String {
        val userId = currentUserId?.trim().orEmpty()
        val candidate = when {
            userId.isNotEmpty() && userId == creatorId?.trim() -> creatorName
            userId.isNotEmpty() && userId == acceptedDriverId?.trim() -> acceptedDriverName
            else -> userId
        }
        return normalize(candidate, userId.ifBlank { "User" })
    }
}
