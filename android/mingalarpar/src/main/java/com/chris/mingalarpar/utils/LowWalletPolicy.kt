package com.chris.mingalarpar.utils

/** Money is observed, never recalculated here. Exactly 3000 warns but eligibility stays unchanged. */
object LowWalletPolicy {
    const val THRESHOLD = 3000
    data class Snapshot(val balance: Int, val revision: String, val timeMs: Long)
    data class Decision(val snapshot: Snapshot?, val accepted: Boolean, val warn: Boolean)
    fun amount(value: Any?): Int? {
        val n = value as? Number ?: return null
        val d = n.toDouble()
        if (!d.isFinite() || d < Int.MIN_VALUE || d > Int.MAX_VALUE || d != n.toLong().toDouble()) return null
        return d.toInt()
    }
    fun shouldWarn(balance: Int?): Boolean = balance != null && balance <= THRESHOLD
    fun playbackAllowed(balance: Int?, identityVerified: Boolean, currentSession: Boolean): Boolean =
        identityVerified && currentSession && shouldWarn(balance)
    fun canQueue(latched: Boolean, knownBalance: Int?, isChat: Boolean): Boolean =
        !latched && !(isChat && knownBalance != null && knownBalance > THRESHOLD)
    fun observe(previous: Snapshot?, value: Any?, revision: String, timeMs: Long): Decision {
        val amount = amount(value) ?: return Decision(previous, false, false)
        if (previous != null) {
            if (timeMs > 0L && previous.timeMs > timeMs) return Decision(previous, false, false)
            if (revision.isNotBlank() && revision == previous.revision) return Decision(previous, false, false)
        }
        val next = Snapshot(amount, revision, maxOf(timeMs, previous?.timeMs ?: 0L))
        // A UserAccount role/device/connection/FCM update with the same wallet value
        // is not a second wallet debit. Recomposition and repeated snapshots are silent.
        return Decision(next, true, shouldWarn(amount) && (previous == null || previous.balance > THRESHOLD))
    }
}
