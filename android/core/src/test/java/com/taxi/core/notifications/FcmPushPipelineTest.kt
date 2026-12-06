package com.taxi.core.notifications

import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H3: verifies killed-state FCM pipeline step ordering, timeout budget protection, and strict
 * acceptsPush / session-epoch fencing before dispatching overlay + order sound.
 */
class FcmPushPipelineTest {

    @Test
    fun killedStateRunsInitThenRestoreThenAcceptsThenDispatchInExactOrder() {
        val steps = mutableListOf<String>()
        var active = false
        var now = 1_000L
        var reported: FcmPushPipeline.Result? = null

        val result = FcmPushPipeline.execute(
            restoreTimeoutMs = 5_000L,
            budgetMs = 10_000L,
            clockMs = { now },
            initSessionGate = {
                steps += "init"
                now += 5L
            },
            isSessionActive = { active },
            restoreForBackground = {
                steps += "restore"
                now += 320L
                active = true
                true
            },
            acceptsPush = {
                steps += "accepts"
                now += 2L
                active
            },
            currentEpoch = { if (active) "epoch-1" else null },
            runIfCurrent = { epoch, block ->
                steps += "runIfCurrent:$epoch"
                if (epoch == "epoch-1") {
                    block()
                    true
                } else {
                    false
                }
            },
            dispatch = {
                steps += "dispatch"
                now += 18L
            },
            onTimings = { reported = it }
        )

        assertEquals(listOf("init", "restore", "accepts", "runIfCurrent:epoch-1", "dispatch"), steps)
        assertEquals(FcmPushPipeline.RestoreOutcome.RESTORED, result.restoreOutcome)
        assertTrue(result.accepted)
        assertTrue(result.dispatched)
        assertTrue(result.withinBudget)
        assertEquals(5L, result.initMs)
        assertEquals(320L, result.restoreMs)
        assertEquals(2L, result.acceptsMs)
        assertEquals(18L, result.dispatchMs)
        assertEquals(345L, result.totalMs)
        assertEquals(result, reported)
    }

    @Test
    fun alreadyActiveSessionSkipsRestoreAndDispatches() {
        val steps = mutableListOf<String>()

        val result = FcmPushPipeline.execute(
            initSessionGate = { steps += "init" },
            isSessionActive = { true },
            restoreForBackground = {
                steps += "restore"
                true
            },
            acceptsPush = {
                steps += "accepts"
                true
            },
            currentEpoch = { "epoch-live" },
            runIfCurrent = { _, block ->
                block()
                true
            },
            dispatch = { steps += "dispatch" }
        )

        assertEquals(listOf("init", "accepts", "dispatch"), steps)
        assertEquals(FcmPushPipeline.RestoreOutcome.ALREADY_ACTIVE, result.restoreOutcome)
        assertTrue(result.accepted)
        assertTrue(result.dispatched)
        assertTrue(result.withinBudget)
    }

    @Test
    fun restoreTimeoutWithinBudgetDropsPushWithoutDispatch() {
        val steps = mutableListOf<String>()
        var active = false

        val result = FcmPushPipeline.execute(
            restoreTimeoutMs = 100L,
            budgetMs = 2_000L,
            initSessionGate = { steps += "init" },
            isSessionActive = { active },
            restoreForBackground = {
                steps += "restore_start"
                delay(5_000L)
                active = true
                true
            },
            acceptsPush = {
                steps += "accepts"
                active
            },
            currentEpoch = { if (active) "epoch-timeout" else null },
            runIfCurrent = { _, block ->
                steps += "runIfCurrent"
                block()
                true
            },
            dispatch = { steps += "dispatch" }
        )

        assertEquals(listOf("init", "restore_start", "accepts"), steps)
        assertEquals(FcmPushPipeline.RestoreOutcome.TIMEOUT, result.restoreOutcome)
        assertFalse(result.accepted)
        assertFalse(result.dispatched)
        assertTrue("Timeout path must finish well within FCM budget (was ${result.totalMs}ms)", result.withinBudget)
        assertTrue("Timeout should return well before the stalled 5s call", result.totalMs < 1_500L)
    }

    @Test
    fun strictAcceptsPushRejectionPreventsDispatchEvenAfterRestore() {
        val steps = mutableListOf<String>()
        var active = false

        val result = FcmPushPipeline.execute(
            initSessionGate = { steps += "init" },
            isSessionActive = { active },
            restoreForBackground = {
                steps += "restore"
                active = true
                true
            },
            acceptsPush = {
                steps += "accepts"
                false
            },
            currentEpoch = { "epoch-2" },
            runIfCurrent = { _, block ->
                steps += "runIfCurrent"
                block()
                true
            },
            dispatch = { steps += "dispatch" }
        )

        assertEquals(listOf("init", "restore", "accepts"), steps)
        assertEquals(FcmPushPipeline.RestoreOutcome.RESTORED, result.restoreOutcome)
        assertFalse(result.accepted)
        assertFalse(result.dispatched)
    }

    @Test
    fun epochInvalidatedBeforeDispatchSkipsDelivery() {
        var dispatchCalled = false

        val result = FcmPushPipeline.execute(
            initSessionGate = {},
            isSessionActive = { true },
            restoreForBackground = { true },
            acceptsPush = { true },
            currentEpoch = { "epoch-stale" },
            runIfCurrent = { _, _ -> false },
            dispatch = { dispatchCalled = true }
        )

        assertTrue(result.accepted)
        assertFalse(result.dispatched)
        assertFalse(dispatchCalled)
    }
}
