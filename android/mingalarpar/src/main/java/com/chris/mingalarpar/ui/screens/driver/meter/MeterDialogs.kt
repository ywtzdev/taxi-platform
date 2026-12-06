package com.chris.mingalarpar.ui.screens.driver.meter

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.AppSettings
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.ui.theme.MPBrand

@Composable
fun StartTripConfirmDialog(
    isEnglishMode: Boolean,
    myAcceptedOrders: List<RideOrder>,
    showManualOption: Boolean = true,
    onDismiss: () -> Unit,
    onManualClick: () -> Unit,
    onAppOrderClick: (RideOrder) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier.size(48.dp).background(MPBrand.SoftBlue, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = MPBrand.Blue, modifier = Modifier.size(27.dp))
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if(isEnglishMode) "START A TRIP" else "ခရီးစဉ် စတင်မည်", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = MPBrand.Red)
                Text(if(isEnglishMode) "Choose Trip Type" else "ခရီးစဉ် အမျိုးအစားရွေးပါ", fontWeight = FontWeight.ExtraBold, color = MPBrand.Navy, textAlign = TextAlign.Center)
            }
        },
        text = {
            Column {
                if (showManualOption) {
                    Button(
                        onClick = onManualClick,
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Red, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = MPBrand.ButtonShape
                    ) { Text(if(isEnglishMode) "Manual Street Trip" else "လက်တား Order (အပြင်ငှား)", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
                    Spacer(Modifier.height(12.dp))
                }
                myAcceptedOrders.forEach { order ->
                    Button(
                        onClick = { onAppOrderClick(order) },
                        colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Blue, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = MPBrand.ButtonShape
                    ) { Text("App Order  •  ${OrderDisplayId.forOrder(order)}", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
                    Spacer(Modifier.height(8.dp))
                }
            }
        },
        confirmButton = { },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်", color = MPBrand.Muted, fontWeight = FontWeight.Bold) } },
        shape = MPBrand.HeroShape,
        containerColor = MPBrand.White
    )
}

@Composable
fun ManualStartDialog(
    isEnglishMode: Boolean,
    onDismiss: () -> Unit,
    onStart: (String, Int) -> Unit
) {
    var manualTrackingTypeSelected by remember { mutableStateOf("NORMAL") }
    var dongInputPrice by remember { mutableStateOf("") }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier.size(48.dp).background(MPBrand.SoftRed, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.LocalTaxi, contentDescription = null, tint = MPBrand.Red, modifier = Modifier.size(27.dp))
            }
        },
        title = { Text(if(isEnglishMode) "Start Manual Trip" else "လက်တား Order စတင်မည်", fontWeight = FontWeight.ExtraBold, color = MPBrand.Navy, textAlign = TextAlign.Center) },
        text = {
            Column {
                Text(if(isEnglishMode) "Select the fare system" else "မောင်းနှင်မည့် ဈေးနှုန်းစနစ်ရွေးပါ", color = MPBrand.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = manualTrackingTypeSelected == "NORMAL",
                        onClick = { manualTrackingTypeSelected = "NORMAL" },
                        colors = RadioButtonDefaults.colors(selectedColor = MPBrand.Blue)
                    )
                    Column {
                        Text(if(isEnglishMode) "Normal GPS Meter" else "ပုံမှန် မီတာ (GPS)", color = MPBrand.Navy, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(if(isEnglishMode) "Fare follows distance" else "အကွာအဝေးအလိုက် ဈေးတွက်မည်", color = MPBrand.Muted, fontSize = 12.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = manualTrackingTypeSelected == "DONG",
                        onClick = { manualTrackingTypeSelected = "DONG" },
                        colors = RadioButtonDefaults.colors(selectedColor = MPBrand.Dong)
                    )
                    Column {
                        Text(if(isEnglishMode) "Fixed Price (Dong)" else "ဒုံးစနစ် (Fixed Price)", color = MPBrand.Navy, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(if(isEnglishMode) "Enter an agreed amount" else "သဘောတူထားသော ငွေပမာဏ", color = MPBrand.Muted, fontSize = 12.sp)
                    }
                }
                if (manualTrackingTypeSelected == "DONG") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dongInputPrice,
                        onValueChange = { if (it.all { char -> char.isDigit() }) dongInputPrice = it },
                        label = { Text(if(isEnglishMode) "Fixed Amount (Ks)" else "ပြတ်တောင်းငွေ (Ks)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        shape = MPBrand.FieldShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MPBrand.Dong,
                            focusedLabelColor = MPBrand.Dong,
                            cursorColor = MPBrand.Dong
                        )
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (manualTrackingTypeSelected == "DONG" && dongInputPrice.isEmpty()) {
                    Toast.makeText(context, if(isEnglishMode) "Enter Fixed Price" else "ဒုံးစျေး ထည့်ပါ", Toast.LENGTH_SHORT).show()
                } else {
                    onStart(manualTrackingTypeSelected, dongInputPrice.toIntOrNull() ?: 0)
                }
            },
                shape = MPBrand.ButtonShape,
                colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Gold, contentColor = MPBrand.Navy)
            ) { Text(if(isEnglishMode) "Start Trip" else "ခရီးစဉ် စတင်မည်", fontWeight = FontWeight.ExtraBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if(isEnglishMode) "Cancel" else "မလုပ်တော့ပါ", color = MPBrand.Muted, fontWeight = FontWeight.Bold) } },
        shape = MPBrand.HeroShape,
        containerColor = MPBrand.White
    )
}

