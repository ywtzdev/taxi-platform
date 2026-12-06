package com.chris.mingalarpar.feature.orders.domain

import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.core.domain.orderStatus
import com.taxi.core.core.error.toUserMessage
import com.taxi.core.core.logging.AppLog
import com.taxi.core.core.network.OperationExecutor
import com.taxi.core.core.network.OperationPolicies
import com.taxi.core.models.RideOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Single orchestration boundary for Android order lifecycle actions.
 * Concurrent taps for the same Order share one backend mutation.
 */
class OrderLifecycleUseCase(
    private val mutations: OrderMutationGateway,
    private val notifications: OrderNotificationGateway,
    private val backgroundScope: CoroutineScope = AppCoroutineScopes.io,
    private val singleFlight: KeyedSingleFlight = KeyedSingleFlight(AppCoroutineScopes.io),
    private val operations: OperationExecutor = OperationExecutor()
) {
    suspend fun accept(command: AcceptOrderCommand): OrderActionResult =
        singleFlight.run("order:accept:${command.orderId}") {
            operations.execute(OperationPolicies.CriticalMutation) {
                mutations.accept(command)
            }.getOrElse { error ->
                AppLog.e("OrderLifecycle", "Accept failed", error)
                OrderActionResult(
                    success = false,
                    message = error.toUserMessage("Order လက်ခံမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။")
                )
            }
        }

    suspend fun freeze(
        orderId: String,
        visibleOrderId: String,
        creatorPhone: String
    ): Boolean = singleFlight.run("order:freeze:$orderId") {
        val success = operations.execute(OperationPolicies.IdempotentMutation) {
            mutations.freeze(orderId)
        }.getOrElse { error ->
            AppLog.e("OrderLifecycle", "Freeze failed", error)
            false
        }
        if (success) {
            backgroundScope.launch {
                runCatching { notifications.publishFrozen(visibleOrderId, creatorPhone) }
                    .onFailure { AppLog.e("OrderLifecycle", "Frozen notification failed", it) }
            }
        }
        success
    }

    suspend fun cancel(
        order: RideOrder,
        cancelerName: String,
        cancelerPhone: String
    ): Boolean = singleFlight.run("order:cancel:${order.id}") {
        if (order.orderStatus in setOf(OrderStatus.ACCEPTED, OrderStatus.IN_PROGRESS)) {
            backgroundScope.launch {
                runCatching { notifications.publishCancellationNotice(order, cancelerName) }
                    .onFailure { AppLog.e("OrderLifecycle", "Cancellation notice failed", it) }
            }
        }

        // Cancellation can move money on the current backend, so it is never auto-retried.
        val success = operations.execute(OperationPolicies.CriticalMutation) {
            mutations.cancelWithFees(order.id)
        }.getOrElse { error ->
            AppLog.e("OrderLifecycle", "Cancellation failed", error)
            false
        }
        if (success) {
            backgroundScope.launch {
                runCatching {
                    notifications.publishCancelledPush(order, cancelerName, cancelerPhone)
                }.onFailure { AppLog.e("OrderLifecycle", "Cancellation push failed", it) }
            }
        }
        success
    }

    suspend fun complete(orderId: String, finalCost: Int): Boolean =
        singleFlight.run("order:complete:$orderId") {
            operations.execute(OperationPolicies.IdempotentMutation) {
                mutations.complete(orderId, finalCost)
            }.getOrElse { error ->
                AppLog.e("OrderLifecycle", "Completion failed", error)
                false
            }
        }

    suspend fun markDistanceThreshold(orderId: String): Boolean =
        singleFlight.run("order:distance-threshold:$orderId") {
            operations.execute(OperationPolicies.IdempotentMutation) {
                mutations.markDistanceThreshold(orderId)
            }.getOrElse { error ->
                AppLog.e("OrderLifecycle", "Distance threshold failed", error)
                false
            }
        }
}
