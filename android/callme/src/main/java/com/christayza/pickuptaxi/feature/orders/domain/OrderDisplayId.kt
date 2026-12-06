package com.christayza.pickuptaxi.feature.orders.domain

import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import java.util.Locale

/**
 * Single source of truth for every visible Order ID.
 *
 * Prefers orderDisplayIdV2 when the backend capability is on; otherwise visibleOrderId.
 */
object OrderDisplayId {
    private val canonicalPattern = Regex(
        pattern = "^(App|Man|Dis|D|CS)-([MD])(\\d{3})$",
        option = RegexOption.IGNORE_CASE
    )
    private val digitsPattern = Regex("(\\d{1,3})$")

    fun forOrder(order: RideOrder): String {
        customerCanonicalOrNull(order.orderDisplayIdV2)?.let { return it }
        customerCanonicalOrNull(order.visibleOrderId)?.let { return it }
        if (!BackendCapabilityRegistry.current().orderIdV2Enabled) {
            return legacyForRideOrder(order)
        }

        canonicalOrNull(order.orderDisplayIdV2)?.let { return it }
        canonicalOrNull(order.visibleOrderId)?.let { return it }

        val number = numericPart(order.visibleOrderId)
            ?: numericPart(order.id)
            ?: return legacyForOrder(order.visibleOrderId, order.id)
        return canonical(isManual = order.isManualTrip, isDong = order.isDongOrder, number = number)
    }

    fun forAppOrderData(
        visibleOrderId: String,
        isDongOrder: Boolean,
        orderDisplayIdV2: String = "",
        documentId: String = ""
    ): String {
        customerCanonicalOrNull(orderDisplayIdV2)?.let { return it }
        customerCanonicalOrNull(visibleOrderId)?.let { return it }
        if (!BackendCapabilityRegistry.current().orderIdV2Enabled) {
            return legacyForOrder(visibleOrderId, documentId)
        }
        canonicalOrNull(orderDisplayIdV2)?.let { return it }
        canonicalOrNull(visibleOrderId)?.let { return it }
        val number = numericPart(visibleOrderId)
            ?: numericPart(documentId)
            ?: return legacyForOrder(visibleOrderId, documentId)
        return canonical(isManual = false, isDong = isDongOrder, number = number)
    }

    fun fromLegacyEventToken(value: String): String =
        canonicalOrNull(value) ?: legacyForOrder(value)

    fun forTrip(trip: TripRecord): String {
        customerCanonicalOrNull(trip.orderDisplayIdV2)?.let { return it }
        customerCanonicalOrNull(trip.visibleOrderId)?.let { return it }
        if (!BackendCapabilityRegistry.current().orderIdV2Enabled) {
            return legacyForTrip(trip)
        }

        canonicalOrNull(trip.orderDisplayIdV2)?.let { return it }
        canonicalOrNull(trip.visibleOrderId)?.let { return it }

        val number = numericPart(trip.visibleOrderId)
        if (number != null) {
            return canonical(
                isManual = trip.isManualTrip,
                isDong = trip.isDongOrder,
                number = number
            )
        }

        // Existing manual trips have no reliable sequential ID. Keep their
        // exact legacy representation until the later idempotent backfill.
        if (trip.isManualTrip) return legacyForTrip(trip)

        val fallback = numericPart(trip.id) ?: return legacyForTrip(trip)
        return canonical(isManual = false, isDong = trip.isDongOrder, number = fallback)
    }


    fun tokenForOrder(order: RideOrder): String {
        customerCanonicalOrNull(order.orderDisplayIdV2)?.let { return it }
        customerCanonicalOrNull(order.visibleOrderId)?.let { return it }
        if (BackendCapabilityRegistry.current().orderIdV2Enabled) {
            return forOrder(order)
        }
        return if (order.isManualTrip) {
            order.id.takeLast(4).uppercase(Locale.ROOT)
        } else {
            order.visibleOrderId.trim().ifBlank { order.id.takeLast(8) }
        }
    }

    fun tokenForTrip(trip: TripRecord): String {
        customerCanonicalOrNull(trip.orderDisplayIdV2)?.let { return it }
        customerCanonicalOrNull(trip.visibleOrderId)?.let { return it }
        if (BackendCapabilityRegistry.current().orderIdV2Enabled) {
            return forTrip(trip)
        }
        return if (trip.isManualTrip) {
            trip.id.takeLast(4).uppercase(Locale.ROOT)
        } else {
            trip.visibleOrderId.trim().ifBlank { trip.id.takeLast(4).uppercase(Locale.ROOT) }
        }
    }

    fun legacyForRideOrder(order: RideOrder): String {
        if (order.isManualTrip) {
            return "Man-${order.id.takeLast(4).uppercase(Locale.ROOT)}"
        }
        return legacyForOrder(order.visibleOrderId, order.id)
    }

    fun legacyForOrder(visibleOrderId: String, documentId: String = ""): String {
        val raw = visibleOrderId.trim()
        canonicalOrNull(raw)?.let { return it }
        val display = raw
            .removePrefixIgnoreCase("Order-")
            .ifBlank { documentId.takeLast(4).uppercase(Locale.ROOT) }
        return "Order-$display"
    }

    fun legacyForTrip(trip: TripRecord): String {
        if (trip.isManualTrip) {
            return "Man-${trip.id.takeLast(4).uppercase(Locale.ROOT)}"
        }
        return legacyForOrder(trip.visibleOrderId, trip.id)
    }

    private fun customerCanonicalOrNull(value: String): String? =
        canonicalOrNull(value)?.takeIf { it.startsWith("CS-") }

    fun canonicalOrNull(value: String): String? {
        val match = canonicalPattern.matchEntire(value.trim()) ?: return null
        val source = when {
            match.groupValues[1].equals("cs", ignoreCase = true) -> "CS"
            match.groupValues[1].equals("man", ignoreCase = true) -> "Man"
            match.groupValues[1].equals("dis", ignoreCase = true) || match.groupValues[1].equals("d", ignoreCase = true) -> "Dis"
            else -> "App"
        }
        val mode = match.groupValues[2].uppercase(Locale.ROOT)
        val number = match.groupValues[3].toIntOrNull() ?: return null
        if (number !in 1..999) return null
        return "$source-$mode${number.toString().padStart(3, '0')}"
    }

    /** Rewrites legacy IDs only in system-generated private-chat text. */
    fun rewriteLegacySystemText(text: String, canonicalId: String): String {
        val canonical = canonicalOrNull(canonicalId) ?: return text
        if (text.isBlank()) return text
        return text
            .replace(Regex("(?i)\\bOrderID\\s*[:#-]?\\s*(?:Order-)?[A-Za-z0-9_-]+"), canonical)
            .replace(Regex("(?i)\\bOrder\\s+ID\\s*[:#-]?\\s*(?:Order-)?[A-Za-z0-9_-]+"), "Order ID $canonical")
            .replace(Regex("(?i)\\b(?:Order-\\d{1,3}|Man-[A-Za-z0-9]{1,16})\\b"), canonical)
    }

    fun canonical(
        isManual: Boolean,
        isDong: Boolean,
        number: Int
    ): String {
        val safeNumber = number.coerceIn(1, 999)
        val source = if (isManual) "Man" else "App"
        val mode = if (isDong) "D" else "M"
        return "$source-$mode${safeNumber.toString().padStart(3, '0')}"
    }

    private fun numericPart(value: String): Int? {
        val match = digitsPattern.find(value.trim()) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        return number.takeIf { it in 1..999 }
    }

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (startsWith(prefix, ignoreCase = true)) substring(prefix.length) else this
}
