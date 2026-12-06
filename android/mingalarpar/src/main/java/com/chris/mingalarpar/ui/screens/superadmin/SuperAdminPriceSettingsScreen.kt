package com.chris.mingalarpar.ui.screens.superadmin

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.chris.mingalarpar.utils.AppwriteClient
import com.taxi.core.utils.FareEngine
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperAdminPriceSettingsScreen(currentSettings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberGuardedCoroutineScope()
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value

    var isLoading by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    BackHandler { if (!isSaving) onBack() }

    // Section 1: Normal Pricing
    var perKmRate by remember { mutableStateOf(currentSettings.perKmRate.toString()) }
    var extraChargeStart by remember { mutableStateOf(currentSettings.extraChargeStart.toString()) }
    var waitingRatePerMin by remember { mutableStateOf(currentSettings.waitingRatePerMin.toString()) }

    // Section 2: Custom Hours Pricing
    var customSlots by remember { mutableStateOf<List<CustomPriceSlot>>(emptyList()) }
    var inputStartTime by remember { mutableStateOf("") }
    var inputEndTime by remember { mutableStateOf("") }
    var inputKmRate by remember { mutableStateOf("") }
    var inputStartFare by remember { mutableStateOf("") }

    // Section 3: Extra Charges (Default)
    var demandFee by remember { mutableStateOf(currentSettings.demandFee.toString()) }
    var extraDropOffRate by remember { mutableStateOf(currentSettings.extraDropOffRate.toString()) }
    var extraCargoRate by remember { mutableStateOf(currentSettings.extraCargoRate.toString()) }
    var extraPassengerRate by remember { mutableStateOf(currentSettings.extraPassengerRate.toString()) }
    var petRate by remember { mutableStateOf(currentSettings.petRate.toString()) }
    var tollGateRate by remember { mutableStateOf(currentSettings.tollGateRate.toString()) }
    var riverCrossingRate by remember { mutableStateOf(currentSettings.riverCrossingRate.toString()) }
    var busInterchangeRate by remember { mutableStateOf(currentSettings.busInterchangeRate.toString()) }
    var airportRate by remember { mutableStateOf(currentSettings.airportRate.toString()) }
    var highDemandRate by remember { mutableStateOf(currentSettings.highDemandRate.toString()) }
    var threeWheelStandRate by remember { mutableStateOf(currentSettings.threeWheelStandRate.toString()) }
    var roundTripRate by remember { mutableStateOf(currentSettings.roundTripRate.toString()) }

    // Section 4: Dynamic Custom Extra Charges
    var customExtraChargesList by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var driverExtraSlot1Name by remember(currentSettings) { mutableStateOf(currentSettings.driverExtraSlot1Name) }
    var driverExtraSlot1Price by remember(currentSettings) { mutableStateOf(if (currentSettings.driverExtraSlot1Name.isBlank()) "" else currentSettings.driverExtraSlot1Price.toString()) }
    var driverExtraSlot2Name by remember(currentSettings) { mutableStateOf(currentSettings.driverExtraSlot2Name) }
    var driverExtraSlot2Price by remember(currentSettings) { mutableStateOf(if (currentSettings.driverExtraSlot2Name.isBlank()) "" else currentSettings.driverExtraSlot2Price.toString()) }
    var inputNewChargeName by remember { mutableStateOf("") }
    var inputNewChargePrice by remember { mutableStateOf("") }

    // System Settings
    var appCommission by remember { mutableStateOf(currentSettings.appCommission.toString()) }
    var adminOrderFee by remember { mutableStateOf(currentSettings.adminOrderFee.toString()) }

    var settingsDocumentId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            loadError = null
            val results = withContext(Dispatchers.IO) {
                AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_SETTINGS,
                    queries = listOf(Query.limit(1))
                )
            }

            if (results.documents.isNotEmpty()) {
                val obj = results.documents.first()
                val data = obj.data
                settingsDocumentId = obj.id

                perKmRate = (data["perKmRate"] as? Number)?.toString() ?: "0"
                extraChargeStart = (data["extraChargeStart"] as? Number)?.toString() ?: "0"
                waitingRatePerMin = (data["waitingRatePerMin"] as? Number)?.toString() ?: "0"

                demandFee = (data["demandFee"] as? Number)?.toString() ?: "0"
                extraDropOffRate = (data["extraDropOffRate"] as? Number)?.toString() ?: "0"
                extraCargoRate = (data["extraCargoRate"] as? Number)?.toString() ?: "0"
                extraPassengerRate = (data["extraPassengerRate"] as? Number)?.toString() ?: "0"
                petRate = (data["petRate"] as? Number)?.toString() ?: "0"
                tollGateRate = (data["tollGateRate"] as? Number)?.toString() ?: "0"
                riverCrossingRate = (data["riverCrossingRate"] as? Number)?.toString() ?: "0"
                busInterchangeRate = (data["busInterchangeRate"] as? Number)?.toString() ?: "0"
                airportRate = (data["airportRate"] as? Number)?.toString() ?: "0"
                highDemandRate = (data["highDemandRate"] as? Number)?.toString() ?: "0"

                appCommission = (data["appCommission"] as? Number)?.toString() ?: "0"
                adminOrderFee = (data["adminOrderFee"] as? Number)?.toString() ?: "0"

                val slotsStr = data["customHoursPricing"] as? String
                val parsedSlots = mutableListOf<CustomPriceSlot>()
                if (!slotsStr.isNullOrEmpty()) {
                    val slotsArray = JSONArray(slotsStr)
                    for (i in 0 until slotsArray.length()) {
                        val slotObj = slotsArray.getJSONObject(i)
                        parsedSlots.add(
                            CustomPriceSlot(
                                startTime = slotObj.optInt("startTime", 0),
                                endTime = slotObj.optInt("endTime", 0),
                                perKmRate = slotObj.optInt("perKmRate", 0),
                                extraChargeStart = slotObj.optInt("extraChargeStart", 0)
                            )
                        )
                    }
                }
                customSlots = parsedSlots

                val customChargesStr = data["customExtraCharges"] as? String
                val tempCharges = mutableListOf<Pair<String, Int>>()
                if (!customChargesStr.isNullOrEmpty()) {
                    val customChargesObj = JSONObject(customChargesStr)
                    val keys = customChargesObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = customChargesObj.getInt(key)
                        when {
                            key == "သုံးပင်ထောက်" -> threeWheelStandRate = value.toString()
                            key == "အသွားအပြန်" -> roundTripRate = value.toString()
                            key.startsWith("__MP_EXTRA_SLOT_1__|") -> {
                                driverExtraSlot1Name = key.substringAfter("|").trim()
                                driverExtraSlot1Price = value.coerceAtLeast(0).toString()
                            }
                            key.startsWith("__MP_EXTRA_SLOT_2__|") -> {
                                driverExtraSlot2Name = key.substringAfter("|").trim()
                                driverExtraSlot2Price = value.coerceAtLeast(0).toString()
                            }
                            else -> tempCharges.add(Pair(key, value))
                        }
                    }
                }
                customExtraChargesList = tempCharges
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            com.taxi.core.core.logging.AppLog.w("PriceSettings", "Failed to load COL_SETTINGS", e)
            val errMsg = if (isEnglishMode) {
                "Failed to load latest price settings: ${e.message ?: "Check connection"}"
            } else {
                "လက်ရှိ စျေးနှုန်းဆက်တင်များ ဖတ်၍မရပါ: ${e.message ?: "ကွန်ရက်စစ်ဆေးပါ"}"
            }
            loadError = errMsg
            Toast.makeText(context, errMsg, Toast.LENGTH_LONG).show()
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (isEnglishMode) "Pricing Settings" else "စျေးနှုန်း သတ်မှတ်ရန်",
                        fontWeight = FontWeight.Bold,
                        color = com.chris.mingalarpar.ui.theme.MPBrand.White
                    )
                },
                navigationIcon = {
                    IconButton(enabled = !isSaving, onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            "",
                            tint = com.chris.mingalarpar.ui.theme.MPBrand.White
                        )
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = PrimaryColor)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BackgroundColor)
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
            ) {
                loadError?.let { err ->
                    Text(
                        text = err,
                        color = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                // ================== ၁။ ပုံမှန်အချိန် စျေးနှုန်းများ ==================
                Card(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            if (isEnglishMode) "Normal Hours Pricing" else "ပုံမှန် အချိန် စျေးနှုန်းများ",
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 18.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        OutlinedTextField(
                            value = perKmRate,
                            onValueChange = { perKmRate = it },
                            label = { Text(if (isEnglishMode) "Price per Km" else "၁ ကီလိုမီတာ ကျသင့်ငွေ") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = extraChargeStart,
                            onValueChange = { extraChargeStart = it },
                            label = { Text(if (isEnglishMode) "Starting Fare" else "စတက်စျေး") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = waitingRatePerMin,
                            onValueChange = { waitingRatePerMin = it },
                            label = { Text(if (isEnglishMode) "Wait Rate / min" else "စောင့်ဆိုင်းခ (၁ မိနစ် ကျသင့်ငွေ)") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                    }
                }

                // ================== ၂။ Custom အချိန် စျေးနှုန်းများ ==================
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            if (isEnglishMode) "Custom Hours Pricing" else "Custom အချိန် စျေးနှုန်းများ",
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 18.sp
                        )
                        Text(
                            "ဤနေရာတွင် မသတ်မှတ်ထားသော အချိန်များဆိုပါက 'ပုံမှန်စျေးနှုန်း' အတိုင်းသာ သွားပါမည်။",
                            fontSize = 12.sp,
                            color = Color.Gray,
                            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
                        )

                        // Input Form
                        Row(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = inputStartTime,
                                onValueChange = { inputStartTime = it },
                                label = { Text(com.chris.mingalarpar.utils.AppText.t("Start Time (0-23)", "စတင်ချိန် (0-23)")) },
                                modifier = Modifier.weight(1f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(
                                value = inputEndTime,
                                onValueChange = { inputEndTime = it },
                                label = { Text(com.chris.mingalarpar.utils.AppText.t("End Time (0-23)", "ပြီးဆုံးချိန် (0-23)")) },
                                modifier = Modifier.weight(1f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = inputKmRate,
                                onValueChange = { inputKmRate = it },
                                label = { Text("၁ ကီလို ကျသင့်ငွေ") },
                                modifier = Modifier.weight(1f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(
                                value = inputStartFare,
                                onValueChange = { inputStartFare = it },
                                label = { Text(com.chris.mingalarpar.utils.AppText.t("Starting Fare", "စတက်စျေး")) },
                                modifier = Modifier.weight(1f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                val st = inputStartTime.toIntOrNull()
                                val et = inputEndTime.toIntOrNull()
                                val km = inputKmRate.toIntOrNull()
                                val base = inputStartFare.toIntOrNull()

                                if (st != null && et != null && km != null && base != null && st in 0..23 && et in 0..23) {
                                    val newSlot = CustomPriceSlot(startTime = st, endTime = et, perKmRate = km, extraChargeStart = base)
                                    customSlots = customSlots + newSlot

                                    inputStartTime = ""
                                    inputEndTime = ""
                                    inputKmRate = ""
                                    inputStartFare = ""
                                } else {
                                    Toast.makeText(context, "အချက်အလက်များ မှားယွင်းနေပါသည်။", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF009688)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (isEnglishMode) "Add Time Slot" else "အချိန်နှင့် စျေးနှုန်း အသစ်ထည့်မည်")
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Table List View for Custom Slots
                        if (customSlots.isNotEmpty()) {
                            Text("သတ်မှတ်ထားသော စျေးနှုန်းများ:", fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 14.sp)
                            Spacer(modifier = Modifier.height(8.dp))
                            customSlots.forEachIndexed { index, slot ->
                                Card(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF3F4F6)),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(com.chris.mingalarpar.utils.AppText.t("No. ${index + 1}", "အမှတ် ${index + 1}"), fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 12.sp)
                                            Text(com.chris.mingalarpar.utils.AppText.t("Start: ${slot.startTime}:00 | End: ${slot.endTime}:00", "စတင်: ${slot.startTime}:00 | ပြီးဆုံး: ${slot.endTime}:00"), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                            Text(com.chris.mingalarpar.utils.AppText.t("Km Rate: ${slot.perKmRate} Ks | Base: ${slot.extraChargeStart} Ks", "တစ်ကီလိုမီတာနှုန်း: ${slot.perKmRate} ကျပ် | အခြေခံ: ${slot.extraChargeStart} ကျပ်"), fontSize = 12.sp, color = Color.DarkGray)
                                        }
                                        IconButton(onClick = {
                                            val updatedList = customSlots.toMutableList()
                                            updatedList.removeAt(index)
                                            customSlots = updatedList
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = com.chris.mingalarpar.utils.AppText.t("Delete", "ဖျက်မည်"), tint = com.chris.mingalarpar.ui.theme.MPBrand.Danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ================== ၃။ အပိုဆောင်းကြေးများ (Default + Custom) ==================
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            if (isEnglishMode) "Extra Charges" else "အပိုဆောင်းကြေးများ (Extra Charges)",
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 18.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        // 3.1 Default Charges
                        Text("ပုံသေ သတ်မှတ်ချက်များ", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = demandFee, onValueChange = { demandFee = it }, label = { Text("Demand အပိုကြေး") }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = extraDropOffRate, onValueChange = { extraDropOffRate = it }, label = { Text("တစ်နေရာဆင်း/ကြို (Drop Off)") }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = extraCargoRate, onValueChange = { extraCargoRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Extra cargo", "ကုန်ပို (ကုန်ပို)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = extraPassengerRate, onValueChange = { extraPassengerRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Extra passenger", "လူပို (လူပို)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = petRate, onValueChange = { petRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Pet", "ခွေး/ကြောင် (အိမ်မွေးတိရစ္ဆာန်)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = tollGateRate, onValueChange = { tollGateRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Toll gate", "ဂိတ်ကြေး (ဂိတ်ကြေး)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = riverCrossingRate, onValueChange = { riverCrossingRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("🌉 Thanlyin / Dala", "🌉 သန်လျင် / ဒလ")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = busInterchangeRate, onValueChange = { busInterchangeRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Bus station", "ကားကွင်း (ကားကွင်း)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = airportRate, onValueChange = { airportRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("Airport", "လေဆိပ်ကွင်း (လေဆိပ်)")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(value = highDemandRate, onValueChange = { highDemandRate = it }, label = { Text(com.chris.mingalarpar.utils.AppText.t("High Demand", "လိုအပ်ချက်မြင့်")) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = threeWheelStandRate,
                            onValueChange = { threeWheelStandRate = it },
                            label = { Text(com.chris.mingalarpar.utils.AppText.t("Single stop", "တစ်ပင်ထောက်")) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = roundTripRate,
                            onValueChange = { roundTripRate = it },
                            label = { Text("အသွားအပြန်") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )

                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(16.dp))

                        // 3.2 Dynamic Custom Charges
                        Text(
                            if (isEnglishMode) "Add Extra Charges" else "အပိုဆောင်းကြေးများ ထည့်ရန်",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = PrimaryColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            com.chris.mingalarpar.utils.AppText.t(
                                "Each extra slot has exactly two inputs: name and price.",
                                "အပိုဆောင်းကြေးတစ်ခုစီတွင် အမည်နှင့် စျေးနှုန်း Box ၂ ခုသာ ထည့်ပါ။"
                            ),
                            fontSize = 12.sp,
                            color = Color.Gray
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
                            ),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                com.chris.mingalarpar.ui.theme.MPBrand.Divider
                            )
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    com.chris.mingalarpar.utils.AppText.t(
                                        "Driver Extra Slot 1",
                                        "ယာဉ်မောင်း အပိုဆောင်းကြေး ၁"
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryColor
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedTextField(
                                        value = driverExtraSlot1Name,
                                        onValueChange = { driverExtraSlot1Name = it.take(80) },
                                        label = {
                                            Text(
                                                com.chris.mingalarpar.utils.AppText.t(
                                                    "Name",
                                                    "အမည်"
                                                )
                                            )
                                        },
                                        modifier = Modifier.weight(1.45f),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = driverExtraSlot1Price,
                                        onValueChange = {
                                            driverExtraSlot1Price = it.filter(Char::isDigit).take(9)
                                        },
                                        label = {
                                            Text(
                                                com.chris.mingalarpar.utils.AppText.t(
                                                    "Price",
                                                    "စျေးနှုန်း"
                                                )
                                            )
                                        },
                                        suffix = { Text("Ks") },
                                        modifier = Modifier.weight(1f),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Number
                                        )
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
                            ),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                com.chris.mingalarpar.ui.theme.MPBrand.Divider
                            )
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    com.chris.mingalarpar.utils.AppText.t(
                                        "Driver Extra Slot 2",
                                        "ယာဉ်မောင်း အပိုဆောင်းကြေး ၂"
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryColor
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedTextField(
                                        value = driverExtraSlot2Name,
                                        onValueChange = { driverExtraSlot2Name = it.take(80) },
                                        label = {
                                            Text(
                                                com.chris.mingalarpar.utils.AppText.t(
                                                    "Name",
                                                    "အမည်"
                                                )
                                            )
                                        },
                                        modifier = Modifier.weight(1.45f),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = driverExtraSlot2Price,
                                        onValueChange = {
                                            driverExtraSlot2Price = it.filter(Char::isDigit).take(9)
                                        },
                                        label = {
                                            Text(
                                                com.chris.mingalarpar.utils.AppText.t(
                                                    "Price",
                                                    "စျေးနှုန်း"
                                                )
                                            )
                                        },
                                        suffix = { Text("Ks") },
                                        modifier = Modifier.weight(1f),
                                        shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            keyboardType = KeyboardType.Number
                                        )
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider()
                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            com.chris.mingalarpar.utils.AppText.t(
                                "Add another custom charge",
                                "အခြား စိတ်ကြိုက်အပိုဆောင်းကြေး ထည့်ရန်"
                            ),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = inputNewChargeName,
                                onValueChange = { inputNewChargeName = it.take(80) },
                                label = {
                                    Text(
                                        com.chris.mingalarpar.utils.AppText.t(
                                            "Name",
                                            "အမည်"
                                        )
                                    )
                                },
                                modifier = Modifier.weight(1.45f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = inputNewChargePrice,
                                onValueChange = {
                                    inputNewChargePrice = it.filter(Char::isDigit).take(9)
                                },
                                label = {
                                    Text(
                                        com.chris.mingalarpar.utils.AppText.t(
                                            "Price",
                                            "စျေးနှုန်း"
                                        )
                                    )
                                },
                                suffix = { Text("Ks") },
                                modifier = Modifier.weight(1f),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number
                                )
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                val name = inputNewChargeName.trim()
                                val price = inputNewChargePrice.toIntOrNull()

                                if (name in setOf("သုံးပင်ထောက်", "အသွားအပြန်")) {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Edit this name in the fixed-price section.", "ဒီအမည်ကို ပုံသေစျေးနှုန်းနေရာမှာ ပြင်ပါ။"), Toast.LENGTH_SHORT).show()
                                } else if (name.isNotEmpty() && price != null) {
                                    val currentList = customExtraChargesList.toMutableList()
                                    val existingIndex = currentList.indexOfFirst { it.first == name }
                                    if (existingIndex != -1) {
                                        currentList[existingIndex] = Pair(name, price)
                                    } else {
                                        currentList.add(Pair(name, price))
                                    }
                                    customExtraChargesList = currentList
                                    inputNewChargeName = ""
                                    inputNewChargePrice = ""
                                } else {
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Please complete all information.", "အချက်အလက်များ ပြည့်စုံစွာ ထည့်ပါ။"), Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE91E63)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(com.chris.mingalarpar.utils.AppText.t("Add to list", "စာရင်းသို့ ပေါင်းထည့်မည်"), color = Color.White)
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        if (customExtraChargesList.isNotEmpty()) {
                            Text(com.chris.mingalarpar.utils.AppText.t("Configured custom charges:", "သတ်မှတ်ထားသော စိတ်ကြိုက်ကြေးများ:"), fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 14.sp)
                            Spacer(modifier = Modifier.height(8.dp))
                            customExtraChargesList.forEachIndexed { index, charge ->
                                Card(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFCE4EC)),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(charge.first, fontWeight = FontWeight.Bold, color = PrimaryColor, fontSize = 14.sp)
                                            Text("${charge.second} Ks", fontSize = 14.sp, color = Color.DarkGray)
                                        }
                                        IconButton(onClick = {
                                            val updatedList = customExtraChargesList.toMutableList()
                                            updatedList.removeAt(index)
                                            customExtraChargesList = updatedList
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = com.chris.mingalarpar.utils.AppText.t("Delete", "ဖျက်မည်"), tint = com.chris.mingalarpar.ui.theme.MPBrand.Danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // ================== ၄။ App Settings (Commissions) ==================
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                    colors = CardDefaults.cardColors(containerColor = SurfaceColor),
                    border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                    elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            if (isEnglishMode) "System Commissions" else "စနစ် ကော်မရှင် သတ်မှတ်ချက်များ",
                            fontWeight = FontWeight.Bold,
                            color = PrimaryColor,
                            fontSize = 18.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        OutlinedTextField(
                            value = appCommission,
                            onValueChange = { appCommission = it },
                            label = { Text("App Commission (Ks)") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = adminOrderFee,
                            onValueChange = { adminOrderFee = it },
                            label = { Text(com.chris.mingalarpar.utils.AppText.t("Admin Order Commission", "အက်ဒမင် အော်ဒါ ကော်မရှင်")) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))

                Button(
                    enabled = !isSaving,
                    onClick = {
                        if (isSaving) return@Button
                        isSaving = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val driverSlot1Name = driverExtraSlot1Name.trim()
                                    val driverSlot1Price = driverExtraSlot1Price.toIntOrNull()
                                    val driverSlot2Name = driverExtraSlot2Name.trim()
                                    val driverSlot2Price = driverExtraSlot2Price.toIntOrNull()
                                    require((driverSlot1Name.isBlank() && driverExtraSlot1Price.isBlank()) || (driverSlot1Name.isNotBlank() && driverSlot1Price != null)) { "Driver Extra Slot 1 requires both name and price" }
                                    require((driverSlot2Name.isBlank() && driverExtraSlot2Price.isBlank()) || (driverSlot2Name.isNotBlank() && driverSlot2Price != null)) { "Driver Extra Slot 2 requires both name and price" }
                                    require(driverSlot1Name.isBlank() || driverSlot2Name.isBlank() || driverSlot1Name != driverSlot2Name) { "Driver Extra Slot names must be different" }
                                    val driverSlotExtras = buildList<Pair<String, Int>> {
                                        if (driverSlot1Name.isNotBlank() && driverSlot1Price != null) add(Pair(driverSlot1Name, driverSlot1Price.coerceAtLeast(0)))
                                        if (driverSlot2Name.isNotBlank() && driverSlot2Price != null) add(Pair(driverSlot2Name, driverSlot2Price.coerceAtLeast(0)))
                                    }
                                    val candidate = AppSettings(
                                        perKmRate = perKmRate.toIntOrNull()
                                            ?: error("Price per Km must be a number"),
                                        waitingRatePerMin = waitingRatePerMin.toIntOrNull()
                                            ?: error("Waiting rate must be a number"),
                                        extraChargeStart = extraChargeStart.toIntOrNull()
                                            ?: error("Starting fare must be a number"),
                                        demandFee = demandFee.toIntOrNull() ?: error("Demand fee must be a number"),
                                        extraDropOffRate = extraDropOffRate.toIntOrNull() ?: error("Drop-off rate must be a number"),
                                        extraCargoRate = extraCargoRate.toIntOrNull() ?: error("Cargo rate must be a number"),
                                        extraPassengerRate = extraPassengerRate.toIntOrNull() ?: error("Passenger rate must be a number"),
                                        petRate = petRate.toIntOrNull() ?: error("Pet rate must be a number"),
                                        tollGateRate = tollGateRate.toIntOrNull() ?: error("Toll rate must be a number"),
                                        riverCrossingRate = riverCrossingRate.toIntOrNull() ?: error("River-crossing rate must be a number"),
                                        busInterchangeRate = busInterchangeRate.toIntOrNull() ?: error("Bus-station rate must be a number"),
                                        airportRate = airportRate.toIntOrNull() ?: error("Airport rate must be a number"),
                                        highDemandRate = highDemandRate.toIntOrNull() ?: error("High-demand rate must be a number"),
                                        threeWheelStandRate = threeWheelStandRate.toIntOrNull() ?: error("Three-wheel stand rate must be a number"),
                                        roundTripRate = roundTripRate.toIntOrNull() ?: error("Round-trip rate must be a number"),
                                        appCommission = appCommission.toIntOrNull() ?: error("App commission must be a number"),
                                        adminOrderFee = adminOrderFee.toIntOrNull() ?: error("Admin commission must be a number"),
                                        customSlots = customSlots,
                                        driverExtraSlot1Name = driverSlot1Name,
                                        driverExtraSlot1Price = driverSlot1Price ?: 0,
                                        driverExtraSlot2Name = driverSlot2Name,
                                        driverExtraSlot2Price = driverSlot2Price ?: 0,
                                        customExtraCharges = customExtraChargesList + driverSlotExtras
                                    )
                                    require(candidate.appCommission >= 0 && candidate.adminOrderFee >= 0) {
                                        "Commissions cannot be negative"
                                    }
                                    customSlots.forEach { slot ->
                                        require(slot.perKmRate >= 0 && slot.perKmRate % 10 == 0) {
                                            "Every custom Price per Km must be divisible by 10"
                                        }
                                        require(slot.extraChargeStart >= 0) { "Custom Starting Fare cannot be negative" }
                                    }
                                    FareEngine.lockPricing(candidate, System.currentTimeMillis())

                                    val dataMap = mutableMapOf<String, Any>()
                                    dataMap["perKmRate"] = candidate.perKmRate
                                    dataMap["extraChargeStart"] = candidate.extraChargeStart
                                    dataMap["waitingRatePerMin"] = candidate.waitingRatePerMin

                                    val jsonArray = JSONArray()
                                    customSlots.forEach { slot ->
                                        val jsonObj = JSONObject()
                                        jsonObj.put("startTime", slot.startTime)
                                        jsonObj.put("endTime", slot.endTime)
                                        jsonObj.put("perKmRate", slot.perKmRate)
                                        jsonObj.put("extraChargeStart", slot.extraChargeStart)
                                        jsonArray.put(jsonObj)
                                    }
                                    dataMap["customHoursPricing"] = jsonArray.toString()

                                    dataMap["demandFee"] = demandFee.toIntOrNull() ?: 0
                                    dataMap["extraDropOffRate"] = extraDropOffRate.toIntOrNull() ?: 0
                                    dataMap["extraCargoRate"] = extraCargoRate.toIntOrNull() ?: 0
                                    dataMap["extraPassengerRate"] = extraPassengerRate.toIntOrNull() ?: 0
                                    dataMap["petRate"] = petRate.toIntOrNull() ?: 0
                                    dataMap["tollGateRate"] = tollGateRate.toIntOrNull() ?: 0
                                    dataMap["riverCrossingRate"] = riverCrossingRate.toIntOrNull() ?: 0
                                    dataMap["busInterchangeRate"] = busInterchangeRate.toIntOrNull() ?: 0
                                    dataMap["airportRate"] = airportRate.toIntOrNull() ?: 0
                                    dataMap["highDemandRate"] = highDemandRate.toIntOrNull() ?: 0

                                    val customChargesJsonObj = JSONObject()
                                    if (driverSlot1Name.isNotBlank() && driverSlot1Price != null) customChargesJsonObj.put("__MP_EXTRA_SLOT_1__|" + driverSlot1Name, driverSlot1Price.coerceAtLeast(0))
                                    if (driverSlot2Name.isNotBlank() && driverSlot2Price != null) customChargesJsonObj.put("__MP_EXTRA_SLOT_2__|" + driverSlot2Name, driverSlot2Price.coerceAtLeast(0))
                                    // Reuse the existing customExtraCharges JSON field so no Appwrite schema
                                    // mutation is required for these two production price settings.
                                    customChargesJsonObj.put("သုံးပင်ထောက်", candidate.threeWheelStandRate)
                                    customChargesJsonObj.put("အသွားအပြန်", candidate.roundTripRate)
                                    customExtraChargesList.forEach { charge ->
                                        customChargesJsonObj.put(charge.first, charge.second)
                                    }
                                    dataMap["customExtraCharges"] = customChargesJsonObj.toString()

                                    dataMap["appCommission"] = appCommission.toIntOrNull() ?: 0
                                    dataMap["adminOrderFee"] = adminOrderFee.toIntOrNull() ?: 0

                                    if (settingsDocumentId != null) {
                                        AppwriteClient.databases.updateDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_SETTINGS,
                                            documentId = settingsDocumentId!!,
                                            data = dataMap
                                        )
                                    } else {
                                        AppwriteClient.databases.createDocument(
                                            databaseId = AppwriteClient.DATABASE_ID,
                                            collectionId = AppwriteClient.COL_SETTINGS,
                                            documentId = ID.unique(),
                                            data = dataMap
                                        )
                                    }
                                }
                                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("saved to server.", "ဆာဗာသို့ သိမ်းဆည်းပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
                                onBack()
                            } catch (e: Exception) {
                                Toast.makeText(context, "သိမ်းဆည်းရာတွင် အမှားဖြစ်နေပါသည်: ${e.message}", Toast.LENGTH_SHORT).show()
                            } finally {
                                isSaving = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(54.dp),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = SecondaryColor
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            if (isEnglishMode) "Saving..." else "သိမ်းဆည်းနေသည်...",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = SecondaryColor
                        )
                    } else {
                        Text(
                            if (isEnglishMode) "Save Changes" else "ပြောင်းလဲမှုများကို သိမ်းမည်",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = SecondaryColor
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}
