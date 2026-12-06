package com.christayza.pickuptaxi.utils

import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object FcmTokenRegistrar {
    @Volatile
    private var lastFingerprint = ""

    fun reset() { lastFingerprint = "" }

    fun hasSyncedForCurrentSession(): Boolean {
        val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
        return epoch.isNotBlank() && lastFingerprint.startsWith("$epoch:")
    }

    fun sync(identity: String) {
        val owner = SessionEventGate.snapshot() ?: return
        if (identity.trim() !in setOf(owner.phone, owner.userId)) return
        val normalized = identity.trim()
        if (normalized.isEmpty()) return
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token ->
                if (!SessionEventGate.isCurrent(owner.epoch)) return@addOnSuccessListener
                val fingerprint = "${owner.epoch}:$normalized:$token"
                if (lastFingerprint == fingerprint) return@addOnSuccessListener
                CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
                    try {
                        val account = findAccount(normalized) ?: return@launch
                        if (!SessionEventGate.isCurrent(owner.epoch)) return@launch
                        if (account.data["phone"]?.toString() != owner.phone) return@launch
                        // Always claim this installation token once per session epoch so backend
                        // clears any duplicate copy left on a previous account on this phone.
                        AppwriteClient.databases.updateDocument(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_USERS,
                            documentId = account.id,
                            data = mapOf("fcmToken" to token)
                        )
                        if (SessionEventGate.isCurrent(owner.epoch)) lastFingerprint = fingerprint
                    } catch (exception: Exception) {
                        Log.e("FcmTokenRegistrar", "Session FCM token sync failed", exception)
                    }
                }
            }
            .addOnFailureListener { exception ->
                Log.e("FcmTokenRegistrar", "Could not read current FCM token", exception)
            }
    }

    private suspend fun findAccount(identity: String) =
        AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_USERS,
            queries = listOf(Query.equal("userId", identity), Query.limit(1))
        ).documents.firstOrNull()
            ?: AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(Query.equal("phone", identity), Query.limit(1))
            ).documents.firstOrNull()
}
