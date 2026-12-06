package com.chris.mingalarpar.core.domain

/** Typed boundary for current and future trip lifecycle values. */
enum class TripStatus(val wireValue: String, val isTerminal: Boolean) {
    IDLE("idle", false),
    STARTING("starting", false),
    ACTIVE("active", false),
    WAITING("waiting", false),
    COMPLETED("completed", true),
    CANCELLED("cancelled", true),
    UNKNOWN("", false);

    companion object {
        fun fromWire(value: String?): TripStatus = when (normalize(value)) {
            "idle", "none", "stopped" -> IDLE
            "starting", "arrived" -> STARTING
            "active", "inprogress", "tracking", "driving", "started" -> ACTIVE
            "waiting", "wait" -> WAITING
            "completed", "complete", "finished", "settled" -> COMPLETED
            "cancelled", "canceled" -> CANCELLED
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
