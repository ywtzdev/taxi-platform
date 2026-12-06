package com.christayza.pickuptaxi.ui.screens.customer

import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.repository.OrderDocumentMapper
import com.christayza.pickuptaxi.utils.SessionEventGate
import org.json.JSONObject

internal object CustomerBookingPresentation {
    private val closed = setOf("completed", "complete", "cancelled", "canceled", "rejected", "frozen", "ice", "deleted", "archived", "expired")
    fun closed(status: String): Boolean = status.trim().lowercase() in closed
    fun owns(order: RideOrder, cid: String): Boolean = com.christayza.pickuptaxi.utils.CustomerOrderSafetyPolicy.ownsPortal(cid, order.customerPortalOrder, order.creatorId, (order.isManualTrip || order.visibleOrderId.startsWith("Man-", true) || order.orderDisplayIdV2.startsWith("Man-", true)))
    fun active(order: RideOrder, cid: String): Boolean = owns(order, cid) && !order.iceOrder && !closed(order.status)
    fun acknowledge(seed: RideOrder, requestedId: String, acknowledgedId: String, status: String, cid: String): RideOrder {
        require(requestedId.isNotBlank() && requestedId == acknowledgedId && seed.id == requestedId)
        require(owns(seed, cid) && status.isNotBlank())
        return seed.copy(status = status.trim().lowercase())
    }
    fun merge(rows: List<RideOrder>, acknowledged: RideOrder?, cid: String): List<RideOrder> {
        val own = rows.filter { owns(it, cid) }.associateBy { it.id }.toMutableMap()
        if (acknowledged != null && owns(acknowledged, cid) && acknowledged.id !in own) own[acknowledged.id] = acknowledged
        return own.values.sortedByDescending { it.timestamp }
    }
}

/** Reads only this authenticated Customer's existing order-page and tracking actions. */
internal object CustomerHomeOrderReader {
    suspend fun current(cid: String, epoch: String, previous: RideOrder?): List<RideOrder> {
        SessionEventGate.requireCurrent(epoch)
        val found = mutableListOf<RideOrder>()
        val response = V39BusinessApi.call("CUSTOMER_ORDERS_PAGE", JSONObject()
            .put("view", "CURRENT").put("offset", 0), expectedSessionEpoch = epoch)
        val items = response.getJSONArray("items")
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val values = mutableMapOf<String, Any>()
            item.keys().forEach { key -> if (!item.isNull(key)) values[key] = item.get(key) }
            val row = OrderDocumentMapper.fromWire(values, item.getString("id"))
            check(CustomerBookingPresentation.owns(row, cid)) { "CUSTOMER_ORDER_OWNER_MISMATCH" }
            if (CustomerBookingPresentation.active(row, cid)) found.add(row)
        }
        if (found.isEmpty() && previous != null && CustomerBookingPresentation.active(previous, cid)) {
            val status = V39BusinessApi.call("CUSTOMER_DRIVER_TRACKING", JSONObject()
                .put("orderId", previous.id).put("includeRoute", false).put("includeDriverInfo", false), expectedSessionEpoch = epoch)
            check(status.getString("orderId") == previous.id)
            val terminal = status.getString("status")
            check(CustomerBookingPresentation.closed(terminal) || status.optString("driverLocationState") == "closed") { "CUSTOMER_CURRENT_ORDER_NOT_RESOLVED" }
            found.add(previous.copy(status = terminal, iceOrder = !CustomerBookingPresentation.closed(terminal)))
        }
        SessionEventGate.requireCurrent(epoch)
        return found.distinctBy { it.id }
    }
}
