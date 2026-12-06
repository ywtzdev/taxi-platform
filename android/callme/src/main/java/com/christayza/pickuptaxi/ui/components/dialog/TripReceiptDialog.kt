package com.christayza.pickuptaxi.ui.components.dialog

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.models.TripRecord
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.cleanAddressDisplay
import com.christayza.pickuptaxi.utils.CommissionRules
import com.google.android.gms.maps.model.LatLng
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.christayza.pickuptaxi.repository.TripDetailLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.BoxWithConstraints

private data class ReceiptExtraAudit(
    val name: String,
    val count: Int,
    val unitRate: Int,
    val amount: Int
)

private data class ReceiptFareAudit(
    val startFare: Int,
    val ratePerKm: Int,
    val distanceSteps100m: Int,
    val waitingSeconds: Int,
    val waitingRatePerMinute: Int,
    val extras: Map<String, ReceiptExtraAudit>
)

private fun parseFareAudit(raw: String): ReceiptFareAudit? = runCatching {
    if (raw.isBlank()) return@runCatching null
    val json = JSONObject(raw)
    val array = json.optJSONArray("extraLines")
    val extras = buildMap {
        if (array != null) {
            for (index in 0 until array.length()) {
                val line = array.getJSONObject(index)
                val item = ReceiptExtraAudit(
                    name = line.getString("name"),
                    count = line.getInt("count"),
                    unitRate = line.getInt("unitRate"),
                    amount = line.getInt("amount")
                )
                put(item.name, item)
            }
        }
    }
    ReceiptFareAudit(
        startFare = json.getInt("startFare"),
        ratePerKm = json.getInt("ratePerKm"),
        distanceSteps100m = json.getInt("distanceSteps100m"),
        waitingSeconds = json.getInt("waitingSeconds"),
        waitingRatePerMinute = json.getInt("waitingRatePerMinute"),
        extras = extras
    )
}.getOrNull()

// A TripRecord route contains sampled coordinates but no explicit segment-break metadata.
// If evidence disappears for a large distance, render a visual gap rather than inventing
// a straight road between the last known point and the next known point.
private const val RECEIPT_ROUTE_MAX_CONTIGUOUS_GAP_METERS = 500f

private fun splitReceiptRouteForDisplay(
    points: List<LatLng>
): List<List<LatLng>> {
    if (points.size < 2) return emptyList()

    val segments = mutableListOf<List<LatLng>>()
    var current = mutableListOf(points.first())

    for (index in 1 until points.size) {
        val previous = points[index - 1]
        val next = points[index]
        val result = FloatArray(1)

        android.location.Location.distanceBetween(
            previous.latitude,
            previous.longitude,
            next.latitude,
            next.longitude,
            result
        )

        val gapMeters = result[0]
        if (
            !gapMeters.isFinite() ||
            gapMeters > RECEIPT_ROUTE_MAX_CONTIGUOUS_GAP_METERS
        ) {
            if (current.size >= 2) {
                segments.add(current.toList())
            }
            current = mutableListOf(next)
        } else {
            current.add(next)
        }
    }

    if (current.size >= 2) {
        segments.add(current.toList())
    }

    return segments
}

@Composable
fun TripReceiptDialog(trip: TripRecord, onDismiss: () -> Unit) {
    TripReceiptDialog(trip, onDismiss, loadDetails = true)
}

