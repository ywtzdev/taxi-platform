package com.christayza.pickuptaxi.repository

/** Absence from a bounded recent page is never evidence that an active order was deleted. */
internal object OrderSnapshotRetention {
    fun keepMissing(isTerminal: Boolean,timestamp: Long,recentCutoff: Long): Boolean =
        !isTerminal || timestamp >= recentCutoff
}
