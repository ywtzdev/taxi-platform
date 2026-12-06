package com.christayza.pickuptaxi.feature.settings

object ActiveUserDisplayPolicy {
    fun displayCount(actualActiveTaxis: Int, enabled: Boolean, boostAmount: Int): Int {
        val actual = actualActiveTaxis.coerceAtLeast(0)
        val boost = if (enabled) boostAmount.coerceIn(0, 9_999) else 0
        return (actual.toLong() + boost.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
