package com.taxi.core.core.domain

import com.taxi.core.brand.Brand

/** Typed boundary for the legacy Appwrite Order `status` String. */
enum class OrderStatus(
    val wireValue: String,
    val isTerminal: Boolean,
    val isActiveForCreatorPanel: Boolean,
    val canBeAccepted: Boolean = false
) {
    PENDING("pending", isTerminal = false, isActiveForCreatorPanel = true, canBeAccepted = true),
    AVAILABLE("available", isTerminal = false, isActiveForCreatorPanel = true),
    ACTIVE("active", isTerminal = false, isActiveForCreatorPanel = true),
    NEW("new", isTerminal = false, isActiveForCreatorPanel = true),
    ACCEPTED("accepted", isTerminal = false, isActiveForCreatorPanel = true),
    TRANSFERRED("transferred", isTerminal = false, isActiveForCreatorPanel = true),
    ASSIGNED("assigned", isTerminal = false, isActiveForCreatorPanel = true),
    IN_PROGRESS("in_progress", isTerminal = false, isActiveForCreatorPanel = true),
    DRIVING("driving", isTerminal = false, isActiveForCreatorPanel = true),
    STARTED("started", isTerminal = false, isActiveForCreatorPanel = true),
    COMPLETED("completed", isTerminal = true, isActiveForCreatorPanel = false),
    CANCELLED("cancelled", isTerminal = true, isActiveForCreatorPanel = false),
    FROZEN("frozen", isTerminal = true, isActiveForCreatorPanel = false),
    UNKNOWN("", isTerminal = false, isActiveForCreatorPanel = false);

    companion object {
        fun fromWire(value: String?): OrderStatus = when (normalize(value)) {
            "pending" -> PENDING
            "available" -> AVAILABLE
            "active" -> ACTIVE
            "new" -> NEW
            "accepted" -> ACCEPTED
            "transferred" -> TRANSFERRED
            "assigned" -> ASSIGNED
            "inprogress" -> IN_PROGRESS
            "driving" -> DRIVING
            "started" -> STARTED
            "completed", "complete", "finished", "settled" -> COMPLETED
            "cancelled", "canceled" -> CANCELLED
            "frozen", "ice", "iced" -> if (Brand.config.frozenIsDistinctStatus) FROZEN else CANCELLED
            else -> UNKNOWN
        }

        private fun normalize(value: String?): String = value.orEmpty()
            .trim()
            .replace(" ", "")
            .replace("_", "")
            .replace("-", "")
            .lowercase()
    }
}
