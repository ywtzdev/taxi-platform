package com.chris.mingalarpar.ui.components.orders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchCenter
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchControls
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchType
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.utils.AppwriteClient
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import com.taxi.core.ui.components.orders.TransferOrderUiPolicy

object OrderTransferPresentation {
    fun tenant(value: String): String = when (value.lowercase()) {
        "callme" -> "CallMe"
        "mingalarpar" -> "Mingalarpar"
        else -> value
    }
    fun identity(value: String): String {
        val pieces = value.split(":", limit = 2)
        return if (pieces.size == 2 && pieces[0] in setOf("callme", "mingalarpar"))
            "${pieces[1]} (${tenant(pieces[0])})" else value
    }
    fun status(value: String): String = when (value.lowercase()) {
        "transferring" -> "လွှဲပို့နေဆဲ — မူရင်း Public မှ ဖယ်ထားပြီး"
        "pending" -> "လွှဲပို့ပြီး — Driver ရှာဖွေနေဆဲ"
        "accepting" -> "ယာဉ်မောင်း လက်ခံမှု အတည်ပြုနေဆဲ"
        "accepted" -> "ယာဉ်မောင်း လက်ခံပြီး"
        "in_progress" -> "ခရီးစဉ် သွားနေဆဲ"
        "completed" -> "ခရီးစဉ် ပြီးဆုံးပြီ"
        "cancelled" -> "အော်ဒါ ပယ်ဖျက်ပြီး"
        "expired" -> "လက်ခံချိန် ကုန်ဆုံးပြီ"
        else -> value
    }
    fun canOffer(order: RideOrder): Boolean = !order.customerPortalOrder && order.transferId.isBlank() &&
        !order.isManualTrip && !order.isScheduled && order.acceptedBy.isBlank() && order.acceptedById.isBlank() &&
        order.status.lowercase() in setOf("pending", "frozen") && order.paymentMethod.equals("CASH", true)

