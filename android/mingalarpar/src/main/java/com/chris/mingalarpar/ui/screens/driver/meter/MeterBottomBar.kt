package com.chris.mingalarpar.ui.screens.driver.meter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBusiness
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.ui.theme.TextPrimary
import java.text.NumberFormat
import java.util.Locale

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
    allowDemandsOnFixed: Boolean = false,
    isStartingTrip: Boolean = false
) {
    val configuration = LocalConfiguration.current
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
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
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = horizontalPadding, vertical = verticalPadding)
        ) {
            if (!isTracking) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Keep only the real Start Trip action; the old pre-start hint card is intentionally removed.
                    Button(
                        onClick = onStartClick,
                        enabled = !isStartingTrip,
                        modifier = Modifier.fillMaxWidth().height(actionHeight),
                        shape = MPBrand.ButtonShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MPBrand.Gold,
                            contentColor = MPBrand.Navy
                        )
                    ) {
                        if (isStartingTrip) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MPBrand.Navy
                            )
                            Spacer(Modifier.width(9.dp))
                            Text(
                                if (isEnglishMode) "STARTING..." else "စတင်နေပါသည်...",
                                fontSize = if (compact) 16.sp else 18.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        } else {
                            Icon(Icons.Default.DirectionsCar, contentDescription = null, modifier = Modifier.size(21.dp))
                            Spacer(Modifier.width(9.dp))
                            Text(if(isEnglishMode) "START TRIP" else "ခရီးစဉ် စတင်မည်", fontSize = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val currentIsDong = isDongOrder || (trackingType == "APP" && allOrders.find { it.id == activeTrackedOrderId }?.isDongOrder == true)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isEnglishMode) "TRIP IN PROGRESS" else "ခရီးစဉ် မောင်းနှင်နေပါသည်",
                            color = MPBrand.Navy,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Surface(
                            shape = MPBrand.ChipShape,
                            color = if (currentIsDong) MPBrand.Dong.copy(alpha = 0.13f) else MPBrand.Success.copy(alpha = 0.13f)
                        ) {
                            Text(
                                text = if (currentIsDong) "FIXED / DONG" else if (trackingType == "APP") "APP METER" else "GPS METER",
                                color = if (currentIsDong) MPBrand.Dong else MPBrand.Success,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))

                    if (!currentIsDong) {
                        if (showWaitingWarning || localShowWaitWarning) {
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(bottom = if (compact) 8.dp else 12.dp),
                                colors = CardDefaults.cardColors(containerColor = MPBrand.Danger),
                                shape = MPBrand.CardShape,
                                elevation = CardDefaults.cardElevation(8.dp)
                            ) {
                                Column(modifier = Modifier.padding(if (compact) 10.dp else 14.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Warning, contentDescription = com.chris.mingalarpar.utils.AppText.t("Warning", "သတိပေးချက်"), tint = Color.White, modifier = Modifier.size(36.dp))
                                    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                                    if (localShowWaitWarning) {
                                        Text("ကား မီတာ ၁၀၀ ကျော် ရွေ့လျားသွားသဖြင့် စောင့်ဆိုင်းချိန်အား အလိုအလျောက် ရပ်နားလိုက်ပါသည်။", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, textAlign = TextAlign.Center)
                                    } else {
                                        Text("Waiting Time ဖြင့်မောင်းနှင်နေပါသည်", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, textAlign = TextAlign.Center)
                                        Text("မီတာတက်မည်မဟုတ်ပါ", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp, textAlign = TextAlign.Center)
                                    }
                                    Spacer(modifier = Modifier.height(if (compact) 7.dp else 10.dp))
                                    Button(
                                        onClick = onDismissWaitWarning,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.height(36.dp)
                                    ) { Text(com.chris.mingalarpar.utils.AppText.t("OK, got it", "အိုကေ၊ သိပါပြီ"), color = MPBrand.Danger, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                                }
                            }
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = if (isWaitingTimerRunning) MPBrand.SoftRed else Color(0xFFEAF9F1),
                            shape = MPBrand.CardShape,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isWaitingTimerRunning) MPBrand.Danger.copy(alpha = 0.22f) else MPBrand.Success.copy(alpha = 0.22f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 8.dp else 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val mins = accumulatedWaitSeconds / 60
                                val secs = accumulatedWaitSeconds % 60
                                val timeStr = String.format(Locale.US, "%02d:%02d", mins, secs)
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        Icons.Default.Timer,
                                        contentDescription = null,
                                        tint = if (isWaitingTimerRunning) MPBrand.Danger else MPBrand.Success,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        if (accumulatedWaitSeconds <= 600) {
                                            Text(if(isEnglishMode) "Waiting • first 10 min free" else "စောင့်ဆိုင်းချိန် • ၁၀ မိနစ် Free", color = MPBrand.Muted, fontSize = 12.sp)
                                            Text(timeStr, color = if (isWaitingTimerRunning) MPBrand.Danger else TextPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                                        } else {
                                            Text(if(isEnglishMode) "Overtime • wait fare applies" else "စောင့်ချိန်ကျော် • ကြေးတွက်နေပါသည်", color = MPBrand.Danger, fontSize = 12.sp)
                                            Text(timeStr, color = MPBrand.Danger, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                                        }
                                    }
                                }
                                Button(
                                    onClick = onToggleWaitTimer,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isWaitingTimerRunning) MPBrand.Gold else MPBrand.Blue,
                                        contentColor = if (isWaitingTimerRunning) MPBrand.Navy else Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = if (compact) 12.dp else 16.dp),
                                    shape = MPBrand.ButtonShape
                                ) {
                                    Text(
                                        if (isWaitingTimerRunning) (if(isEnglishMode) "Pause" else "ခေတ္တရပ်") else (if(isEnglishMode) "Start Wait" else "စောင့်မည်"),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MPBrand.Navy,
                        shape = MPBrand.CardShape
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = if (compact) 10.dp else 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (!currentIsDong) {
                                    Text(
                                        if(isEnglishMode) "DISTANCE  ${String.format(Locale.US, "%.2f", distance)} km" else "အကွာအဝေး  ${String.format(Locale.US, "%.2f", distance)} km",
                                        fontSize = if (compact) 13.sp else 14.sp,
                                        color = MPBrand.Gold,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                }
                                Text(
                                    if (currentIsDong) "ဒုံးစျေး (Fixed)" else if(isEnglishMode) "TOTAL FARE" else "စုစုပေါင်း ကျသင့်ငွေ",
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontWeight = FontWeight.SemiBold
                                )

                                val displayFare = fare
                                if (allowDemandsOnFixed) {
                                    Text(if (isEnglishMode) "Driver fare (admin commission excluded)" else "ယာဉ်မောင်းရငွေ (Admin ကြေး မပါ)", fontSize = 11.sp, color = Color.White)
                                    val base = allOrders.find { it.id == activeTrackedOrderId }?.dongPrice ?: dongPrice
                                    if (displayFare > base) Text("ဒုံးစျေး ${numberFormat.format(base)} + Demand ${numberFormat.format(displayFare - base)} Ks", fontSize = 12.sp, color = MPBrand.Gold)
                                }
                                Text("${numberFormat.format(displayFare)} Ks", fontSize = if (compact) 27.sp else 31.sp, fontWeight = FontWeight.ExtraBold, color = if(currentIsDong) MPBrand.Gold else Color.White)
                            }

                            if (!currentIsDong || allowDemandsOnFixed) {
                                Button(
                                    onClick = onShowExtraChargeDialog,
                                    shape = MPBrand.ButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MPBrand.Gold,
                                        contentColor = MPBrand.Navy
                                    ),
                                    contentPadding = PaddingValues(horizontal = if (compact) 12.dp else 16.dp)
                                ) {
                                    Icon(Icons.Default.AddBusiness, contentDescription = "Extra", modifier = Modifier.size(19.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (allowDemandsOnFixed) "Demand" else if(isEnglishMode) "Extra Fees" else "အပိုကြေး", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(if (compact) 8.dp else 12.dp))

                    Button(
                        onClick = onStopClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MPBrand.Red,
                            contentColor = Color.White
                        ),
                        shape = MPBrand.ButtonShape,
                        modifier = Modifier.fillMaxWidth().height(actionHeight)
                    ) { Text(if(isEnglishMode) "FINISH TRIP" else "ခရီးစဉ် ပြီးဆုံးမည်", fontWeight = FontWeight.ExtraBold, fontSize = if (compact) 16.sp else 18.sp) }
                }
            }
        }
    }
}
