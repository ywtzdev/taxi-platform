package com.chris.mingalarpar.repository

import java.util.concurrent.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class UserIdAllocatorBatchRegressionTest {
    private class FakeStore : UserIdAllocationStore {
        val reservations = mutableSetOf<String>()
        val users = mutableSetOf<String>()
        val attempts = mutableListOf<String>()
        var lateUser: String? = null
        var reserveFailure: Throwable? = null
        var readFailure: Throwable? = null
        override suspend fun reservedIds(): Set<String> {
            readFailure?.let { throw it }
            val snapshot = reservations.toSet()
            yield()
            return snapshot
        }
        override suspend fun usedIds(): Set<String> = users.toSet()
        override suspend fun reserve(userId: String): Boolean {
            reserveFailure?.let { throw it }
            attempts.add(userId)
            return reservations.add(userId)
        }
        override suspend fun userExists(userId: String): Boolean = userId in users || userId == lateUser
    }

    @Test fun formatsAndBounds() {
        assertEquals("0001", UserIdAllocator.formatUserId(1))
        assertEquals("9999", UserIdAllocator.formatUserId(9_999))
        assertThrows(IllegalArgumentException::class.java) { UserIdAllocator.formatUserId(0) }
        assertThrows(IllegalArgumentException::class.java) { UserIdAllocator.formatUserId(10_000) }
    }

    @Test fun skips142ReservationsWithout142MutationAttempts() = runBlocking {
        val store = FakeStore()
        store.reservations.addAll((1..142).map { UserIdAllocator.formatUserId(it) })
        assertEquals("0143", allocateUserId(store))
        assertEquals(listOf("0143"), store.attempts)
        assertEquals(143, store.reservations.size)
    }

    @Test fun respectsHolesUsedIdsAndLegacyAccounts() = runBlocking {
        val store = FakeStore()
        store.reservations.addAll(listOf("0001", "0003"))
        store.users.addAll(listOf("0000", "0002", "00001"))
        assertEquals("0004", allocateUserId(store))
        assertTrue("00001" in store.users)
    }

    @Test fun concurrentCallersReceiveDistinctIds() = runBlocking {
        val store = FakeStore()
        val ids = listOf(async { allocateUserId(store) }, async { allocateUserId(store) }).awaitAll()
        assertEquals(setOf("0001", "0002"), ids.toSet())
    }

    @Test fun lateLegacyUserIsSkippedAndReservationRetained() = runBlocking {
        val store = FakeStore()
        store.lateUser = "0001"
        assertEquals("0002", allocateUserId(store))
        assertEquals(setOf("0001", "0002"), store.reservations)
    }

    @Test fun readFailureCannotAllocate() {
        val store = FakeStore()
        store.readFailure = IllegalStateException("read denied")
        assertThrows(IllegalStateException::class.java) { runBlocking { allocateUserId(store) } }
        assertTrue(store.reservations.isEmpty())
    }

    @Test fun permissionFailureIsNotAReservationCollision() {
        val store = FakeStore()
        store.reserveFailure = IllegalStateException("403")
        assertThrows(IllegalStateException::class.java) { runBlocking { allocateUserId(store) } }
        assertTrue(store.reservations.isEmpty())
    }

    @Test fun cancellationIsPropagated() {
        val store = FakeStore()
        store.reserveFailure = CancellationException("cancelled")
        assertThrows(CancellationException::class.java) { runBlocking { allocateUserId(store) } }
        assertTrue(store.reservations.isEmpty())
    }

    @Test fun exhaustionDoesNotRewriteReservations() {
        val store = FakeStore()
        store.reservations.addAll((1..9_999).map { UserIdAllocator.formatUserId(it) })
        assertThrows(IllegalStateException::class.java) { runBlocking { allocateUserId(store) } }
        assertTrue(store.attempts.isEmpty())
    }

    @Test fun usesLowestHoleWithoutRenumberingExistingUsers() = runBlocking {
        val store = FakeStore()
        store.reservations.addAll(listOf("0001", "0002", "0004", "9999"))
        store.users.addAll(listOf("0000", "0001", "0002", "0004", "00144", "00145"))
        val originalUsers = store.users.toSet()
        assertEquals("0003", allocateUserId(store))
        assertEquals(originalUsers, store.users)
    }

    @Test fun multipleConcurrentAllocationsKeepEveryReservationUnique() = runBlocking {
        val store = FakeStore()
        val ids = (1..64).map { async { allocateUserId(store) } }.awaitAll()
        assertEquals(64, ids.toSet().size)
        assertEquals((1..64).map { UserIdAllocator.formatUserId(it) }.toSet(), ids.toSet())
        assertEquals(ids.toSet(), store.reservations)
    }

    @Test fun lastFourDigitIdIsStillAllocatable() = runBlocking {
        val store = FakeStore()
        store.reservations.addAll((1..9_998).map { UserIdAllocator.formatUserId(it) })
        assertEquals("9999", allocateUserId(store))
        assertEquals(listOf("9999"), store.attempts)
    }

    @Test fun failedNetworkReservationDoesNotTryAnotherId() {
        val store = FakeStore()
        store.reserveFailure = java.io.IOException("offline")
        assertThrows(java.io.IOException::class.java) { runBlocking { allocateUserId(store) } }
        assertTrue(store.attempts.isEmpty())
        assertTrue(store.reservations.isEmpty())
    }
}
