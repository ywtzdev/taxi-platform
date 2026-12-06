package com.christayza.pickuptaxi.feature.orders.domain

import com.taxi.core.models.RideOrder

object OrderCancellationPolicy {
    private val preStartStatuses = setOf("accepted", "assigned", "active")
    private val lockedStatuses = setOf("in_progress", "driving", "started", "arrived", "driver_arrived", "departed")
    private val lockedRideStages = setOf("arrived", "driver_arrived", "started", "departed", "driving", "in_progress")
    private val cancelableStatuses = setOf(
        "pending", "frozen", "scheduled", "accepted", "assigned", "active", "transferred", "transferring"
    )
    private val cancelableTransferStates = setOf("", "transferring", "pending", "accepted")

    private fun norm(v: String?): String = v.orEmpty().trim().lowercase()

    fun isArrivalOrDepartureLocked(
        status: String,
        distanceOver100m: Boolean = false,
        transferRideStage: String = "",
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean =
        norm(status) in lockedStatuses ||
            distanceOver100m ||
            norm(transferRideStage) in lockedRideStages ||
            hasArrivalOrDepartureChat

    fun isArrivalOrDepartureLocked(
        order: RideOrder,
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean = isArrivalOrDepartureLocked(
        status = order.status,
        distanceOver100m = order.distanceOver100m,
        transferRideStage = order.transferRideStage,
        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
    )

    fun canCancelOrder(
        status: String,
        isManualTrip: Boolean,
        distanceOver100m: Boolean = false,
        transferId: String = "",
        transferStatus: String = "",
        transferRideStage: String = "",
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean {
        if (isManualTrip) return false
        val st = norm(status)
        if (st in setOf("completed", "cancelled", "expired")) return false
        if (isArrivalOrDepartureLocked(st, distanceOver100m, transferRideStage, hasArrivalOrDepartureChat)) return false
        if (transferId.isNotBlank() || transferStatus.isNotBlank()) {
            val ts = norm(transferStatus)
            if (ts !in cancelableTransferStates) return false
        }
        return st in cancelableStatuses
    }

    fun canCancelOrder(
        order: RideOrder,
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean = canCancelOrder(
        status = order.status,
        isManualTrip = order.isManualTrip,
        distanceOver100m = order.distanceOver100m,
        transferId = order.transferId,
        transferStatus = order.transferStatus,
        transferRideStage = order.transferRideStage,
        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
    )

    fun requiresFinanceChoice(
        status: String,
        isManualTrip: Boolean,
        hasAcceptedDriver: Boolean,
        distanceOver100m: Boolean = false,
        transferId: String = "",
        transferStatus: String = "",
        transferRideStage: String = "",
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean {
        if (!canCancelOrder(status, isManualTrip, distanceOver100m, transferId, transferStatus, transferRideStage, hasArrivalOrDepartureChat)) {
            return false
        }
        val st = norm(status)
        val ts = norm(transferStatus)
        return (st in preStartStatuses || ts == "accepted") && hasAcceptedDriver
    }

    fun requiresFinanceChoice(
        order: RideOrder,
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean = requiresFinanceChoice(
        status = order.status,
        isManualTrip = order.isManualTrip,
        hasAcceptedDriver = order.acceptedById.isNotBlank() || order.acceptedBy.isNotBlank(),
        distanceOver100m = order.distanceOver100m,
        transferId = order.transferId,
        transferStatus = order.transferStatus,
        transferRideStage = order.transferRideStage,
        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
    )

    fun shouldOfferPreStartCompensation(
        status: String,
        hasAcceptedDriver: Boolean,
        hasCustomerContacting: Boolean
    ): Boolean =
        norm(status) in preStartStatuses &&
            hasAcceptedDriver &&
            hasCustomerContacting

    fun canStaffSwipeCancel(
        role: String?,
        status: String,
        isManualTrip: Boolean = false,
        distanceOver100m: Boolean = false,
        transferId: String = "",
        transferStatus: String = "",
        transferRideStage: String = "",
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean {
        val normalizedRole = role.orEmpty().trim().replace(" ", "").lowercase()
        return normalizedRole in setOf("admin", "monitor", "superadmin") &&
            canCancelOrder(status, isManualTrip, distanceOver100m, transferId, transferStatus, transferRideStage, hasArrivalOrDepartureChat)
    }

    fun canStaffSwipeCancel(
        role: String?,
        order: RideOrder,
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean = canStaffSwipeCancel(
        role = role,
        status = order.status,
        isManualTrip = order.isManualTrip,
        distanceOver100m = order.distanceOver100m,
        transferId = order.transferId,
        transferStatus = order.transferStatus,
        transferRideStage = order.transferRideStage,
        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
    )

    fun canStaffCancelWithFinance(
        role: String?,
        status: String,
        isManualTrip: Boolean,
        hasAcceptedDriver: Boolean,
        distanceOver100m: Boolean = false,
        transferId: String = "",
        transferStatus: String = "",
        transferRideStage: String = "",
        hasArrivalOrDepartureChat: Boolean = false
    ): Boolean = requiresFinanceChoice(
        status = status,
        isManualTrip = isManualTrip,
        hasAcceptedDriver = hasAcceptedDriver,
        distanceOver100m = distanceOver100m,
        transferId = transferId,
        transferStatus = transferStatus,
        transferRideStage = transferRideStage,
        hasArrivalOrDepartureChat = hasArrivalOrDepartureChat
    )
}
