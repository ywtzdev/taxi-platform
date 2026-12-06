package com.christayza.pickuptaxi.ui.screens.driver.meter

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.AppSettings
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor

@Composable
fun StartTripConfirmDialog(
    isEnglishMode: Boolean,
    myAcceptedOrders: List<RideOrder>,
    showManualOption: Boolean = true,
    onDismiss: () -> Unit,
    onManualClick: () -> Unit,
    onAppOrderClick: (RideOrder) -> Unit,
    isBusy: Boolean = false
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(if(isEnglishMode) "Choose Trip Type" else "မည်သည့် ခရီးစဉ်ဖြင့် စတင်မည်နည်း", fontWeight = FontWeight.Bold, color = PrimaryColor) },
        text = {
            Column {
                if (isBusy) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PrimaryColor)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isEnglishMode) "Starting trip..." else "ခရီးစဉ် စတင်နေပါသည်...", color = PrimaryColor)
                    }
                }
                if (showManualOption) {
                    Button(
                        onClick = onManualClick,
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text(if(isEnglishMode) "Manual Order" else "လက်တား Order (အပြင်ငှား)", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.height(16.dp))
                }
                myAcceptedOrders.forEach { order ->
                    Button(
                        onClick = { onAppOrderClick(order) },
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("App Order (${OrderDisplayId.forOrder(order)})", color = SecondaryColor, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.height(8.dp))
                }
            }
        },
        confirmButton = { },
        dismissButton = { TextButton(enabled = !isBusy, onClick = onDismiss) { Text(if(isEnglishMode) "Cancel" else "ပိတ်မည်") } }
    )
}

@Composable
fun ManualStartDialog(
    isEnglishMode: Boolean,
    onDismiss: () -> Unit,
    onStart: (String, Int) -> Unit,
    isBusy: Boolean = false
) {
    var manualTrackingTypeSelected by remember { mutableStateOf("NORMAL") }
    var dongInputPrice by remember { mutableStateOf("") }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text(if(isEnglishMode) "Start Manual Order" else "လက်တား Order စတင်မည်", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(if(isEnglishMode) "Select driving system:" else "မည်သည့် စနစ်ဖြင့် မောင်းနှင်မည်နည်း။")
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = manualTrackingTypeSelected == "NORMAL", enabled = !isBusy, onClick = { manualTrackingTypeSelected = "NORMAL" })
                    Text(if(isEnglishMode) "Normal GPS Meter" else "ပုံမှန် မီတာ (GPS)")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = manualTrackingTypeSelected == "DONG", enabled = !isBusy, onClick = { manualTrackingTypeSelected = "DONG" })
                    Text(if(isEnglishMode) "Fixed Price (Dong)" else "ဒုံးစနစ် (Fixed Price)")
                }
                if (manualTrackingTypeSelected == "DONG") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dongInputPrice,
                        onValueChange = { if (it.all { char -> char.isDigit() }) dongInputPrice = it },
                        enabled = !isBusy,
                        label = { Text(if(isEnglishMode) "Fixed Amount (Ks)" else "ပြတ်တောင်းငွေ (Ks)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy,
                onClick = {
                    if (manualTrackingTypeSelected == "DONG" && dongInputPrice.isEmpty()) {
                        Toast.makeText(context, if(isEnglishMode) "Enter Fixed Price" else "ဒုံးစျေး ထည့်ပါ", Toast.LENGTH_SHORT).show()
                    } else {
                        onStart(manualTrackingTypeSelected, dongInputPrice.toIntOrNull() ?: 0)
                    }
                }
            ) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (isBusy) (if (isEnglishMode) "Starting..." else "စတင်နေသည်...") else (if (isEnglishMode) "Start" else "စတင်မည်"))
            }
        },
        dismissButton = { TextButton(enabled = !isBusy, onClick = onDismiss) { Text(if(isEnglishMode) "Cancel" else "မလုပ်တော့ပါ") } }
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
        title = { Text(if(isEnglishMode) "End Trip" else "ခရီးစဉ် အဆုံးသတ်မည်", fontWeight = FontWeight.Bold, color = PrimaryColor) },
        text = { Text(if(isEnglishMode) "Are you sure you want to end the trip?" else "ခရီးစဉ် ပြီးဆုံးရန် သေချာပါသလား?") },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
            ) { Text(if(isEnglishMode) "End Now" else "အဆုံးသတ်မည်", color = SecondaryColor) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if(isEnglishMode) "Cancel" else "မလုပ်ပါ") } }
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
        sheetState = sheetState
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(if(isEnglishMode) "Add Extra Charges" else "အပိုဆောင်းကြေးများ ထည့်ရန်", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = PrimaryColor)
            Spacer(modifier = Modifier.height(16.dp))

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
                            list.add(Pair(name, price))
                        }
                    }
                } catch (e: Exception) {
                    com.taxi.core.core.logging.AppLog.w("MeterDialogs", "Handled exception: " + e.javaClass.simpleName, e)
                }
                list
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 250.dp)
            ) {
                items(chargeOptions) { option ->
                    Card(
                        modifier = Modifier.fillMaxWidth().aspectRatio(0.9f).clickable {
                            onAddCharge(option.first)
                            Toast.makeText(context, "${getLocalizedExtraName(option.first, isEnglishMode)} ကို ပေါင်းထည့်လိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
                        },
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF5F5F5)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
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
                                Text("🌉", fontSize = 24.sp)
                            } else {
                                Icon(icon, contentDescription = null, tint = PrimaryColor, modifier = Modifier.size(24.dp))
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            val localizedName = getLocalizedExtraName(option.first, isEnglishMode)
                            Text(localizedName, fontSize = 10.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                            Text("${option.second}", fontSize = 9.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))
            Text(if(isEnglishMode) "Added Extra Charges:" else "ထည့်သွင်းထားသော အပိုဆောင်းကြေးများ:", fontWeight = FontWeight.Bold, fontSize = 14.sp)

            val visibleExtraCharges = extraChargesMap.filterKeys { it != "သုံးပင်ထောက်" }
            if (visibleExtraCharges.isEmpty()) {
                Text(if(isEnglishMode) "Empty" else "မရှိသေးပါ", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            } else {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
                    for ((type, count) in visibleExtraCharges) {
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("${getLocalizedExtraName(type, isEnglishMode)} (x$count)", fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { onMinusCharge(type) }, modifier = Modifier.size(28.dp).background(Color(0xFFFFEBEE), CircleShape)) {
                                    Icon(Icons.Default.Remove, "Remove", tint = Color.Red, modifier = Modifier.size(16.dp))
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(onClick = { onAddCharge(type) }, modifier = Modifier.size(28.dp).background(Color(0xFFE8F5E9), CircleShape)) {
                                    Icon(Icons.Default.Add, "Add", tint = Color(0xFF4CAF50), modifier = Modifier.size(16.dp))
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