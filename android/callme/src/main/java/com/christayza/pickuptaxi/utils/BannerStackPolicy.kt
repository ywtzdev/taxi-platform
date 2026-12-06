package com.christayza.pickuptaxi.utils

/**
 * Presentation-only vertical stack policy for top in-app notification banners.
 * Ensures concurrent real-order, fake-order, chat and system messages appear
 * one row below another instead of overwriting or overlapping each other.
 */
data class BannerStackItem(
    val id: Long,
    val message: String,
    val createdAtMs: Long,
    val expiresAtMs: Long
)

object BannerStackPolicy {
    const val MAX_VISIBLE = 4

    fun enqueue(
        current: List<BannerStackItem>,
        rawMessage: String,
        nowMs: Long,
        nextId: Long,
        ttlMs: Long = AppBannerDurations.VISIBLE_MS,
        maxVisible: Int = MAX_VISIBLE
    ): List<BannerStackItem> {
        val message = rawMessage.trim()
        val live = pruneExpired(current, nowMs)
        if (message.isEmpty()) return live
        val safeTtl = ttlMs.coerceAtLeast(1L)
        val expiresAt = nowMs + safeTtl
        val existingIndex = live.indexOfFirst { it.message == message }
        if (existingIndex >= 0) {
            return live.mapIndexed { index, item ->
                if (index == existingIndex) item.copy(expiresAtMs = expiresAt) else item
            }
        }
        val appended = live + BannerStackItem(
            id = nextId,
            message = message,
            createdAtMs = nowMs,
            expiresAtMs = expiresAt
        )
        return if (appended.size > maxVisible) appended.takeLast(maxVisible) else appended
    }

    fun pruneExpired(current: List<BannerStackItem>, nowMs: Long): List<BannerStackItem> =
        current.filter { it.expiresAtMs > nowMs }

    fun nextExpiryDelayMs(current: List<BannerStackItem>, nowMs: Long): Long? {
        if (current.isEmpty()) return null
        val earliest = current.minOf { it.expiresAtMs }
        return (earliest - nowMs).coerceAtLeast(0L)
    }
}
