package com.chris.mingalarpar.utils

object FcmTokenRegistrar {
    fun reset() {
        FcmTokenSync.reset()
    }

    fun sync(identity: String) {
        val normalized = identity.trim()
        if (normalized.isEmpty()) return
        val context = SessionEventGate.appContext()
            ?: runCatching { AppwriteClient.appContext }.getOrNull()
            ?: return
        FcmTokenSync.sync(context, normalized)
    }
}
