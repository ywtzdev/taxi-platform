package com.chris.mingalarpar.feature.orders.domain

import com.taxi.core.models.RideOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderLifecycleUseCaseTest {
    @Test
    fun acceptDelegatesToMutationGateway() = runBlocking {
        val mutations = FakeMutations()
        val useCase = OrderLifecycleUseCase(
            mutations,
            FakeNotifications(),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        val result = useCase.accept(AcceptOrderCommand("order-1", "09", "u1", "D", "C"))
        assertTrue(result.success)
        assertEquals("order-1", mutations.acceptedOrderId)
    }

    @Test
    fun duplicateAcceptCallsShareOneMutation() = runBlocking {
        val mutations = FakeMutations(acceptDelayMs = 80)
        val useCase = OrderLifecycleUseCase(
            mutations,
            FakeNotifications(),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        val command = AcceptOrderCommand("order-1", "09", "u1", "D", "C")

        val first = async { useCase.accept(command) }
        val second = async { useCase.accept(command) }

        assertTrue(first.await().success)
        assertTrue(second.await().success)
        assertEquals(1, mutations.acceptCalls.get())
    }

    @Test
    fun completeClampsAtRepositoryBoundaryContract() = runBlocking {
        val mutations = FakeMutations()
        val useCase = OrderLifecycleUseCase(
            mutations,
            FakeNotifications(),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        assertTrue(useCase.complete("order-2", 15000))
        assertEquals(15000, mutations.completedCost)
    }

    private class FakeMutations(
        private val acceptDelayMs: Long = 0L
    ) : OrderMutationGateway {
        var acceptedOrderId = ""
        var completedCost = 0
        val acceptCalls = AtomicInteger(0)
        override suspend fun accept(command: AcceptOrderCommand): OrderActionResult {
            acceptCalls.incrementAndGet()
            if (acceptDelayMs > 0) delay(acceptDelayMs)
            acceptedOrderId = command.orderId
            return OrderActionResult(true)
        }
        override suspend fun updateStatus(orderId: String, newStatus: String) = true
        override suspend fun freeze(orderId: String) = true
        override suspend fun cancelWithFees(orderId: String) = true
        override suspend fun markDistanceThreshold(orderId: String) = true
        override suspend fun complete(orderId: String, finalCost: Int): Boolean {
            completedCost = finalCost
            return true
        }
    }

    private class FakeNotifications : OrderNotificationGateway {
        override suspend fun publishFrozen(visibleOrderId: String, creatorPhone: String) = Unit
        override suspend fun publishCancellationNotice(order: RideOrder, cancelerName: String) = Unit
        override suspend fun publishCancelledPush(order: RideOrder, cancelerName: String, cancelerPhone: String) = Unit
    }
}
