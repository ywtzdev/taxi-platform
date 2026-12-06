package com.christayza.pickuptaxi.viewmodels.meter

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MeterTripStartGateTest {
    @Test fun oneAuthorizationAndCommitForRepeatedTap() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gate = MeterTripStartGate(owner)
            val response = CompletableDeferred<Unit>()
            var calls = 0; var commits = 0
            val task = gate.request({ calls++; response.await() }, { commits++; true }, { throw it })!!
            assertTrue(gate.isBusy)
            assertNull(gate.request({ calls++ }, { commits++; true }, { throw it }))
            assertEquals(1, calls); assertEquals(0, commits)
            response.complete(Unit)
            assertTrue(task.await()); assertEquals(1, calls); assertEquals(1, commits)
            assertFalse(gate.isBusy)
        } finally { owner.cancel() }
    }

    @Test fun uiWaiterCancellationDoesNotCancelOwnerStart() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gate = MeterTripStartGate(owner)
            val response = CompletableDeferred<Unit>()
            var commits = 0
            val task = gate.request({ response.await() }, { commits++; true }, { throw it })!!
            val uiWaiter = launch(start = CoroutineStart.UNDISPATCHED) { task.await() }
            uiWaiter.cancelAndJoin()
            assertFalse(task.isCancelled); assertFalse(task.isCompleted)
            response.complete(Unit)
            assertTrue(task.await()); assertEquals(1, commits)
        } finally { owner.cancel() }
    }

    @Test fun ownerCancellationPreventsCommit() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = MeterTripStartGate(owner)
        val response = CompletableDeferred<Unit>()
        var commits = 0; var errors = 0
        val task = gate.request({ response.await() }, { commits++; true }, { errors++ })!!
        owner.cancel(); task.join(); response.complete(Unit)
        assertTrue(task.isCancelled); assertEquals(0, commits); assertEquals(0, errors)
        assertFalse(gate.isBusy)
        assertNull(gate.request({}, { commits++; true }, { errors++ }))
    }

    @Test fun authorizationFailureNeverCommitsAndCanRetry() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gate = MeterTripStartGate(owner)
            var commits = 0; var errors = 0
            val failed = gate.request({ throw IllegalStateException("network fixture") }, { commits++; true }, { errors++ })!!
            assertFalse(failed.await()); assertEquals(0, commits); assertEquals(1, errors)
            assertFalse(gate.isBusy)
            assertTrue(gate.request({}, { commits++; true }, { errors++ })!!.await())
            assertEquals(1, commits)
        } finally { owner.cancel() }
    }

    @Test fun rejectedCommitDoesNotReportSuccessfulStart() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gate = MeterTripStartGate(owner)
            assertFalse(gate.request({}, { false }, { throw it })!!.await())
            assertFalse(gate.isBusy)
        } finally { owner.cancel() }
    }
}
