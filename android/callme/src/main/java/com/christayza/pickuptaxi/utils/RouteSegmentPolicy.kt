package com.christayza.pickuptaxi.utils

/** Retains actual samples and explicit gaps while bounding total route memory. */
object RouteSegmentPolicy {
    fun hasFixGap(beforeNanos: Long, afterNanos: Long, beforeWallMs: Long, afterWallMs: Long): Boolean {
        if (beforeNanos > 0L && afterNanos > 0L) return afterNanos - beforeNanos > 15_000_000_000L
        if (beforeNanos > 0L || afterNanos > 0L) return true
        return beforeWallMs <= 0L || afterWallMs - beforeWallMs > 15_000L
    }
    fun <T> append(segments: List<List<T>>, point: T, breakBefore: Boolean, maximumPoints: Int): List<List<T>> {
        require(maximumPoints > 0)
        val next = if (breakBefore || segments.isEmpty()) segments + listOf(listOf(point))
            else segments.dropLast(1) + listOf(segments.last() + point)
        var remaining = maximumPoints
        return next.asReversed().map { segment ->
            segment.takeLast(remaining).also { remaining -= it.size }
        }.filter { it.isNotEmpty() }.asReversed()
    }
}
