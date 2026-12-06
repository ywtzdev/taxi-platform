package com.christayza.pickuptaxi.core.orders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderAcceptGateTest {
    @Test
    fun firstWindowExpiresAfterThreeSecondsWithoutAudioCompletion() {
        val now = 10_000L
        val locked = OrderAcceptGate.statusFor(now + 3_000L, now)

        org.junit.Assert.assertEquals(false, locked.ready)
        org.junit.Assert.assertEquals(false, locked.waitingForAudio)
        org.junit.Assert.assertEquals(3_000L, locked.remainingMs)

        val ready = OrderAcceptGate.statusFor(now + 3_000L, now + 3_000L)
        org.junit.Assert.assertEquals(true, ready.ready)
        org.junit.Assert.assertEquals(false, ready.waitingForAudio)
        org.junit.Assert.assertEquals(0L, ready.remainingMs)
    }

    @Test
    fun postAudioDelayCountsDownForThreeSeconds() {
        val status = OrderAcceptGate.statusFor(4_000L, 1_500L)
        assertFalse(status.ready)
        assertFalse(status.waitingForAudio)
        assertEquals(2_500L, status.remainingMs)
    }

    @Test
    fun gateUnlocksAfterDeadline() {
        assertTrue(OrderAcceptGate.statusFor(4_000L, 4_000L).ready)
    }
}
