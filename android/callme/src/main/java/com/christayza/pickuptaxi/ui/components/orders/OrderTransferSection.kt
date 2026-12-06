package com.christayza.pickuptaxi.ui.components.orders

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
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchCenter
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchControls
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchType
import com.christayza.pickuptaxi.utils.AppwriteClient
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

    fun isDistanceOrder(order: RideOrder): Boolean =
        order.dispatchType.trim().equals("DISTANCE", ignoreCase = true)

    fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0 &&
            !(lat == 0.0 && lng == 0.0)

    fun existingDistanceCoords(order: RideOrder): Pair<Double, Double>? {
        val existingLat = if (order.dispatchCenterLat != 0.0) order.dispatchCenterLat else order.pickupLat
        val existingLng = if (order.dispatchCenterLng != 0.0) order.dispatchCenterLng else order.pickupLng
        return if (isValidCoord(existingLat, existingLng)) existingLat to existingLng else null
    }

    fun canConfirmTransfer(
        order: RideOrder,
        transferAsDistance: Boolean,
        selectedCenter: SmartDispatchCenter? = null
    ): Boolean {
        val effectiveDistance = isDistanceOrder(order) || transferAsDistance
        if (!effectiveDistance) return true
        if (isDistanceOrder(order) && existingDistanceCoords(order) != null) return true
        return selectedCenter != null && isValidCoord(selectedCenter.latitude, selectedCenter.longitude)
    }

    fun buildTransferPayload(
        order: RideOrder,
        operationKey: String,
        transferAsDistance: Boolean,
        selectedCenter: SmartDispatchCenter? = null
    ): Map<String, Any> {
        val payload = linkedMapOf<String, Any>(
            "orderId" to order.id,
            "operationKey" to operationKey
        )
        val effectiveDistance = isDistanceOrder(order) || transferAsDistance
        if (effectiveDistance) {
            payload["dispatchType"] = "DISTANCE"
            val picked = selectedCenter?.takeIf { isValidCoord(it.latitude, it.longitude) }
            val existing = existingDistanceCoords(order)
            if (picked != null) {
                payload["dispatchCenterLat"] = picked.latitude
                payload["dispatchCenterLng"] = picked.longitude
                payload["dispatchCenterName"] = picked.name.trim()
                payload["dispatchCenterSource"] = picked.source.name
                payload["dispatchCenterRef"] = picked.reference.trim()
            } else if (existing != null) {
                payload["dispatchCenterLat"] = existing.first
                payload["dispatchCenterLng"] = existing.second
                payload["dispatchCenterName"] = order.dispatchCenterName.trim()
                    .ifBlank { order.pickupAddress.trim() }
                payload["dispatchCenterSource"] = order.dispatchCenterSource.trim()
                payload["dispatchCenterRef"] = order.dispatchCenterRef.trim()
            }
        }
        return payload
    }
}

/**
 * The private-chat card only needs the source company
 * badge. Order Transfer → X, the transfer status and the creator/driver duplicates
 * belong in the order detail, not in the chat header.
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
    val isOriginalDistance = OrderTransferPresentation.isDistanceOrder(order)
    val existingCoords = remember(order.id, order.dispatchCenterLat, order.dispatchCenterLng, order.pickupLat, order.pickupLng) {
        OrderTransferPresentation.existingDistanceCoords(order)
    }
    var transferDispatchType by remember(order.id, isOriginalDistance) {
        mutableStateOf(if (isOriginalDistance) SmartDispatchType.DISTANCE else SmartDispatchType.GLOBAL)
    }
    var selectedCenter by remember(order.id) { mutableStateOf<SmartDispatchCenter?>(null) }
    val operationKey = remember(order.id) { "transfer:" + UUID.randomUUID() }
    val state = returnedStatus.ifBlank { order.transferStatus }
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
            OutlinedButton(
                onClick = {
                    cancelling = false
                    error = ""
                    transferDispatchType = if (isOriginalDistance) SmartDispatchType.DISTANCE else SmartDispatchType.GLOBAL
                    selectedCenter = null
                    confirm = true
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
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
    val effectiveDistance = isOriginalDistance || transferDispatchType == SmartDispatchType.DISTANCE
    val canConfirmTransfer = OrderTransferPresentation.canConfirmTransfer(
        order = order,
        transferAsDistance = effectiveDistance,
        selectedCenter = selectedCenter
    )
    if (confirm) AlertDialog(
        onDismissRequest = { if (!busy) confirm = false },
        title = { Text(if (cancelling) "အော်ဒါပယ်ဖျက်မည်" else "အော်ဒါလွှဲမည်") },
        text = if (!cancelling) {
            {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isOriginalDistance && existingCoords != null) {
                        val (existingLat, existingLng) = existingCoords
                        val centerLabel = order.dispatchCenterName
                            .ifBlank { order.pickupAddress }
                            .ifBlank { "%.5f, %.5f".format(Locale.US, existingLat, existingLng) }
                        Text(
                            text = "📍 Distance Order စမှတ်: $centerLabel",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "$peer ၏ Distance Rule အတိုင်း ဤစမှတ်မှ ဆက်ခေါ်ပါမည်။",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        val activeDispatchType = if (isOriginalDistance) SmartDispatchType.DISTANCE else transferDispatchType
                        SmartDispatchControls(
                            dispatchType = activeDispatchType,
                            onDispatchTypeChange = { next ->
                                transferDispatchType = if (isOriginalDistance) SmartDispatchType.DISTANCE else next
                                if (transferDispatchType == SmartDispatchType.GLOBAL) {
                                    selectedCenter = null
                                }
                            },
                            center = selectedCenter,
                            onCenterChange = { next ->
                                if (next != null || !isOriginalDistance) {
                                    selectedCenter = next
                                }
                            }
                        )
                        if (activeDispatchType == SmartDispatchType.DISTANCE) {
                            Text(
                                text = "$peer ၏ Distance Rule အတိုင်း ဤစမှတ်မှ ဆက်ခေါ်ပါမည်။",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (error.isNotBlank()) {
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else if (error.isNotBlank()) {
            { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } else null,
        confirmButton = {
            TextButton(enabled = !busy && (cancelling || canConfirmTransfer), onClick = {
                busy = true; error = ""
                scope.launch {
                    runCatching {
                        val action = if (cancelling) "CANCEL_ORDER" else "TRANSFER_ORDER"
                        val payload = if (cancelling) {
                            JSONObject()
                                .put("orderId", order.id)
                                .put("operationKey", "$operationKey-cancel")
                        } else {
                            JSONObject(
                                OrderTransferPresentation.buildTransferPayload(
                                    order = order,
                                    operationKey = operationKey,
                                    transferAsDistance = effectiveDistance,
                                    selectedCenter = selectedCenter
                                )
                            )
                        }
                        V39BusinessApi.call(action, payload)
                    }.onSuccess {
                        returnedStatus = it.optString("status", "transferring")
                        submitted = true; confirm = false; onChanged()
                    }.onFailure { error = it.message ?: "လွှဲပို့မှု မအောင်မြင်ပါ။ Status ကို ပြန်စစ်ပြီး ထပ်စမ်းပါ။" }
                    busy = false
                }
            }) { Text(if (busy) "လုပ်ဆောင်နေသည်…" else if (cancelling) "ပယ်ဖျက်မည်" else "လွှဲမည်") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { confirm = false }) { Text("မလုပ်ပါ") } }
    )
}
