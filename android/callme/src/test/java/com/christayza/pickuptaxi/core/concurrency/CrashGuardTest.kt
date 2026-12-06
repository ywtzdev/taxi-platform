package com.christayza.pickuptaxi.core.concurrency

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.CrashGuard

class CrashGuardTest {
    @Test fun recoversFromAFailureAndKeepsTheResultOtherwise() {
        assertEquals(42, CrashGuard.run("test") { 42 })
        assertNull(CrashGuard.run<Int>("test") { error("boom") })
    }

    @Test fun cancellationIsNotSwallowed() {
        assertThrows(CancellationException::class.java) { CrashGuard.run("test") { throw CancellationException("stop") } }
    }

    @Test fun aGuardedCoroutineFailureDoesNotEscapeAndSiblingsKeepRunning() = runBlocking {
        var escaped: Throwable? = null
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, t -> escaped = t }
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + AppCoroutineScopes.guard)
            scope.launch { error("boom") }.join()
            var siblingRan = false
            scope.launch { siblingRan = true }.join()
            assertTrue(siblingRan)
            assertNull(escaped)
        } finally { Thread.setDefaultUncaughtExceptionHandler(previous) }
    }
}
