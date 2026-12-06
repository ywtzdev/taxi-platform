package com.christayza.pickuptaxi.ui.screens.driver.meter

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBusiness
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.ui.theme.TextPrimary
import com.christayza.pickuptaxi.utils.formatKs

@Composable
fun MeterBottomBar(
    isEnglishMode: Boolean,
    isTracking: Boolean,
    trackingType: String,
    isDongOrder: Boolean,
    dongPrice: Int,
    distance: Double,
    fare: Int,
    accumulatedWaitSeconds: Int,
    isWaitingTimerRunning: Boolean,
    showWaitingWarning: Boolean,
    localShowWaitWarning: Boolean,
    activeTrackedOrderId: String?,
    allOrders: List<RideOrder>,
    currentUserAccount: UserAccount?,
    myAcceptedOrders: List<RideOrder>,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onToggleWaitTimer: () -> Unit,
    onDismissWaitWarning: () -> Unit,
    onShowExtraChargeDialog: () -> Unit,
    /** CALLME_CUSTOMER_FIXED_DEMANDS_V1: a fixed-price Customer trip may still get demands (extra charges). */
    allowDemandsOnFixed: Boolean = false,
    isStartingTrip: Boolean = false
) {
    val configuration = LocalConfiguration.current
    val compactHeight = configuration.screenHeightDp < 700
    val compactWidth = configuration.screenWidthDp < 380
    val compact = compactHeight || compactWidth
    val actionHeight = if (compact) 48.dp else 52.dp
    val horizontalPadding = if (compactWidth) 10.dp else 14.dp
    val verticalPadding = if (compactHeight) 6.dp else 9.dp

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = SurfaceColor,
        shadowElevation = 16.dp,
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = horizontalPadding, vertical = verticalPadding)
        ) {
            // Recover only when the exact cached App RideOrder is already in_progress.
            val serverBackedFinishRecovery =
                trackingType == "APP" &&
                    activeTrackedOrderId.orEmpty().isNotBlank() &&
                    allOrders.any { order ->
                        order.id == activeTrackedOrderId &&
                            order.status.equals("in_progress", ignoreCase = true)
                    }
            val effectiveTrackingForActions = isTracking || serverBackedFinishRecovery
            if (!effectiveTrackingForActions) {
                Button(
                    onClick = onStartClick,
                    enabled = !isStartingTrip,
                    modifier = Modifier.fillMaxWidth().height(actionHeight),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                ) {
                    if (isStartingTrip) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = SecondaryColor,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        if (isStartingTrip) {
                            if (isEnglishMode) "Starting..." else "စတင်နေပါသည်..."
                        } else {
                            if (isEnglishMode) "START TRIP" else "စတင်မည်"
                        },
                        fontSize = if (compact) 16.sp else 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryColor
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val currentIsDong = isDongOrder || (trackingType == "APP" && allOrders.find { it.id == activeTrackedOrderId }?.isDongOrder == true)

                    if (!currentIsDong) {
                        if (showWaitingWarning || localShowWaitWarning) {
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(bottom = if (compact) 8.dp else 12.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.Red),
                                shape = RoundedCornerShape(12.dp),
                                elevation = CardDefaults.cardElevation(8.dp)
                            ) {
                                Column(modifier = Modifier.padding(if (compact) 10.dp else 14.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Warning, contentDescription = "Warning", tint = Color.White, modifier = Modifier.size(36.dp))
                                    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                                    if (localShowWaitWarning) {
                                        Text("ကား မီတာ ၅၀ အထက် ရွေ့လျားသွားသဖြင့် စောင့်ဆိုင်းချိန်အား အလိုအလျောက် ရပ်နားလိုက်ပါသည်။", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, textAlign = TextAlign.Center)
                                    } else {
                                        Text("Waiting Time ဖြင့်မောင်းနှင်နေပါသည်", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, textAlign = TextAlign.Center)
                                        Text("မီတာတက်မည်မဟုတ်ပါ", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp, textAlign = TextAlign.Center)
                                    }
                                    Spacer(modifier = Modifier.height(if (compact) 7.dp else 10.dp))
                                    Button(
                                        onClick = onDismissWaitWarning,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) { Text("အိုကေ သိပါပြီ", color = Color.Red, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().background(if (isWaitingTimerRunning) Color(0xFFFFEBEE) else Color(0xFFE8F5E9), RoundedCornerShape(8.dp)).padding(if (compact) 8.dp else 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val mins = accumulatedWaitSeconds / 60
                            val secs = accumulatedWaitSeconds % 60
                            val timeStr = String.format("%02d:%02d", mins, secs)
                            Column {
                                if (accumulatedWaitSeconds <= 600) {
                                    Text(if(isEnglishMode) "Waiting Time (Free 10m):" else "စောင့်ဆိုင်းချိန် (10m Free):", color = Color.Gray, fontSize = 12.sp)
                                    Text(timeStr, color = if (isWaitingTimerRunning) Color.Red else TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                } else {
                                    Text(if(isEnglishMode) "Over Time (+ Wait Fare):" else "စောင့်ဆိုင်းချိန် ကျော်လွန် (+ ကျသင့်ငွေ):", color = Color.Red, fontSize = 12.sp)
                                    Text(timeStr, color = Color.Red, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                }
                            }
                            Button(
                                onClick = onToggleWaitTimer,
                                colors = ButtonDefaults.buttonColors(containerColor = if (isWaitingTimerRunning) Color(0xFFFF9800) else Color(0xFF00BCD4))
                            ) { Text(if (isWaitingTimerRunning) (if(isEnglishMode) "Pause" else "ခေတ္တရပ်မည်") else (if(isEnglishMode) "Start Wait" else "စောင့်မည်"), color = Color.White) }
                        }
                        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (!currentIsDong) {
                                Text(if(isEnglishMode) "Distance: ${String.format("%.2f", distance)} km" else "အကွာအဝေး: ${String.format("%.2f", distance)} km", fontSize = if (compact) 16.sp else 18.sp, color = PrimaryColor, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(modifier = Modifier.height(2.dp))
                            }
                            Text(if (currentIsDong) "ဒုံးစျေး (Fixed)" else if(isEnglishMode) "Total Fare" else "စုစုပေါင်း ကျသင့်ငွေ", fontSize = 14.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)

                            val displayFare = fare
                            Text(formatKs(displayFare), fontSize = if (compact) 25.sp else 30.sp, fontWeight = FontWeight.ExtraBold, color = if(currentIsDong) Color(0xFF9C27B0) else Color(0xFF2E7D32), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val fixedBase = if (dongPrice > 0) dongPrice else allOrders.find { it.id == activeTrackedOrderId }?.dongPrice?.toInt() ?: 0
                            if (currentIsDong && allowDemandsOnFixed && fixedBase > 0 && displayFare > fixedBase) {
                                Text("ဒုံးစျေး ${formatKs(fixedBase)} + Demand ${formatKs(displayFare - fixedBase)}", fontSize = 12.sp, color = Color(0xFF6A1B9A), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        if (!currentIsDong || allowDemandsOnFixed) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = onShowExtraChargeDialog,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                            ) {
                                Icon(Icons.Default.AddBusiness, contentDescription = "Extra", tint = SecondaryColor)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if(isEnglishMode) "Extra Fees" else "အပိုဆောင်းကြေး", color = SecondaryColor, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(if (compact) 8.dp else 12.dp))

                    Button(
                        onClick = onStopClick,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(actionHeight)
                    ) { Text(if(isEnglishMode) "FINISH TRIP" else "ပြီးဆုံးပြီ", fontWeight = FontWeight.Bold, fontSize = if (compact) 16.sp else 18.sp, color = Color.White) }
                }
            }
        }
    }
}