package com.chris.mingalarpar.navigation

import com.chris.mingalarpar.R

internal object CustomerLifecycleEventPolicy {
    private val audioLock = Any()
    fun playOnce(context: android.content.Context, accountId: String, orderId: String, event: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() || event !in setOf("departed", "completed") ||
            !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        if (!prefs.getBoolean("$accountId:$orderId:active", false) ||
            prefs.getString("$accountId:$orderId:active_epoch", "") != expectedEpoch ||
            prefs.getString("last_active_$accountId", "") != orderId) return@synchronized false
        val key = "$accountId:$orderId:$event"
        if (prefs.getBoolean(key, false)) return@synchronized true
        val rawId = if (event == "departed") R.raw.satinhtwetkhwar else R.raw.end
        val played = com.chris.mingalarpar.utils.CustomerLifecycleAudio.play(context, rawId, expectedEpoch)
        if (played) prefs.edit().putBoolean(key, true).apply()
        played
    }

    fun witnessActive(context: android.content.Context, accountId: String, orderId: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() ||
            !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$accountId:$orderId:active", true)
            .putString("$accountId:$orderId:active_epoch", expectedEpoch)
            .putString("last_active_$accountId", orderId).apply()
        true
    }

    // The active order fence is shared by tracking, push and the order list. A
    // completed-only historical notification must never manufacture a live ride.
    fun canPlayTrackedEvent(context: android.content.Context, accountId: String, orderId: String, event: String, expectedEpoch: String): Boolean = synchronized(audioLock) {
        if (accountId.isBlank() || orderId.isBlank() || event !in setOf("departed", "completed") ||
            !com.chris.mingalarpar.utils.SessionEventGate.isCurrent(expectedEpoch)) return@synchronized false
        val prefs = context.getSharedPreferences("customer_lifecycle_v1_16", android.content.Context.MODE_PRIVATE)
        if (event == "departed") {
            // Exact authorized Customer tracking stage retains its 100m rule.
            witnessActive(context, accountId, orderId, expectedEpoch)
        }
        prefs.getBoolean("$accountId:$orderId:active", false) &&
            prefs.getString("$accountId:$orderId:active_epoch", "") == expectedEpoch &&
            prefs.getString("last_active_$accountId", "") == orderId
    }

    fun isAssignedRideStatus(status: String): Boolean = status.trim().lowercase() in
        setOf("claimed", "accepted", "assigned", "active", "in_progress", "started", "driving", "arrived", "waiting")
    fun nextSound(status: String, distanceOver100m: Boolean, witnessedActive: Boolean, played: Set<String>): String? {
        if (!witnessedActive) return null
        if (status == "completed") return if ("completed" in played) null else "completed"
        if (status in setOf("cancelled", "canceled", "frozen", "deleted", "expired", "rejected")) return null
        return if (distanceOver100m && "departed" !in played) "departed" else null
    }
}
