package com.taxi.core.ui.components.orders

import com.taxi.core.models.RideOrder
import java.text.NumberFormat
import java.util.Locale

/**
 * TRANSFER_COMMISSION_DISPLAY_V1: Driver/Custom commission on an order, shown in the order popup
 * details and private chat order information, for normal and transferred orders alike.
 * Admin Commission and App Commission are intentionally hidden here.
 */
object OrderCommissionDisplay {
    data class Line(val label: String, val amountKs: Int)

    fun forOrder(order: RideOrder): Line? {
        if (order.transferDirection == "in") {
            val label = when (order.transferCommissionKind) {
                "DRIVER" -> "Driver Commission"
                "CUSTOM" -> "Custom Commission"
                else -> return null
            }
            return order.transferCommissionKs.takeIf { it > 0 }?.let { Line(label, it) }
        }
        if (order.isAdminOrder || order.customerPortalOrder) return null
        if (order.customServiceFee > 0) return Line("Custom Commission", order.customServiceFee)
        return order.serviceFee.takeIf { it > 0 }?.let { Line("Driver Commission", it) }
    }

    fun text(order: RideOrder): String? = forOrder(order)?.let {
        "${it.label}: ${NumberFormat.getIntegerInstance(Locale.US).format(it.amountKs)} Ks"
    }
}
