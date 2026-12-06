package com.taxi.core.feature.ticker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TickerBannerControllerTest {

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10)
        }
        assertTrue("Condition timed out", predicate())
    }

    @Test
    fun restoresCacheOnColdStartIncludingOffAndKeepsCacheOnFetchError() = runBlocking {
        var storedJson: String? = TickerBannerPolicy.toCacheJson(
            TickerBannerState(enabled = true, text = "Cached notice", version = 4, updatedBy = "0000")
        )
        val isForeground = MutableStateFlow(false)
        val netVer = MutableStateFlow(0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = TickerBannerController(
                scope = scope,
                readCache = { storedJson },
                writeCache = { storedJson = it },
                fetchRemote = { throw RuntimeException("offline") },
                isForegroundFlow = isForeground,
                networkAvailableVersionFlow = netVer,
                pollIntervalMs = 50L
            )
            controller.start()
            // Cache restored synchronously before remote fetch even completes
            assertEquals("Cached notice", controller.state.value.text)
            assertTrue(TickerBannerPolicy.isVisible(controller.state.value))

            // Error keeps cached state
            controller.refreshNow()
            assertEquals("Cached notice", controller.state.value.text)
            assertEquals(4L, controller.state.value.version)

            // Applying Off caches Off too so Off stays off offline
            val offState = TickerBannerState(enabled = false, text = "Cached notice", version = 5, updatedBy = "0001")
            assertTrue(controller.applyServerState(offState))
            assertFalse(TickerBannerPolicy.isVisible(controller.state.value))

            val restoredOff = TickerBannerPolicy.fromCacheJson(storedJson)
            assertEquals(offState, restoredOff)
            controller.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun ignoresStaleLowerVersionPayloadsFromPollAndRealtime() = runBlocking {
        var storedJson: String? = null
        val isForeground = MutableStateFlow(false)
        val netVer = MutableStateFlow(0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var remoteState = TickerBannerState(enabled = true, text = "v5 live", version = 5)
            val controller = TickerBannerController(
                scope = scope,
                readCache = { storedJson },
                writeCache = { storedJson = it },
                fetchRemote = { remoteState },
                isForegroundFlow = isForeground,
                networkAvailableVersionFlow = netVer,
                pollIntervalMs = 1_000L
            )
            controller.start()
            waitUntil { controller.state.value.version == 5L }

            // Stale realtime payload with lower version is rejected
            assertFalse(
                controller.onRealtimePayload(
                    mapOf("\$id" to "global", "enabled" to false, "text" to "v4 stale", "version" to 4)
                )
            )
            assertEquals(5L, controller.state.value.version)
            assertEquals("v5 live", controller.state.value.text)

            // Stale poll response with lower version is rejected
            remoteState = TickerBannerState(enabled = false, text = "v3 stale", version = 3)
            controller.refreshNow()
            assertEquals(5L, controller.state.value.version)
            assertEquals("v5 live", controller.state.value.text)

            // Newer realtime payload is accepted and cached
            assertTrue(
                controller.onRealtimePayload(
                    mapOf("\$id" to "global", "enabled" to true, "text" to "v6 instant", "version" to 6, "updatedBy" to "0001")
                )
            )
            assertEquals(6L, controller.state.value.version)
            assertEquals("v6 instant", controller.state.value.text)
            assertEquals(6L, TickerBannerPolicy.fromCacheJson(storedJson)?.version)
            controller.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pollingStartsOnForegroundStopsOnBackgroundAndWakesOnNetworkAvailable() = runBlocking {
        val fetches = AtomicInteger(0)
        val isForeground = MutableStateFlow(false)
        val netVer = MutableStateFlow(0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = TickerBannerController(
                scope = scope,
                readCache = { null },
                writeCache = { },
                fetchRemote = {
                    val n = fetches.incrementAndGet()
                    TickerBannerState(enabled = true, text = "fetch-$n", version = n.toLong())
                },
                isForegroundFlow = isForeground,
                networkAvailableVersionFlow = netVer,
                pollIntervalMs = 40L
            )
            controller.start()
            waitUntil { fetches.get() >= 1 }
            // Still in background -> polling MUST NOT be active
            assertFalse(controller.isPollingActive())
            val countInBackground = fetches.get()
            delay(120)
            assertEquals(countInBackground, fetches.get())

            // Network available triggers immediate fetch even while background / signed out
            netVer.value = 1L
            waitUntil { fetches.get() > countInBackground }

            // Foreground entry starts polling loop
            isForeground.value = true
            waitUntil { controller.isPollingActive() }
            val beforePoll = fetches.get()
            waitUntil { fetches.get() >= beforePoll + 2 }

            // Background immediately stops polling
            isForeground.value = false
            waitUntil { !controller.isPollingActive() }
            delay(30)
            val afterStop = fetches.get()
            delay(120)
            assertEquals(afterStop, fetches.get())
            controller.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cacheWriteCompletesBeforeNewStateVersionIsPublished() = runBlocking {
        var cachedJson: String? = null
        var stateVersionAtCacheWrite = -1L
        val isForeground = MutableStateFlow(false)
        val netVer = MutableStateFlow(0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            lateinit var orderedController: TickerBannerController
            orderedController = TickerBannerController(
                scope = scope,
                readCache = { cachedJson },
                writeCache = { json ->
                    stateVersionAtCacheWrite = orderedController.state.value.version
                    cachedJson = json
                },
                fetchRemote = { TickerBannerState(enabled = true, text = "v3", version = 3L) },
                isForegroundFlow = isForeground,
                networkAvailableVersionFlow = netVer
            )
            assertTrue(orderedController.applyServerState(TickerBannerState(enabled = true, text = "v3", version = 3L)))
            assertEquals(0L, stateVersionAtCacheWrite)
            assertEquals(3L, orderedController.state.value.version)
            assertEquals(3L, TickerBannerPolicy.fromCacheJson(cachedJson)?.version)
        } finally {
            scope.cancel()
        }
    }
}
