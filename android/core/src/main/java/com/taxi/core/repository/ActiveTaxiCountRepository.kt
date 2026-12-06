package com.taxi.core.repository

import com.taxi.core.backend.Backend
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.sync.Sync
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.awaitClose

/**
 * Fleet size for the driver meter screen. The server counts fresh driver locations (same rule as the
 * staff fleet map) and caches it for 15 s; drivers no longer receive every other driver's GPS write.
 */
object ActiveTaxiCountRepository {
    private const val REFRESH_MS = 30_000L

    val count: StateFlow<Int> = callbackFlow {
        val job = launch {
            while (isActive) {
                if (Sync.isForeground.value && Backend.isConfigured()) {
                    runCatching { Backend.call("ACTIVE_TAXIS_COUNT") }
                        .onSuccess { trySend(it.optInt("count", 0).coerceAtLeast(0)) }
                }
                delay(REFRESH_MS)
            }
        }
        awaitClose { job.cancel() }
    }.stateIn(AppCoroutineScopes.io, SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L), 0)
}
