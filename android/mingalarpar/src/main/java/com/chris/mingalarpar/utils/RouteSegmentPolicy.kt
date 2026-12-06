package com.chris.mingalarpar.utils

/** Retains actual samples and explicit gaps while bounding total route memory. */
object RouteSegmentPolicy {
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
