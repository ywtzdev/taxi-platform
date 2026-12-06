package com.taxi.core.repository

import android.util.Log
import com.taxi.core.backend.Backend
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.sync.Sync
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 *
 * Active Users are distinct logged-in users with a recent foreground heartbeat.
 * This is intentionally separate from GPS-based Active Taxis.
 */
object ActiveUserPresenceRepository {
    private const val TAG = "ActiveUserPresence"
    private const val FOREGROUND_HEARTBEAT_MS = 5 * 60 * 1000L

    private val started = AtomicBoolean(false)
    private val refreshMutex = Mutex()

    private val _activeUsersCount = MutableStateFlow(0)
    val activeUsersCount: StateFlow<Int> = _activeUsersCount.asStateFlow()

    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) return

        AppCoroutineScopes.application.launch {
            Sync.isForeground.collectLatest { foreground ->
                if (!foreground) return@collectLatest

                while (true) {
                    refreshNow()
                    delay(FOREGROUND_HEARTBEAT_MS)
                }
            }
        }
    }

    suspend fun refreshNow() {
        refreshMutex.withLock {
            if (!Backend.isConfigured()) {
                _activeUsersCount.value = 0
                return
            }

            runCatching {
                Backend.call("ACTIVE_USERS")
            }.onSuccess { result ->
                _activeUsersCount.value = result.optInt("activeUsers", 0).coerceAtLeast(0)
            }.onFailure { error ->
                Log.w(TAG, "Active Users refresh failed: ${error.message}")
            }
        }
    }

    /**
     * Immediately clears the local display on logout.
     * Server truth is revoked by Backend.logout().
     */
    fun clearLocal() {
        _activeUsersCount.value = 0
    }

}