@Composable
fun TripReceiptDialog(trip: TripRecord, onDismiss: () -> Unit, loadDetails: Boolean) {
    var detailedTrip by remember(trip) { mutableStateOf(trip) }
    LaunchedEffect(trip.id, trip.timestamp, loadDetails) {
        if (loadDetails && trip.routePath.isEmpty()) {
            detailedTrip = withContext(Dispatchers.IO) {
                runCatching { TripDetailLoader.load(trip) }.getOrDefault(trip)
            }
        }
    }
    BackHandler { onDismiss() }
    val sdfDate = SimpleDateFormat("dd-MMM-yyyy", Locale.getDefault())
    val sdfTime = SimpleDateFormat("hh:mm a", Locale.getDefault())
    val startDateStr = if (detailedTrip.startTime > 0) sdfDate.format(Date(detailedTrip.startTime)) else detailedTrip.date.substringBefore(" ")
    val startTimeStr = if (detailedTrip.startTime > 0) sdfTime.format(Date(detailedTrip.startTime)) else detailedTrip.date.substringAfter(" ")
    val endTimeStr = if (detailedTrip.endTime > 0) sdfTime.format(Date(detailedTrip.endTime)) else startTimeStr
    val customerPaymentSplit = remember(detailedTrip.fareAuditJson) {
        runCatching {
            val audit = JSONObject(detailedTrip.fareAuditJson)
            audit.optInt("customerWalletPaidKs", 0).coerceAtLeast(0) to
                audit.optInt("customerCashDueKs", 0).coerceAtLeast(0)
        }.getOrDefault(0 to 0)
    }
    val customerWalletPaidKs = customerPaymentSplit.first
    val customerCashDueKs = customerPaymentSplit.second

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(8.dp),
            shape = RoundedCornerShape(16.dp),
            color = BackgroundColor
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(PrimaryColor)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {

                    Spacer(modifier = Modifier.height(6.dp))
Column(
    modifier = Modifier.fillMaxWidth()
) {
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color.Black
    ) {
        Text(
            text = "CALL ME TAXI RECEIPT",
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "CALLME_RECEIPT_V6_1_RUNTIME_TITLE" }
                .padding(vertical = 8.dp),
            color = Color.White,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 18.sp,
            textAlign = TextAlign.Center
        )
    }
    Spacer(modifier = Modifier.height(5.dp))
    Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFF1F6F4)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Callme Kilo Taxi Service မှ လှိုက်လှဲစွာ ကျေးဇူးတင်အပ်ပါသည်။",
                                    color = Color(0xFF263238),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 17.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "09000000101  •  09000000103",
                                    color = Color(0xFFB3261E),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.15.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
}
Spacer(modifier = Modifier.height(5.dp))

                }

                BoxWithConstraints(
                    modifier = Modifier
                        .padding(6.dp)
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val receiptVariableFareRowCount =
                        (if (detailedTrip.waitingFare > 0) 1 else 0) +
                            (detailedTrip.extraChargesMap.keys + detailedTrip.extraChargesRemovedMap.keys).distinct().size +
                            (if (detailedTrip.totalExtraChargesFare > 0) 1 else 0) +
                            (if (detailedTrip.demandFare > 0 || detailedTrip.minusDemandFare > 0) 1 else 0) +
                            (if (detailedTrip.isDongOrder && detailedTrip.totalExtraChargesFare > 0) 4 else 0)
                    val receiptBodyNeedsScroll = maxHeight < 600.dp || receiptVariableFareRowCount > 4
                    val receiptScrollState = rememberScrollState()
                    var isMapInteracting by remember { mutableStateOf(false) }
                    val receiptBodyModifier =
                        if (receiptBodyNeedsScroll) {
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(receiptScrollState, enabled = !isMapInteracting)
                        } else {
                            Modifier.fillMaxSize()
                        }

                    Column(modifier = receiptBodyModifier) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        Column(modifier = Modifier.padding(6.dp)) {
                            // Badge and Date Row
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                val manualReceiptDisplay =
                                    detailedTrip.isManualTrip ||
                                        OrderDisplayId.forTrip(detailedTrip).startsWith("Man-", ignoreCase = true)
                                val badgeText =
                                    if (manualReceiptDisplay) "လက်တား Order"
                                    else if (detailedTrip.isDongOrder) "ဒုံး Order"
                                    else "App Order"
                                val badgeColor =
                                    if (manualReceiptDisplay) Color.Red
                                    else if (detailedTrip.isDongOrder) Color(0xFF9C27B0)
                                    else PrimaryColor
                                Text(
                                    text = badgeText,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .background(badgeColor, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                                Text(startDateStr, fontSize = 10.sp, color = Color.Gray, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(modifier = Modifier.height(6.dp))

                            // 🚀 [အဓိက ပြင်ဆင်ချက်] IntrinsicSize အသုံးပြု၍ မျဉ်းခြား (Pipe) ထည့်ထားသော Layout
                            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                // ဘယ်ဘက်ခြမ်း: Driver & Car Info (Font Size အနည်းငယ် ကြီးထားသည်)
                                Column(modifier = Modifier.weight(0.42f).padding(end = 6.dp)) {
                                    Text("Driver: ${detailedTrip.driverName}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("ID: ${detailedTrip.driverId}", fontSize = 12.sp, color = Color.Gray)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text("Car: ${detailedTrip.carNo}", fontSize = 12.sp, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("OrderID: ${OrderDisplayId.forTrip(detailedTrip)}", fontSize = 12.sp, color = PrimaryColor, fontWeight = FontWeight.Bold)
                                }

                                // 🚀 ဒေါင်လိုက်မျဉ်း (Vertical Pipe) အလယ်တွင် ခြားထားခြင်း
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .background(Color(0xFFB0BEC5))
                                )

                                // ညာဘက်ခြမ်း: Start & End Locations + Times
                                Column(modifier = Modifier.weight(0.58f).padding(start = 8.dp)) {
                                    // Start Point
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("စမှတ်", fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                        Text("စတင်ချိန်", fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(cleanAddressDisplay(detailedTrip.startPoint), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 4.dp))
                                        Text(startTimeStr, fontSize = 11.5.sp, color = TextPrimary)
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // End Point
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("ဆုံးမှတ်", fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                        Text("ပြီးဆုံးချိန်", fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(cleanAddressDisplay(detailedTrip.endPoint), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 4.dp))
                                        Text(endTimeStr, fontSize = 11.5.sp, color = TextPrimary)
                                    }
                                }
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = Color(0xFFEEEEEE))

                            if (customerWalletPaidKs > 0) {
                                Spacer(Modifier.height(8.dp))
                                if (customerWalletPaidKs > 0) Text("Wallet ဖြတ်ပြီး: ${java.text.NumberFormat.getNumberInstance().format(customerWalletPaidKs)} Ks", fontWeight = FontWeight.Bold, color = PrimaryColor)
                            }

                            // App Commission is intentionally absent from the
                            // customer receipt; it is a direct Driver Wallet debit.
                            val customerOrderReceipt = remember(detailedTrip.fareAuditJson) {
                                runCatching { org.json.JSONObject(detailedTrip.fareAuditJson).optBoolean("customerPortalOrder", false) }.getOrDefault(false)
                            }
                            val creatorCommission = CommissionRules.slipCreatorCommission(
                                isManualTrip = detailedTrip.isManualTrip,
                                isAdminOrder = detailedTrip.isAdminOrder,
                                adminOrderCommission = detailedTrip.adminOrderCommission,
                                driverCommission = detailedTrip.serviceFee,
                                customCommission = detailedTrip.customServiceFee,
                                isCustomerOrder = customerOrderReceipt
                            )
                            val meterSubtotal = (detailedTrip.cost - creatorCommission).coerceAtLeast(0)
                            val fareAudit = remember(detailedTrip.fareAuditJson) {
                                parseFareAudit(detailedTrip.fareAuditJson)
                            }
                            val inferredStartFare = (
                                meterSubtotal -
                                    detailedTrip.distanceFare -
                                    detailedTrip.waitingFare -
                                    detailedTrip.totalExtraChargesFare -
                                    detailedTrip.demandFare +
                                    detailedTrip.minusDemandFare
                                ).coerceAtLeast(0)
                            val receiptStartFare = fareAudit?.startFare ?: inferredStartFare
                            val totalAmount = detailedTrip.cost
                            val distanceText = String.format(Locale.US, "%.2f km", detailedTrip.distance)

                            if (detailedTrip.isDongOrder) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("ဒုံး သတ်မှတ်ဈေး", fontSize = 12.sp, color = TextPrimary)
                                    Text("${detailedTrip.dongPrice} Ks", fontSize = 12.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("စတက်ဈေး", fontSize = 12.sp, color = TextPrimary)
                                    Text("$receiptStartFare Ks", fontSize = 12.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val distanceRule = fareAudit?.let {
                                        " (${it.distanceSteps100m} × ${it.ratePerKm / 10} Ks/100m)"
                                    }.orEmpty()
                                    Text("အကွာအဝေးခ$distanceRule", fontSize = 12.sp, color = TextPrimary)
                                    Text("+${detailedTrip.distanceFare} Ks", fontSize = 12.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (creatorCommission > 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFFE8F5E9), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        CommissionRules.receiptCommissionLabel(
                                            isAdminOrder = detailedTrip.isAdminOrder,
                                            customCommission = detailedTrip.customServiceFee,
                                isCustomerOrder = customerOrderReceipt
                                        ),
                                        fontSize = 13.sp,
                                        color = Color(0xFF2E7D32),
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text("+${creatorCommission} Ks", fontSize = 13.sp, color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                                }
                            }

                            if (detailedTrip.isDongOrder) {
                                if (detailedTrip.totalExtraChargesFare > 0) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    fareAudit?.extras?.values?.forEach { line ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("အပို: ${line.name} (${line.count} × ${line.unitRate})", fontSize = 13.sp, color = Color.Gray)
                                            Text("+${line.amount} Ks", fontSize = 13.sp, color = TextPrimary)
                                        }
                                    }
                                    if (fareAudit?.extras.isNullOrEmpty()) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("အပိုဆောင်းကြေး", fontSize = 13.sp, color = Color.Gray)
                                            Text("+${detailedTrip.totalExtraChargesFare} Ks", fontSize = 13.sp, color = TextPrimary)
                                        }
                                    }
                                }
                            } else {
                                if (detailedTrip.waitingFare > 0) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        val waitingRule = fareAudit?.let {
                                            val paidMinutes = ((it.waitingSeconds - 600) / 60).coerceAtLeast(0)
                                            " ($paidMinutes × ${it.waitingRatePerMinute} Ks/min)"
                                        }.orEmpty()
                                        Text("စောင့်ဆိုင်းခ$waitingRule", fontSize = 13.sp, color = Color.Gray)
                                        Text("+${detailedTrip.waitingFare} Ks", fontSize = 13.sp, color = TextPrimary)
                                    }
                                }

                                if (detailedTrip.extraChargesMap.isNotEmpty() || detailedTrip.extraChargesRemovedMap.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(2.dp))

                                    val allKeys = (detailedTrip.extraChargesMap.keys + detailedTrip.extraChargesRemovedMap.keys).distinct()

                                    // တစ်ခုချင်းစီအတွက် Loop ပတ်ပြီး Row ဆောက်ခြင်း
                                    allKeys.forEach { name ->
                                        val net = detailedTrip.extraChargesMap[name] ?: 0
                                        val removed = detailedTrip.extraChargesRemovedMap[name] ?: 0
                                        val added = net + removed

                                        if (added > 0) {
                                            val chargeDisplay = if (removed > 0) "$name (${added}x-${removed}x)" else "$name (${net}x)"

                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "အပို: $chargeDisplay",
                                                    fontSize = 13.sp,
                                                    color = PrimaryColor,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                fareAudit?.extras?.get(name)?.let { line ->
                                                    Text(
                                                        text = "${line.count} × ${line.unitRate} = ${line.amount} Ks",
                                                        fontSize = 13.sp,
                                                        color = TextPrimary,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // အပိုကြေး စုစုပေါင်းကို နောက်ဆုံးမှ ပြပါ
                                    if (detailedTrip.totalExtraChargesFare > 0) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("အပိုဆောင်းကြေး စုစုပေါင်း", fontSize = 13.sp, color = Color.Gray)
                                            Text("+${detailedTrip.totalExtraChargesFare} Ks", fontSize = 13.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            if (detailedTrip.demandFare > 0 || detailedTrip.minusDemandFare > 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                val minusStr = if (detailedTrip.minusDemandFare > 0) " | -${detailedTrip.minusDemandFare} Ks" else ""
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Demand (+${detailedTrip.locations - 2} / -${detailedTrip.minusStops})", fontSize = 13.sp, color = if(detailedTrip.minusDemandFare > 0) Color.Red else Color.Gray)
                                    Text("+${detailedTrip.demandFare} Ks$minusStr", fontSize = 13.sp, color = if(detailedTrip.minusDemandFare > 0) Color.Red else TextPrimary)
                                }
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0xFFEEEEEE))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Distance", fontSize = 12.sp, color = Color.DarkGray, fontWeight = FontWeight.Bold)
                                Text(distanceText, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = PrimaryColor)
                            }
                            Spacer(modifier = Modifier.height(2.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("စုစုပေါင်း ကျသင့်ငွေ", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                                /* CALLMETAXI_PHASE_B1_TOTAL_FONT_PLUS_ONE_STEP */ Text("$totalAmount Ks", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Card(
                        modifier =
                            if (receiptBodyNeedsScroll) {
                                Modifier.fillMaxWidth().height(280.dp)
                            } else {
                                Modifier.fillMaxWidth().weight(1f)
                            },
                        shape = RoundedCornerShape(10.dp),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        val routePoints = remember(detailedTrip.routePath) {
                            detailedTrip.routePath.map { LatLng(it.lat, it.lng) }
                        }
                        val routeSegments = remember(routePoints) {
                            splitReceiptRouteForDisplay(routePoints)
                        }
                        val startPos = if (routePoints.isNotEmpty()) routePoints.first() else LatLng(detailedTrip.startLat, detailedTrip.startLng)
                        val endPos = if (routePoints.isNotEmpty()) routePoints.last() else LatLng(detailedTrip.endLat, detailedTrip.endLng)

                        InteractiveReceiptRouteMap(
                            detailedTrip = detailedTrip,
                            routeSegments = routeSegments,
                            routePoints = routePoints,
                            startPos = startPos,
                            endPos = endPos,
                            onMapInteractionChanged = { isMapInteracting = it },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                }

                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth().height(40.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        shape = RoundedCornerShape(25.dp)
                    ) {
                        Text("ပိတ်မည်", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}
