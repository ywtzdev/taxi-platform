package com.chris.mingalarpar.utils

import com.taxi.core.models.RideOrder
import java.util.Locale

/** Existing active App-order set, with canonical nonblank identity instead of nullable profile equality. */
object AcceptedOrderSelection {
    fun ownedActiveApp(order: RideOrder, userId: String, phone: String): Boolean {
        if (order.isManualTrip || order.visibleOrderId.startsWith("Man-", true) ||
            order.orderDisplayIdV2.startsWith("Man-", true)) return false
        if (order.status.trim().lowercase(Locale.ROOT) !in setOf("accepted", "in_progress")) return false
        val acceptedId = order.acceptedById.trim()
        // When a canonical ID exists, a stale/shared phone may not override a different owner.
        return if (acceptedId.isNotBlank()) userId.isNotBlank() && acceptedId == userId.trim()
        else phone.isNotBlank() && order.acceptedBy.trim() == phone.trim()
    }
}
