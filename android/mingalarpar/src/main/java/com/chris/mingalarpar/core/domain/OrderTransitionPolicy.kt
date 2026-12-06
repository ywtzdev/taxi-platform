package com.chris.mingalarpar.core.domain

import com.taxi.core.core.domain.OrderStatus

/**
 * Testable Android-side order lifecycle rules.
 *
 * This does not change Appwrite wire values or perform server authorization.
 * Server-side atomic transition enforcement remains a later backend phase.
 *
 */
object OrderTransitionPolicy {
    fun canTransition(from: OrderStatus, to: OrderStatus): Boolean {
        if (from == to) return true // idempotent retry
        if (from == OrderStatus.FROZEN && to == OrderStatus.TRANSFERRED) return true // explicit server-authorized handoff
        if (from.isTerminal) return false
        if (from == OrderStatus.UNKNOWN) return to != OrderStatus.UNKNOWN

        return when (from) {
            OrderStatus.PENDING,
            OrderStatus.AVAILABLE,
            OrderStatus.ACTIVE,
            OrderStatus.NEW -> to in setOf(
                OrderStatus.ACCEPTED,
                OrderStatus.ASSIGNED,
                OrderStatus.TRANSFERRED,
                OrderStatus.FROZEN,
                OrderStatus.CANCELLED
            )

            OrderStatus.ACCEPTED,
            OrderStatus.ASSIGNED -> to in setOf(
                OrderStatus.IN_PROGRESS,
                OrderStatus.DRIVING,
                OrderStatus.STARTED,
                OrderStatus.COMPLETED,
                OrderStatus.CANCELLED,
                OrderStatus.FROZEN
            )

            OrderStatus.IN_PROGRESS,
            OrderStatus.DRIVING,
            OrderStatus.STARTED -> to in setOf(
                OrderStatus.COMPLETED,
                OrderStatus.CANCELLED,
                OrderStatus.FROZEN
            )

            OrderStatus.TRANSFERRED -> to in setOf(OrderStatus.COMPLETED, OrderStatus.CANCELLED)

            OrderStatus.COMPLETED,
            OrderStatus.CANCELLED,
            OrderStatus.FROZEN,
            OrderStatus.UNKNOWN -> false
        }
    }
}
