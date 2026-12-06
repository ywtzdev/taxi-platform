package com.chris.mingalarpar.utils

import android.content.Context
import android.util.Log
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.google.firebase.messaging.FirebaseMessaging
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** A Firebase callback belongs to the authenticated account that requested it. */
object FcmTokenSync {
    private val inFlightEpochs = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastConfirmedFingerprint = ""

    fun reset() {
        lastConfirmedFingerprint = ""
        inFlightEpochs.clear()
    }

    fun sync(context: Context, phone: String) {
        val normalized = phone.trim()
        if (normalized.isBlank()) return
        val owner = SessionEventGate.snapshot() ?: return
        if (normalized != owner.phone && normalized != owner.userId) return

        val flightKey = "${owner.epoch}:${owner.phone}"
        if (!inFlightEpochs.add(flightKey)) return
        val app = context.applicationContext

        AppCoroutineScopes.io.launch(Dispatchers.IO) {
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
                        return@launch
                    }
                }
            } finally {
                inFlightEpochs.remove(flightKey)
            }
        }
    }

    fun syncKnownToken(context: Context, token: String, stamp: com.taxi.core.session.SessionStamp? = SessionEventGate.snapshot()) {
        val owner = stamp ?: return
        val cleanToken = token.trim()
        if (cleanToken.isBlank() || !SessionEventGate.isCurrent(owner.epoch)) return
        val fingerprint = "${owner.epoch}:${owner.phone}:$cleanToken"
        if (lastConfirmedFingerprint == fingerprint) return
        val app = context.applicationContext
        AppCoroutineScopes.io.launch(Dispatchers.IO) {
            val backoffMs = longArrayOf(0L, 2_000L)
            for (attempt in backoffMs.indices) {
                if (backoffMs[attempt] > 0L) delay(backoffMs[attempt])
                if (!SessionEventGate.isCurrent(owner.epoch)) return@launch
                if (lastConfirmedFingerprint == fingerprint) return@launch
                if (writeTokenOnce(app, owner, cleanToken) && SessionEventGate.isCurrent(owner.epoch)) {
                    lastConfirmedFingerprint = fingerprint
                    return@launch
                }
            }
        }
    }

    private suspend fun writeTokenOnce(app: Context, owner: com.taxi.core.session.SessionStamp, token: String): Boolean {
        return try {
            SessionEventGate.requireCurrent(owner.epoch)
            val user = AppwriteClient.databases.listDocuments(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_USERS,
                listOf(Query.equal("phone", owner.phone), Query.limit(1))
            ).documents.firstOrNull() ?: return false
            SessionEventGate.requireCurrent(owner.epoch)
            check(user.data["phone"] == owner.phone && user.data["userId"] == owner.userId) { "FCM account changed" }
            // Always write once per fresh session epoch so the backend clears any
            // duplicate copy of this phone's FCM token left on a previous account.
            AppwriteClient.databases.updateDocument(
                AppwriteClient.DATABASE_ID,
                AppwriteClient.COL_USERS,
                user.id,
                mapOf("fcmToken" to token)
            )
            SessionEventGate.runIfCurrent(owner.epoch) {
                app.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).edit()
                    .putString("LAST_FCM_TOKEN", token).apply()
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w("FcmTokenSync", "Token sync deferred until authenticated foreground refresh")
            false
        }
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
