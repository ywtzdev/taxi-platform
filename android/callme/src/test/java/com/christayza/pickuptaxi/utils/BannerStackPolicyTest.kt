package com.christayza.pickuptaxi.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BannerStackPolicyTest {

    @Test
    fun realAndFakeOrderMessagesStackWithoutOverwriting() {
        var stack = emptyList<BannerStackItem>()
        stack = BannerStackPolicy.enqueue(
            current = stack,
            rawMessage = "Order-M001 ကို User ID 0012 မှ ကောက်ယူသွားပါပြီ။",
            nowMs = 1_000L,
            nextId = 1L,
            ttlMs = 5_000L
        )
        stack = BannerStackPolicy.enqueue(
            current = stack,
            rawMessage = "OrderIDApp-M005 ကို userID 0008 မှ ကောက်ယူသွားပါပြီ။",
            nowMs = 2_000L,
            nextId = 2L,
            ttlMs = 5_000L
        )

        assertEquals(2, stack.size)
        assertEquals(1L, stack[0].id)
        assertEquals(2L, stack[1].id)
        assertEquals(6_000L, stack[0].expiresAtMs)
        assertEquals(7_000L, stack[1].expiresAtMs)
    }

    @Test
    fun eachBannerExpiresIndependentlyInStackOrder() {
        var stack = emptyList<BannerStackItem>()
        stack = BannerStackPolicy.enqueue(stack, "Real order message", nowMs = 1_000L, nextId = 1L, ttlMs = 5_000L)
        stack = BannerStackPolicy.enqueue(stack, "Fake order message", nowMs = 3_000L, nextId = 2L, ttlMs = 5_000L)

        assertEquals(3_000L, BannerStackPolicy.nextExpiryDelayMs(stack, nowMs = 3_000L))

        val afterFirstExpires = BannerStackPolicy.pruneExpired(stack, nowMs = 6_000L)
        assertEquals(1, afterFirstExpires.size)
        assertEquals("Fake order message", afterFirstExpires[0].message)
        assertEquals(2_000L, BannerStackPolicy.nextExpiryDelayMs(afterFirstExpires, nowMs = 6_000L))

        val afterAllExpire = BannerStackPolicy.pruneExpired(afterFirstExpires, nowMs = 8_000L)
        assertEquals(0, afterAllExpire.size)
        assertNull(BannerStackPolicy.nextExpiryDelayMs(afterAllExpire, nowMs = 8_000L))
    }

    @Test
    fun identicalActiveMessageRefreshesExpiryInsteadOfDuplicating() {
        var stack = emptyList<BannerStackItem>()
        stack = BannerStackPolicy.enqueue(stack, "OrderIDApp-M001 accepted", nowMs = 1_000L, nextId = 1L, ttlMs = 5_000L)
        stack = BannerStackPolicy.enqueue(stack, "  OrderIDApp-M001 accepted  ", nowMs = 3_000L, nextId = 2L, ttlMs = 5_000L)

        assertEquals(1, stack.size)
        assertEquals(1L, stack[0].id)
        assertEquals(8_000L, stack[0].expiresAtMs)
    }

    @Test
    fun stackCapsAtMaxVisibleAndIgnoresBlankMessages() {
        var stack = emptyList<BannerStackItem>()
        for (i in 1..6) {
            stack = BannerStackPolicy.enqueue(stack, "Msg $i", nowMs = i * 100L, nextId = i.toLong(), ttlMs = 5_000L)
        }
        stack = BannerStackPolicy.enqueue(stack, "   ", nowMs = 700L, nextId = 7L, ttlMs = 5_000L)

        assertEquals(BannerStackPolicy.MAX_VISIBLE, stack.size)
        assertEquals(listOf("Msg 3", "Msg 4", "Msg 5", "Msg 6"), stack.map { it.message })
    }
}
