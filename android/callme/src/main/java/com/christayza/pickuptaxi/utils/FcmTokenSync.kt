package com.christayza.pickuptaxi.utils

import android.content.Context
import android.util.Log
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

object FcmTokenSync {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard
    )
    private val inFlightEpochs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastConfirmedFingerprint = ""

    fun reset() {
        lastConfirmedFingerprint = ""
        inFlightEpochs.clear()
    }

    fun sync(context: Context, phone: String) {
        val normalizedPhone = phone.trim()
        if (normalizedPhone.isBlank()) return
        val owner = SessionEventGate.snapshot() ?: return
        if (normalizedPhone != owner.phone && normalizedPhone != owner.userId) return

        val flightKey = "${owner.epoch}:${owner.phone}"
        if (!inFlightEpochs.add(flightKey)) return
        val app = context.applicationContext

        scope.launch {
            try {
                val backoffMs = longArrayOf(0L, 2_000L, 5_000L, 10_000L)
                for (attempt in backoffMs.indices) {
                    if (backoffMs[attempt] > 0L) delay(backoffMs[attempt])
                    if (!SessionEventGate.isCurrent(owner.epoch)) return@launch

                    val token = fetchFirebaseToken().orEmpty().trim()
                    if (token.isBlank()) {
                        Log.w("FcmTokenSync", "FCM token unavailable on attempt ${attempt + 1}/${backoffMs.size}")
                        continue
                    }

                    val fingerprint = "${owner.epoch}:${owner.phone}:$token"
                    if (lastConfirmedFingerprint == fingerprint) return@launch

                    val ok = writeTokenOnce(app, owner, token)

                    if (ok && SessionEventGate.isCurrent(owner.epoch)) {
                        lastConfirmedFingerprint = fingerprint
                        Log.d("FcmTokenSync", "FCM token synchronized for active session")
                        return@launch
                    }
                }
            } finally {
                inFlightEpochs.remove(flightKey)
            }
        }
    }

    fun syncKnownToken(
        context: Context,
        token: String,
        stamp: com.taxi.core.session.SessionStamp? = SessionEventGate.snapshot()
    ) {
        val owner = stamp ?: return
        val cleanToken = token.trim()
        if (cleanToken.isBlank() || !SessionEventGate.isCurrent(owner.epoch)) return
        val fingerprint = "${owner.epoch}:${owner.phone}:$cleanToken"
        if (lastConfirmedFingerprint == fingerprint) return
        val app = context.applicationContext
        scope.launch {
            val backoffMs = longArrayOf(0L, 2_000L)
            for (attempt in backoffMs.indices) {
                if (backoffMs[attempt] > 0L) delay(backoffMs[attempt])
                if (!SessionEventGate.isCurrent(owner.epoch)) return@launch
                if (lastConfirmedFingerprint == fingerprint) return@launch
                if (writeTokenOnce(app, owner, cleanToken) && SessionEventGate.isCurrent(owner.epoch)) {
                    lastConfirmedFingerprint = fingerprint
                    Log.d("FcmTokenSync", "Known FCM token synchronized for active session")
                    return@launch
                }
            }
        }
    }

    private suspend fun writeTokenOnce(
        app: Context,
        owner: com.taxi.core.session.SessionStamp,
        token: String
    ): Boolean {
        return runCatching {
            if (!SessionEventGate.isCurrent(owner.epoch)) return@runCatching false
            if (owner.role.equals("Customer", ignoreCase = true)) {
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    "CUSTOMER_FCM_TOKEN_SYNC",
                    org.json.JSONObject().put("fcmToken", token),
                    expectedSessionEpoch = owner.epoch
                )
            } else {
                val users = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(Query.equal("phone", owner.phone), Query.limit(1))
                )
                val user = users.documents.firstOrNull() ?: return@runCatching false
                if (!SessionEventGate.isCurrent(owner.epoch)) return@runCatching false
                // Always write once per fresh session epoch so the backend clears any
                // stale copy of this device token left on an earlier account.
                AppwriteClient.databases.updateDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    documentId = user.id,
                    data = mapOf("fcmToken" to token)
                )
            }
            SessionEventGate.runIfCurrent(owner.epoch) {
                app.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("LAST_FCM_TOKEN", token)
                    .apply()
            }
            true
        }.onFailure { exception ->
            if (exception is CancellationException) throw exception
            Log.w("FcmTokenSync", "FCM token sync attempt failed", exception)
        }.getOrDefault(false)
    }

    private suspend fun fetchFirebaseToken(): String? = suspendCancellableCoroutine { cont ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!cont.isActive) return@addOnCompleteListener
            if (task.isSuccessful) {
                cont.resume(task.result)
            } else {
                Log.w("FcmTokenSync", "Unable to resolve current Firebase token", task.exception)
                cont.resume(null)
            }
        }
    }
}