    fun hasValidCoord(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0 &&
            !(lat == 0.0 && lng == 0.0)

    fun existingDistanceCenter(order: RideOrder): Pair<Double, Double>? = when {
        hasValidCoord(order.dispatchCenterLat, order.dispatchCenterLng) ->
            order.dispatchCenterLat to order.dispatchCenterLng
        hasValidCoord(order.pickupLat, order.pickupLng) ->
            order.pickupLat to order.pickupLng
        else -> null
    }

    fun distanceCenterDisplayLabel(order: RideOrder): String {
        val existing = existingDistanceCenter(order)
        return order.dispatchCenterName.trim()
            .ifBlank { order.pickupAddress.trim() }
            .ifBlank {
                if (existing != null) "%.6f, %.6f".format(Locale.US, existing.first, existing.second)
                else ""
            }
    }

    fun buildTransferPayload(
        order: RideOrder,
        operationKey: String,
        transferAsDistance: Boolean,
        selectedCenter: SmartDispatchCenter?
    ): Map<String, Any> {
        val payload = linkedMapOf<String, Any>(
            "orderId" to order.id,
            "operationKey" to operationKey
        )
        val orderIsDistance = order.dispatchType.equals("DISTANCE", ignoreCase = true)
        if (orderIsDistance || transferAsDistance) {
            payload["dispatchType"] = "DISTANCE"
            val validSelected = selectedCenter?.takeIf { hasValidCoord(it.latitude, it.longitude) }
            val existing = existingDistanceCenter(order)
            if (validSelected != null) {
                payload["dispatchCenterLat"] = validSelected.latitude
                payload["dispatchCenterLng"] = validSelected.longitude
                if (validSelected.name.isNotBlank()) {
                    payload["dispatchCenterName"] = validSelected.name.trim()
                }
                payload["dispatchCenterSource"] = validSelected.source.name
                if (validSelected.reference.isNotBlank()) {
                    payload["dispatchCenterRef"] = validSelected.reference.trim()
                }
            } else if (existing != null) {
                payload["dispatchCenterLat"] = existing.first
                payload["dispatchCenterLng"] = existing.second
                val fallbackName = order.dispatchCenterName.ifBlank { order.pickupAddress }.trim()
                if (fallbackName.isNotBlank()) {
                    payload["dispatchCenterName"] = fallbackName
                }
                val fallbackSource = order.dispatchCenterSource.trim()
                if (fallbackSource.isNotBlank()) {
                    payload["dispatchCenterSource"] = fallbackSource
                }
                val fallbackRef = order.dispatchCenterRef.trim()
                if (fallbackRef.isNotBlank()) {
                    payload["dispatchCenterRef"] = fallbackRef
                }
            }
        }
        return payload
    }
}

/**
 * The private-chat card only needs the source
 * company badge. Order Transfer → X, the transfer status and the creator/driver
 * duplicates belong in the order detail, not in the chat header.
 */
@Composable
fun OrderTransferOriginBadge(order: RideOrder) {
    val origin = TransferOrderUiPolicy.originLabel(order)
    if (origin.isBlank()) return
    val company = origin
    androidx.compose.material3.Surface(
        color = androidx.compose.ui.graphics.Color(0xFFFFE49A),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
    ) {
        Text(
            text = "($company)",
            fontWeight = FontWeight.ExtraBold,
            color = androidx.compose.ui.graphics.Color(0xFF3A2B00),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/** Native backend remains the authority; no local fake transfer or optimistic accept. */
@Composable
fun OrderTransferSection(order: RideOrder, canTransfer: Boolean = false, onChanged: () -> Unit = {}, headerOnly: Boolean = false) {
    if (headerOnly) { OrderTransferOriginBadge(order); return }
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val peer = if (AppwriteClient.DATABASE_ID == "callmetaxi") "Mingalarpar" else "CallMe"
    var confirm by remember(order.id) { mutableStateOf(false) }
    var cancelling by remember(order.id) { mutableStateOf(false) }
    var busy by remember(order.id) { mutableStateOf(false) }
    var error by remember(order.id) { mutableStateOf("") }
    var submitted by remember(order.id) { mutableStateOf(false) }
    var returnedStatus by remember(order.id, order.transferStatus) { mutableStateOf(order.transferStatus) }
    val operationKey = remember(order.id) { "transfer:" + UUID.randomUUID() }
    val state = returnedStatus.ifBlank { order.transferStatus }
    val isDistanceOrder = order.dispatchType.equals("DISTANCE", ignoreCase = true)
    val existingCenter = remember(order.id, order.dispatchCenterLat, order.dispatchCenterLng, order.pickupLat, order.pickupLng) {
        OrderTransferPresentation.existingDistanceCenter(order)
    }
    val hasExistingDistanceCenter = isDistanceOrder && existingCenter != null
    var transferDispatchType by remember(order.id, confirm) {
        mutableStateOf(if (isDistanceOrder) SmartDispatchType.DISTANCE else SmartDispatchType.GLOBAL)
    }
    var selectedCenter by remember(order.id, confirm) { mutableStateOf<SmartDispatchCenter?>(null) }

    if (order.transferId.isBlank() && !submitted && !(canTransfer && OrderTransferPresentation.canOffer(order))) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (order.transferOrigin.isNotBlank()) {
            Text("(${OrderTransferPresentation.tenant(order.transferOrigin)})", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        if (state.isNotBlank()) {
            val destination = OrderTransferPresentation.tenant(order.transferDestination).ifBlank { peer }
            Text("Order Transfer → $destination", fontWeight = FontWeight.Bold)
            Text(if (order.transferId.isNotBlank()) TransferOrderUiPolicy.progressLabel(order) else OrderTransferPresentation.status(state))
        }
        if (canTransfer && !submitted && OrderTransferPresentation.canOffer(order)) {
            OutlinedButton(onClick = { cancelling = false; error = ""; confirm = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("အော်ဒါလွှဲမည်")
            }
        }
        if (canTransfer && order.transferDirection == "out" && state in setOf("transferring", "pending")) {
            OutlinedButton(onClick = { cancelling = true; error = ""; confirm = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("လွှဲထားသော Order ကို ပယ်ဖျက်မည်")
            }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
    if (confirm) {
        val transferAsDistance = isDistanceOrder || transferDispatchType == SmartDispatchType.DISTANCE
        val needsPickedCenter = !hasExistingDistanceCenter && transferAsDistance
        val hasValidPickedCenter = selectedCenter?.let {
            OrderTransferPresentation.hasValidCoord(it.latitude, it.longitude)
        } == true
        val canSubmitTransfer = !needsPickedCenter || hasValidPickedCenter

        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            shape = MPBrand.CardShape,
            containerColor = MPBrand.SurfaceSoft,
            title = { Text(if (cancelling) "အော်ဒါပယ်ဖျက်မည်" else "အော်ဒါလွှဲမည်", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (cancelling) {
                        Text("လွှဲထားသော Order ကို ပယ်ဖျက်မည်လား?", fontSize = 14.sp)
                    } else if (hasExistingDistanceCenter) {
                        val centerLabel = OrderTransferPresentation.distanceCenterDisplayLabel(order)
                        Text(
                            text = "📍 Distance Order စမှတ်: $centerLabel",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "$peer ၏ Distance Rule အတိုင်း ဤစမှတ်မှ ဆက်ခေါ်ပါမည်။",
                            fontSize = 13.sp,
                            color = MPBrand.Muted
                        )
                    } else {
                        if (isDistanceOrder) {
                            Text(
                                text = "Distance Order တွင် စမှတ် (Location) မပါဝင်သေးပါ။ $peer သို့ လွှဲရန် စမှတ်ကို ရွေးချယ်ပေးပါ။",
                                fontSize = 13.sp,
                                color = MPBrand.Muted
                            )
                            SmartDispatchControls(
                                dispatchType = SmartDispatchType.DISTANCE,
                                onDispatchTypeChange = { /* Existing distance order remains DISTANCE */ },
                                center = selectedCenter,
                                onCenterChange = { selectedCenter = it }
                            )
                        } else {
                            Text(
                                text = "Global Order အဖြစ် လွှဲနိုင်သလို Distance Order ပြောင်း၍ စမှတ် (Location) ရွေးချယ်ပြီးလည်း $peer သို့ လွှဲနိုင်ပါသည်။",
                                fontSize = 13.sp,
                                color = MPBrand.Muted
                            )
                            SmartDispatchControls(
                                dispatchType = transferDispatchType,
                                onDispatchTypeChange = { nextType ->
                                    transferDispatchType = nextType
                                    if (nextType == SmartDispatchType.GLOBAL) selectedCenter = null
                                },
                                center = selectedCenter,
                                onCenterChange = { selectedCenter = it }
                            )
                        }
                    }
                    if (error.isNotBlank()) {
                        Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && (cancelling || canSubmitTransfer),
                    onClick = {
                        busy = true; error = ""
                        scope.launch {
                            runCatching {
                                if (cancelling) {
                                    V39BusinessApi.call(
                                        "CANCEL_ORDER",
                                        JSONObject()
                                            .put("orderId", order.id)
                                            .put("operationKey", "$operationKey-cancel")
                                    )
                                } else {
                                    val payload = OrderTransferPresentation.buildTransferPayload(
                                        order = order,
                                        operationKey = operationKey,
                                        transferAsDistance = transferAsDistance,
                                        selectedCenter = selectedCenter
                                    )
                                    V39BusinessApi.call("TRANSFER_ORDER", JSONObject(payload))
                                }
                            }.onSuccess {
                                returnedStatus = it.optString("status", "transferring")
                                submitted = true; confirm = false; onChanged()
                            }.onFailure { error = it.message ?: "လွှဲပို့မှု မအောင်မြင်ပါ။ Status ကို ပြန်စစ်ပြီး ထပ်စမ်းပါ။" }
                            busy = false
                        }
                    }
                ) { Text(if (busy) "လုပ်ဆောင်နေသည်…" else if (cancelling) "ပယ်ဖျက်မည်" else "လွှဲမည်") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("မလုပ်ပါ") } }
        )
    }
}
