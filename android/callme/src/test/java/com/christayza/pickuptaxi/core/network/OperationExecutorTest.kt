package com.christayza.pickuptaxi.core.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.network.OperationPolicy
import com.taxi.core.core.network.OperationExecutor

class OperationExecutorTest {
    @Test
    fun retryableFailureUsesConfiguredAttempts() = runBlocking {
        val count = AtomicInteger(0)
        val result = OperationExecutor().execute(
            OperationPolicy(timeoutMs = 1_000, maxAttempts = 3, initialDelayMs = 0)
        ) {
            if (count.incrementAndGet() < 3) throw IOException("network")
            "ok"
        }

        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull())
        assertEquals(3, count.get())
    }

    @Test
    fun validationFailureIsNotRetried() = runBlocking {
        val count = AtomicInteger(0)
        val result = OperationExecutor().execute(
            OperationPolicy(timeoutMs = 1_000, maxAttempts = 3, initialDelayMs = 0)
        ) {
            count.incrementAndGet()
            throw IllegalArgumentException("invalid")
        }

        assertTrue(result.isFailure)
        assertEquals(1, count.get())
    }
}
