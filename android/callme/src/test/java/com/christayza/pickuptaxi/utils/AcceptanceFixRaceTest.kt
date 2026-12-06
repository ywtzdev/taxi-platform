package com.christayza.pickuptaxi.utils

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AcceptanceFixRaceTest {
    @Test fun deviceFixDoesNotWaitForBlockedPresenceRead() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = AtomicBoolean(false)
        val fix = withTimeout(1_000L) {
            firstUsableAcceptanceFix(1_000L, listOf(
                { try { started.complete(Unit); awaitCancellation() } finally { stopped.set(true) } },
                { started.await(); "device-fix" }
            ))
        }
        assertEquals("device-fix", fix)
        assertTrue(stopped.get())
    }
    @Test fun nullPresenceDoesNotEndDeviceAcquisition() = runBlocking {
        val gate = CompletableDeferred<String>()
        val result = async { firstUsableAcceptanceFix(1_000L, listOf({ null }, { gate.await() })) }
        gate.complete("gps")
        assertEquals("gps", result.await())
    }
    @Test fun freshPresenceCanWinWhenDevicePermissionFails() = runBlocking {
        assertEquals("presence", firstUsableAcceptanceFix(1_000L, listOf(
            { throw IllegalStateException("permission") }, { "presence" }
        )))
    }
    @Test fun emptySourcesReturnUnavailable() = runBlocking {
        assertNull(firstUsableAcceptanceFix<String>(1_000L, listOf({ null }, { null })))
    }
    @Test fun timeoutCancelsAllSources() = runBlocking {
        val stopped = AtomicBoolean(false)
        val result = firstUsableAcceptanceFix<String>(10L, listOf({
            try { awaitCancellation() } finally { stopped.set(true) }
        }))
        assertNull(result)
        assertTrue(stopped.get())
    }
    @Test fun parentCancellationStopsSources() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = AtomicBoolean(false)
        val result = async { firstUsableAcceptanceFix<String>(30_000L, listOf({
            try { started.complete(Unit); awaitCancellation() } finally { stopped.set(true) }
        })) }
        started.await(); result.cancel(); result.join()
        assertTrue(result.isCancelled)
        assertTrue(stopped.get())
    }
}
