package com.christayza.pickuptaxi.core.concurrency

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import com.taxi.core.core.concurrency.KeyedSingleFlight

class KeyedSingleFlightTest {
    @Test
    fun sameKeySharesOneExecution() = runBlocking {
        val executions = AtomicInteger(0)
        val gate = KeyedSingleFlight(CoroutineScope(SupervisorJob() + Dispatchers.Default))

        val first = async {
            gate.run("accept:order-1") {
                executions.incrementAndGet()
                delay(80)
                "ok"
            }
        }
        val second = async {
            gate.run("accept:order-1") {
                executions.incrementAndGet()
                "duplicate"
            }
        }

        assertEquals("ok", first.await())
        assertEquals("ok", second.await())
        assertEquals(1, executions.get())
    }

    @Test
    fun differentKeysCanRunSeparately() = runBlocking {
        val executions = AtomicInteger(0)
        val gate = KeyedSingleFlight(CoroutineScope(SupervisorJob() + Dispatchers.Default))

        val a = async { gate.run("a") { executions.incrementAndGet() } }
        val b = async { gate.run("b") { executions.incrementAndGet() } }
        a.await(); b.await()

        assertEquals(2, executions.get())
    }
}
