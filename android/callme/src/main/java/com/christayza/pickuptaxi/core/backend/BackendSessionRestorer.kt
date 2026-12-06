package com.christayza.pickuptaxi.core.backend

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.taxi.core.backend.V39BackendException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A killed process must authenticate with the server before handling private background pushes. */
object BackendSessionRestorer {
    private const val REJECTED_BACKOFF_MS = 10L * 60_000L
    private val mutex = Mutex()

    @Volatile private var lastRejectedFingerprint: String = ""
    @Volatile private var lastRejectedUntilElapsedMs: Long = 0L

    @VisibleForTesting
    @Volatile
    internal var prefsProviderForTest: (() -> SharedPreferences)? = null

    @VisibleForTesting
    @Volatile
    internal var deviceIdProviderForTest: (() -> String)? = null

    @VisibleForTesting
    @Volatile
    internal var elapsedRealtimeProviderForTest: (() -> Long)? = null

    @VisibleForTesting
    @Volatile
    internal var onSessionReadyForTest: ((String) -> Unit)? = null

    fun clearBackoff() {
        lastRejectedFingerprint = ""
        lastRejectedUntilElapsedMs = 0L
    }

    private fun elapsedNow(): Long =
        elapsedRealtimeProviderForTest?.invoke() ?: SystemClock.elapsedRealtime()

    suspend fun restoreForBackground(): Boolean = mutex.withLock {
        if (SessionEventGate.isActive()) return@withLock true
        val prefs = prefsProviderForTest?.invoke()
            ?: AppwriteClient.appContext.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
        val (saved, deviceId, expected) = synchronized(SessionEventGate) {
            if (SessionEventGate.isActive()) return@withLock true
            val login = SecureLoginStore.read(prefs.getString("LOGGED_IN_PHONE", null)) ?: return@withLock false
            val device = deviceIdProviderForTest?.invoke()
                ?: DeviceIdentityStore.getOrCreate(AppwriteClient.appContext)
            if (device.isBlank()) return@withLock false
            Triple(login, device, SessionEventGate.generation())
        }

        val fingerprint = "${saved.phone}|${saved.proof.hashCode()}|$deviceId"
        val nowElapsed = elapsedNow()
        if (fingerprint == lastRejectedFingerprint && nowElapsed < lastRejectedUntilElapsedMs) {
            return@withLock false
        }

        try {
            val session = V39BackendSession.authenticateAndInstall(
                phone = saved.phone,
                passcodeProof = saved.proof,
                deviceId = deviceId,
                expectedLoginGeneration = expected,
                restoredStartedAt = saved.startedAt
            )
            clearBackoff()
            SessionEventGate.runIfCurrent(session.localSessionEpoch) {
                prefs.edit()
                    .putString("LOGGED_IN_PHONE", saved.phone)
                    .putString("LOGGED_IN_USER_ID", session.userId)
                    .putString("USER_ROLE", session.role)
                    .putBoolean("CALLME_CUSTOMER_MODE", session.role.equals("Customer", true))
                    .putString("CALLME_CUSTOMER_NAME", session.name)
                    .putString("DEVICE_ID", deviceId)
                    .putString("CALLME_CUSTOMER_DEVICE_ID", deviceId)
                    .commit()
                val sessionIdentity = session.userId.ifBlank { saved.phone }
                val readyHook = onSessionReadyForTest
                if (readyHook != null) {
                    readyHook(sessionIdentity)
                } else {
                    AppSyncCoordinator.markSessionReady(sessionIdentity)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is V39BackendException && error.code in setOf("AUTH_FAILED", "ACCOUNT_BANNED", "DEVICE_MISMATCH")) {
                // Never silently wipe SecureLoginStore in background (which turns a genuine
                // reason into a confusing "please re-login for security" error on next launch).
                // Back off background push retries in memory and let foreground restore verify.
                lastRejectedFingerprint = fingerprint
                lastRejectedUntilElapsedMs = elapsedNow() + REJECTED_BACKOFF_MS
            }
            // A concurrent foreground login can win; never clear that newer identity.
            SessionEventGate.isActive()
        }
    }

    @VisibleForTesting
    internal fun resetForTest() {
        clearBackoff()
        prefsProviderForTest = null
        deviceIdProviderForTest = null
        elapsedRealtimeProviderForTest = null
        onSessionReadyForTest = null
    }
}