@Composable
fun StopTripConfirmDialog(
    isEnglishMode: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier.size(48.dp).background(MPBrand.SoftRed, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.StopCircle, contentDescription = null, tint = MPBrand.Danger, modifier = Modifier.size(28.dp))
            }
        },
        title = { Text(if(isEnglishMode) "End Trip" else "ခရီးစဉ် အဆုံးသတ်မည်", fontWeight = FontWeight.ExtraBold, color = MPBrand.Navy) },
        text = { Text(if(isEnglishMode) "Confirm that the passenger has reached the destination." else "ခရီးသည် လိုရာခရီးရောက်ရှိပြီးကြောင်း အတည်ပြုပါ။", color = MPBrand.Muted, fontSize = 14.sp, textAlign = TextAlign.Center) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MPBrand.Danger, contentColor = Color.White),
                shape = MPBrand.ButtonShape
            ) { Text(if(isEnglishMode) "Finish Trip" else "ခရီးစဉ် ပြီးဆုံးမည်", fontWeight = FontWeight.ExtraBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if(isEnglishMode) "Keep Driving" else "ဆက်မောင်းမည်", color = MPBrand.Blue, fontWeight = FontWeight.Bold) } },
        shape = MPBrand.HeroShape,
        containerColor = MPBrand.White
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtraChargesBottomSheet(
    isEnglishMode: Boolean,
    settings: AppSettings,
    extraChargesMap: Map<String, Int>,
    onDismiss: () -> Unit,
    onAddCharge: (String) -> Unit,
    onMinusCharge: (String) -> Unit,
    getLocalizedExtraName: (String, Boolean) -> String
) {
    val context = LocalContext.current

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = MPBrand.White
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MPBrand.Navy,
                shape = MPBrand.CardShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(38.dp).background(MPBrand.Gold, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.AddBusiness, contentDescription = null, tint = MPBrand.Navy, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(11.dp))
                    Column {
                        Text(if(isEnglishMode) "EXTRA FEES" else "အပိုဆောင်းကြေး", color = MPBrand.Gold, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                        Text(if(isEnglishMode) "Tap an item to add" else "ထည့်လိုသော အမျိုးအစားကို နှိပ်ပါ", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))

            val chargeOptions = remember(settings) {
                val list = mutableListOf(
                    Pair("တစ်နေရာဆင်း/ကြို (Drop Off)", settings.extraDropOffRate), Pair("ကုန်ပို (Extra Cargo)", settings.extraCargoRate),
                    Pair("လူပို (Extra Passenger)", settings.extraPassengerRate), Pair("ခွေး/ကြောင် (Pet)", settings.petRate),
                    Pair("ဂိတ်ကြေး (Toll Gate)", settings.tollGateRate), Pair("သန်လျင်/ဒလ", settings.riverCrossingRate),
                    Pair("ကားကွင်း (Bus Station)", settings.busInterchangeRate),
                    Pair("လေဆိပ်ကွင်း (Airport)", settings.airportRate), Pair("High Demand", settings.highDemandRate),
                    Pair("အသွားအပြန်", settings.roundTripRate)
                )

                try {
                    if (settings.customExtraCharges.isNotEmpty()) {
                        settings.customExtraCharges.forEach { (name, price) ->
                            if (name != "သုံးပင်ထောက်" && name != "တစ်ပင်ထောက်" && name != settings.driverExtraSlot1Name && name != settings.driverExtraSlot2Name) {
                                list.add(Pair(name, price))
                            }
                        }
                        list.add(Pair("__MP_UI_EXTRA_SLOT_1__|" + settings.driverExtraSlot1Name, if (settings.driverExtraSlot1Name.isBlank()) -1 else settings.driverExtraSlot1Price))
                        list.add(Pair("__MP_UI_EXTRA_SLOT_2__|" + settings.driverExtraSlot2Name, if (settings.driverExtraSlot2Name.isBlank()) -1 else settings.driverExtraSlot2Price))
                    }
                } catch (e: Exception) {
                    com.taxi.core.core.logging.AppLog.w("MeterDialogs", "Handled exception: " + e.javaClass.simpleName, e)
                }
                list
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 82.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)
            ) {
                itemsIndexed(chargeOptions, key = { index, option -> "${option.first}_$index" }) { _, option ->
                    val isMpDriverSlot = option.first.startsWith("__MP_UI_EXTRA_SLOT_")
                    val effectiveName = if (isMpDriverSlot) option.first.substringAfter("|") else option.first
                    val configuredMpDriverSlot = !isMpDriverSlot || (effectiveName.isNotBlank() && option.second >= 0)

                    Card(
                        modifier = Modifier.fillMaxWidth().aspectRatio(0.92f).clickable(enabled = configuredMpDriverSlot) {
                            onAddCharge(effectiveName)
                            Toast.makeText(context, "${if (isMpDriverSlot) effectiveName else getLocalizedExtraName(option.first, isEnglishMode)} ကို ပေါင်းထည့်လိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                        },
                        colors = CardDefaults.cardColors(containerColor = MPBrand.Background),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MPBrand.Divider),
                        shape = MPBrand.CardShape
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(7.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            val icon = when(option.first) {
                                "တစ်နေရာဆင်း/ကြို (Drop Off)" -> Icons.Default.LocationOn
                                "ကုန်ပို (Extra Cargo)" -> Icons.Default.LocalShipping
                                "လူပို (Extra Passenger)" -> Icons.Default.People
                                "ခွေး/ကြောင် (Pet)" -> Icons.Default.Pets
                                "ဂိတ်ကြေး (Toll Gate)" -> Icons.Default.Payments
                                "ကားကွင်း (Bus Station)" -> Icons.Default.DirectionsBus
                                "လေဆိပ်ကွင်း (Airport)" -> Icons.Default.FlightTakeoff
                                "High Demand" -> Icons.Default.ElectricBolt
                                else -> Icons.Default.AddCircle
                            }
                            if (option.first == "သန်လျင်/ဒလ") {
                                Text("🌉", fontSize = 25.sp)
                            } else {
                                if (isMpDriverSlot) {
                                    Text("+", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color(0xFFC81E1E))
                                } else {
                                    Icon(icon, contentDescription = null, tint = Color(0xFFC81E1E), modifier = Modifier.size(24.dp))
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            val localizedName = if (isMpDriverSlot) effectiveName else getLocalizedExtraName(option.first, isEnglishMode)
                            Text(localizedName, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2, fontWeight = FontWeight.Bold, color = MPBrand.Navy)
                            if (!isMpDriverSlot || configuredMpDriverSlot) {
                                Text("${option.second} Ks", fontSize = 12.sp, color = MPBrand.Dong, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MPBrand.Divider)
            Spacer(modifier = Modifier.height(10.dp))
            Text(if(isEnglishMode) "ADDED EXTRA FEES" else "ထည့်ပြီးသော အပိုဆောင်းကြေး", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp, color = MPBrand.Navy)

            val visibleExtraCharges = extraChargesMap.filterKeys { it != "သုံးပင်ထောက်" && it != "တစ်ပင်ထောက်" }
            if (visibleExtraCharges.isEmpty()) {
                Text(if(isEnglishMode) "No extra fee added yet" else "အပိုဆောင်းကြေး မရှိသေးပါ", color = MPBrand.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            } else {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
                    for ((type, count) in visibleExtraCharges) {
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("${getLocalizedExtraName(type, isEnglishMode)}  ×$count", fontSize = 13.sp, color = MPBrand.Navy, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { onMinusCharge(type) }, modifier = Modifier.size(38.dp).background(MPBrand.SoftRed, CircleShape)) {
                                    Icon(Icons.Default.Remove, "Remove", tint = MPBrand.Danger, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                IconButton(onClick = { onAddCharge(type) }, modifier = Modifier.size(38.dp).background(Color(0xFFEAF9F1), CircleShape)) {
                                    Icon(Icons.Default.Add, "Add", tint = MPBrand.Success, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}
