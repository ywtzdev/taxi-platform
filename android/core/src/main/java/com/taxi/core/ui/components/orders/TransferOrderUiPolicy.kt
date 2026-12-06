package com.taxi.core.ui.components.orders

import com.taxi.core.models.RideOrder

/** Presentation of a server-owned transfer. Never changes assignment, dispatch or money state. */
object TransferOrderUiPolicy {
    private val localTenant: String get() = com.taxi.core.brand.Brand.config.brandId
    private val knownTenants = setOf("callme", "mingalarpar")
    private fun normal(value: String) = value.trim().lowercase().replace(" ", "_")
    fun isTransfer(order: RideOrder): Boolean = order.transferId.isNotBlank() ||
        order.transferDirection in setOf("in", "out") || order.transferStatus.isNotBlank() ||
        normal(order.status) in setOf("transferred", "transferring")
    private fun peer() = if (localTenant == "callme") "mingalarpar" else "callme"
    private fun tenant(order: RideOrder, creator: Boolean): String {
        if (!isTransfer(order)) return ""
        val explicit = (if (creator) order.transferOrigin else order.transferDestination).trim().lowercase()
        if (explicit in knownTenants) return explicit
        val id = (if (creator) order.creatorId else order.acceptedById).substringBefore(':').lowercase()
        if (id in knownTenants) return id
        return when (order.transferDirection) {
            "out" -> if (creator) localTenant else peer()
            "in" -> if (creator) peer() else localTenant
            else -> ""
        }
    }
    fun originLabel(order: RideOrder): String = tenant(order, true).let {
        when (it) { "callme" -> "CallMe"; "mingalarpar" -> "Mingalarpar"; else -> "" }
    }
    fun stripTenant(value: String): String {
        val text = value.trim()
        return if (text.substringBefore(':').lowercase() in knownTenants) text.substringAfter(':').trim() else text
    }
    fun dialPhone(value: String): String {
        val text = stripTenant(value)
        if (!text.matches(Regex("[+0-9() -]{3,32}"))) return ""
        val number = text.filter { it.isDigit() || it == '+' }
        return number.takeIf { it.matches(Regex("\\+?[0-9]{3,24}")) }.orEmpty()
    }
    fun driverPhone(order: RideOrder): String = dialPhone(order.transferDriverPhone).ifBlank { dialPhone(order.acceptedBy) }
    fun creatorPhone(order: RideOrder): String = dialPhone(order.transferCreatorPhone).ifBlank { dialPhone(order.createdBy) }
    fun participantLabel(order: RideOrder, creator: Boolean): String {
        val rawId = if (creator) order.creatorId else order.acceptedById
        val id = stripTenant(rawId)
        var name = (if (creator) order.creatorName else order.acceptedByName).trim()
        name = name.replace(Regex("\\s*\\((?:Call\\s*Me|Mingalarpar)\\)\\s*$", RegexOption.IGNORE_CASE), "").trim()
        if (name == rawId) name = id
        val base = when {
            name.isBlank() -> id.ifBlank { "အမည်မရှိ" }
            id.isBlank() || name.equals(id, true) || name.endsWith("($id)") -> name
            else -> "$name ($id)"
        }
        val company = tenant(order, creator).let {
            when (it) { "callme" -> "CallMe"; "mingalarpar" -> "Mingalarpar"; else -> "" }
        }
        return if (company.isBlank()) base else "$base ($company)"
    }
    fun phase(order: RideOrder): String {
        val wire = if (isTransfer(order)) normal(order.transferStatus).ifBlank {
            if (normal(order.status) in setOf("transferred", "transferring")) {
                if (hasDriver(order)) "accepted" else "pending"
            } else normal(order.status)
        } else normal(order.status)
        if (wire in setOf("completed", "complete", "cancelled", "canceled", "expired", "frozen", "deleted", "archived")) return wire
        val stage = order.transferRideStage.trim().lowercase()
        if (isTransfer(order) && wire in setOf("accepted", "in_progress")) {
            if (stage in setOf("arrived", "started", "departed")) return stage
        }
        return wire
    }
    fun hasDriver(order: RideOrder) = order.acceptedBy.isNotBlank() || order.acceptedById.isNotBlank()
    fun communicationActive(order: RideOrder) = !order.isManualTrip && hasDriver(order) && phase(order) in setOf(
        "accepted", "assigned", "active", "customer_contacting", "driver_arrived", "arrived", "driving", "started", "departed", "in_progress"
    )
    fun canOpenChat(order: RideOrder) = !order.isManualTrip && hasDriver(order) &&
        (communicationActive(order) || phase(order) in setOf("completed", "complete", "cancelled", "canceled", "expired"))
    fun chatClosed(order: RideOrder) = if (isTransfer(order)) !communicationActive(order) else phase(order) in setOf(
        "completed", "complete", "cancelled", "canceled", "expired", "frozen", "deleted", "archived"
    )
    fun hasStarted(order: RideOrder, rideStage: String = "") = order.distanceOver100m || rideStage == "departed" ||
        phase(order) in setOf("in_progress", "inprogress", "started", "departed", "driving")
    fun progressLabel(order: RideOrder): String = when (phase(order)) {
        "pending", "transferring", "new", "available" -> "ယာဉ်မောင်း ရှာဖွေနေဆဲ"
        "accepting" -> "လက်ခံမှု အတည်ပြုနေဆဲ"
        "accepted", "assigned", "active", "customer_contacting" -> "ယာဉ်မောင်း လက်ခံပြီး"
        "arrived", "driver_arrived" -> "ကားရောက်ရှိစောင့်ဆိုင်းနေသည်"
        "started" -> "ခရီးစဉ် စတင်ပြီး"
        "departed", "driving" -> "ထွက်ခွာနေပြီ"
        "in_progress", "inprogress" -> "ခရီးစဉ် သွားနေဆဲ"
        "completed", "complete" -> "ခရီးစဉ် ပြီးဆုံးပြီ"
        "cancelled", "canceled" -> "အော်ဒါ ပယ်ဖျက်ပြီး"
        "expired" -> "လက်ခံချိန် ကုန်ဆုံးပြီ"
        else -> order.status
    }
}
