package com.chris.mingalarpar.ui.components.dialog

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import android.location.Location

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.chris.mingalarpar.ui.theme.CustomerAwareBackground as BackgroundColor
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary as PrimaryColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import com.chris.mingalarpar.utils.cleanAddressDisplay
import com.chris.mingalarpar.utils.CommissionRules
import com.chris.mingalarpar.utils.ReceiptWalletSnapshot
import com.google.android.gms.maps.model.LatLng
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.chris.mingalarpar.repository.TripDetailLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun splitReceiptRouteForDisplay(points: List<LatLng>): List<List<LatLng>> {
    if (points.isEmpty()) return emptyList()
    val result = mutableListOf<MutableList<LatLng>>()
    var current = mutableListOf(points.first())
    result += current
    for (point in points.drop(1)) {
        val previous = current.last()
        val meters = FloatArray(1).also {
            Location.distanceBetween(previous.latitude, previous.longitude, point.latitude, point.longitude, it)
        }[0]
        if (meters > 250f) {
            current = mutableListOf(point)
            result += current
        } else {
            current += point
        }
    }
    return result
}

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

@Composable
fun TripReceiptDialog(trip: TripRecord, onDismiss: () -> Unit, loadDetails: Boolean = true) {
    var detailedTrip by remember(trip) { mutableStateOf(trip) }
    LaunchedEffect(trip.id, trip.timestamp, loadDetails) {
        if (!loadDetails) return@LaunchedEffect
        if (trip.routePath.isEmpty() || trip.fareAuditJson.isBlank()) {
            detailedTrip = withContext(Dispatchers.IO) {
                runCatching { TripDetailLoader.load(trip) }.getOrDefault(trip)
            }
        }
    }
    BackHandler { onDismiss() }
    val sdfDate = remember { SimpleDateFormat("dd-MMM-yyyy", Locale.getDefault()) }
    val sdfTime = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val startDateStr = if (detailedTrip.startTime > 0) sdfDate.format(Date(detailedTrip.startTime)) else detailedTrip.date.substringBefore(" ")
    val startTimeStr = if (detailedTrip.startTime > 0) sdfTime.format(Date(detailedTrip.startTime)) else detailedTrip.date.substringAfter(" ")
    val endTimeStr = if (detailedTrip.endTime > 0) sdfTime.format(Date(detailedTrip.endTime)) else startTimeStr

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(8.dp),
            shape = RoundedCornerShape(20.dp),
            color = BackgroundColor
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                val walletWatermark = remember(detailedTrip.fareAuditJson, detailedTrip.driverId, detailedTrip.id) {
                    ReceiptWalletSnapshot.label(detailedTrip.fareAuditJson, detailedTrip.driverId, detailedTrip.id)
                }
                TripReceiptHeader(walletWatermark)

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
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        elevation = CardDefaults.cardElevation(2.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)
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
                                    if (manualReceiptDisplay) com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                    else if (detailedTrip.isDongOrder) com.chris.mingalarpar.ui.theme.MPBrand.Dong
                                    else PrimaryColor
                                Text(
                                    text = badgeText,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .background(badgeColor, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                                Text(startDateStr, fontSize = 10.sp, color = Color.Gray, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(modifier = Modifier.height(6.dp))

                            // 🚀 [အဓိက ပြင်ဆင်ချက်] IntrinsicSize အသုံးပြု၍ မျဉ်းခြား (Pipe) ထည့်ထားသော Layout
                            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                // ဘယ်ဘက်ခြမ်း: Driver & Car Info (Font Size အနည်းငယ် ကြီးထားသည်)
                                Column(modifier = Modifier.weight(0.42f).padding(end = 6.dp)) {
                                    Text(com.chris.mingalarpar.utils.AppText.t("Driver: ${detailedTrip.driverName}", "ယာဉ်မောင်း: ${detailedTrip.driverName}"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("ID: ${com.chris.mingalarpar.ui.components.orders.OrderTransferPresentation.identity(detailedTrip.driverId)}", fontSize = 12.sp, color = Color.Gray)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(com.chris.mingalarpar.utils.AppText.t("Car: ${detailedTrip.carNo}", "ကားနံပါတ်: ${detailedTrip.carNo}"), fontSize = 12.sp, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(com.chris.mingalarpar.utils.AppText.t("Order ID: ${OrderDisplayId.forTrip(detailedTrip)}", "Order ID: ${OrderDisplayId.forTrip(detailedTrip)}"), fontSize = 12.sp, color = PrimaryColor, fontWeight = FontWeight.Bold)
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
                                        Text(com.chris.mingalarpar.utils.AppText.t("Pickup", "စမှတ်"), fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                        Text(com.chris.mingalarpar.utils.AppText.t("Start time", "စတင်ချိန်"), fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(cleanAddressDisplay(detailedTrip.startPoint), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 4.dp))
                                        Text(startTimeStr, fontSize = 11.5.sp, color = TextPrimary)
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // End Point
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(com.chris.mingalarpar.utils.AppText.t("Dropoff", "ဆုံးမှတ်"), fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                        Text(com.chris.mingalarpar.utils.AppText.t("End time", "ပြီးဆုံးချိန်"), fontSize = 11.5.sp, color = Color.Gray, fontWeight = FontWeight.Bold)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(cleanAddressDisplay(detailedTrip.endPoint), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 4.dp))
                                        Text(endTimeStr, fontSize = 11.5.sp, color = TextPrimary)
                                    }
                                }
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = Color(0xFFEEEEEE))

                            // App Commission is intentionally absent from the
                            // customer receipt; it is a direct Wallet debit.
                            val customerCommission = remember(detailedTrip.fareAuditJson) {
                                runCatching {
                                    val audit = JSONObject(detailedTrip.fareAuditJson)
                                    if (audit.optBoolean("customerPortalOrder", false))
                                        audit.optInt("customerCommissionKs", detailedTrip.adminOrderCommission).coerceAtLeast(0)
                                    else null
                                }.getOrNull()
                            }
                            val creatorCommission = customerCommission ?: CommissionRules.slipCreatorCommission(
                                isManualTrip = detailedTrip.isManualTrip,
                                isAdminOrder = detailedTrip.isAdminOrder,
                                adminOrderCommission = detailedTrip.adminOrderCommission,
                                driverCommission = detailedTrip.serviceFee,
                                customCommission = detailedTrip.customServiceFee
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
                                    Text(com.chris.mingalarpar.utils.AppText.t("Fixed fare", "ဒုံး သတ်မှတ်ဈေး"), fontSize = 10.sp, color = TextPrimary)
                                    Text("${detailedTrip.dongPrice} Ks", fontSize = 10.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(com.chris.mingalarpar.utils.AppText.t("Starting fare", "စတက်ဈေး"), fontSize = 10.sp, color = TextPrimary)
                                    Text("$receiptStartFare Ks", fontSize = 10.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val distanceRule = fareAudit?.let {
                                        " (${it.distanceSteps100m} × ${it.ratePerKm / 10} Ks/100m)"
                                    }.orEmpty()
                                    Text(com.chris.mingalarpar.utils.AppText.t("Distance fare$distanceRule", "အကွာအဝေးခ$distanceRule"), fontSize = 10.sp, color = TextPrimary)
                                    Text("+${detailedTrip.distanceFare} Ks", fontSize = 10.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                }
                            }

                            val transferCommissionKind = remember(detailedTrip.fareAuditJson) {
                                runCatching {
                                    JSONObject(detailedTrip.fareAuditJson).optString("transferCommissionKind", "").uppercase(Locale.US)
                                }.getOrDefault("")
                            }
                            if (creatorCommission > 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                val receiptCommissionTitle = when (transferCommissionKind) {
                                    "DRIVER" -> "Driver Commission"
                                    "ADMIN" -> "Admin Order Commission"
                                    "CUSTOM" -> "Driver Commission (Custom)"
                                    else -> CommissionRules.receiptCommissionLabel(
                                        isAdminOrder = detailedTrip.isAdminOrder,
                                        customCommission = detailedTrip.customServiceFee,
                                        isCustomerOrder = customerCommission != null
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFFE8F5E9), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        receiptCommissionTitle,
                                        fontSize = 11.5.sp,
                                        color = com.chris.mingalarpar.ui.theme.MPBrand.Success,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text("+${creatorCommission} Ks", fontSize = 11.5.sp, color = com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (detailedTrip.isDongOrder) {
                                if (detailedTrip.totalExtraChargesFare > 0) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    fareAudit?.extras?.values?.forEach { line ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(com.chris.mingalarpar.utils.AppText.t("Extra: ${line.name} (${line.count} × ${line.unitRate})", "အပို: ${line.name} (${line.count} × ${line.unitRate})"), fontSize = 11.5.sp, color = Color.Gray)
                                            Text("+${line.amount} Ks", fontSize = 11.5.sp, color = TextPrimary)
                                        }
                                    }
                                    if (fareAudit?.extras.isNullOrEmpty()) {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(com.chris.mingalarpar.utils.AppText.t("EXTRA FEES", "အပိုဆောင်းကြေး"), fontSize = 11.5.sp, color = Color.Gray)
                                            Text("+${detailedTrip.totalExtraChargesFare} Ks", fontSize = 11.5.sp, color = TextPrimary)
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
                                        Text(com.chris.mingalarpar.utils.AppText.t("Waiting fare$waitingRule", "စောင့်ဆိုင်းခ$waitingRule"), fontSize = 11.5.sp, color = Color.Gray)
                                        Text("+${detailedTrip.waitingFare} Ks", fontSize = 11.5.sp, color = TextPrimary)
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
                                                    fontSize = 11.5.sp,
                                                    color = PrimaryColor,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                fareAudit?.extras?.get(name)?.let { line ->
                                                    Text(
                                                        text = "${line.count} × ${line.unitRate} = ${line.amount} Ks",
                                                        fontSize = 11.5.sp,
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
                                            Text(com.chris.mingalarpar.utils.AppText.t("Total extra charges", "အပိုဆောင်းကြေး စုစုပေါင်း"), fontSize = 11.5.sp, color = Color.Gray)
                                            Text("+${detailedTrip.totalExtraChargesFare} Ks", fontSize = 11.5.sp, color = TextPrimary, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            if (detailedTrip.demandFare > 0 || detailedTrip.minusDemandFare > 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                val minusStr = if (detailedTrip.minusDemandFare > 0) " | -${detailedTrip.minusDemandFare} Ks" else ""
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Demand (+${detailedTrip.locations - 2} / -${detailedTrip.minusStops})", fontSize = 11.5.sp, color = if(detailedTrip.minusDemandFare > 0) com.chris.mingalarpar.ui.theme.MPBrand.Danger else Color.Gray)
                                    Text("+${detailedTrip.demandFare} Ks$minusStr", fontSize = 11.5.sp, color = if(detailedTrip.minusDemandFare > 0) com.chris.mingalarpar.ui.theme.MPBrand.Danger else TextPrimary)
                                }
                            }

                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0xFFEEEEEE))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(com.chris.mingalarpar.utils.AppText.t("Distance", "အကွာအဝေး"), fontSize = 10.sp, color = Color.DarkGray, fontWeight = FontWeight.Bold)
                                Text(distanceText, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = PrimaryColor)
                            }
                            Spacer(modifier = Modifier.height(2.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(com.chris.mingalarpar.utils.AppText.t("TOTAL FARE", "စုစုပေါင်း ကျသင့်ငွေ"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                                /* CALLMETAXI_PHASE_B1_TOTAL_FONT_PLUS_ONE_STEP */ Text("$totalAmount Ks", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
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
                        shape = RoundedCornerShape(14.dp),
                        elevation = CardDefaults.cardElevation(2.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider)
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
                        Text(com.chris.mingalarpar.utils.AppText.t("Close", "ပိတ်မည်"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}
