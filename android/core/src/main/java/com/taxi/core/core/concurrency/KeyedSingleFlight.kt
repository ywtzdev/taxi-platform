package com.taxi.core.core.concurrency

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Coalesces concurrent operations that share the same key.
 *
 * A second Accept/Finish/Approve tap awaits the already-running operation
 * instead of creating another backend mutation.
 *
 */
class KeyedSingleFlight(
    private val scope: CoroutineScope = AppCoroutineScopes.application
) {
    private val inFlight = ConcurrentHashMap<String, Deferred<Any?>>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> run(key: String, block: suspend () -> T): T {
        require(key.isNotBlank()) { "Single-flight key must not be blank" }

        val candidate = scope.async(start = CoroutineStart.LAZY) { block() as Any? }
        val existing = inFlight.putIfAbsent(key, candidate)
        val selected = existing ?: candidate.also(Deferred<Any?>::start)

        return try {
            selected.await() as T
        } finally {
            if (existing == null) {
                inFlight.remove(key, candidate)
            }
        }
    }

    fun isRunning(key: String): Boolean = inFlight[key]?.isActive == true

    fun activeCount(): Int = inFlight.values.count(Deferred<Any?>::isActive)
}
