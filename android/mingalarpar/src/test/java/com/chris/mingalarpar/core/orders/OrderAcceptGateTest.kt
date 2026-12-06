package com.chris.mingalarpar.core.orders

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderAcceptGateTest {
    @Test
    fun acceptIsLockedBeforeTheSharedDeadline() {
        val status = OrderAcceptGate.statusFor(13_000L, 10_000L)
        assertFalse(status.ready)
        assertFalse(status.waitingForAudio)
        assertEquals(3_000L, status.remainingMs)
        assertEquals("3 sec စောင့်ပါ", status.buttonText())
    }

    @Test
    fun countdownUsesTheRemainingUniversalWindow() {
        val status = OrderAcceptGate.statusFor(4_000L, 1_500L)
        assertFalse(status.ready)
        assertEquals(2_500L, status.remainingMs)
        assertEquals("3 sec စောင့်ပါ", status.buttonText())
    }

    @Test
    fun gateRemainsReadyAfterDeadline() {
        assertTrue(OrderAcceptGate.statusFor(4_000L, 4_000L).ready)
    }
}
