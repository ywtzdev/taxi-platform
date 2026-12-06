package com.chris.mingalarpar.repository

import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.AppSyncCoordinator
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

class SettingsRepository {

    fun getSettingsFlow(): Flow<AppSettings> = flow {
        var handledRefreshVersion = AppSyncCoordinator.refreshVersion.value
        while (coroutineContext.isActive) {
            AppSyncCoordinator.isForeground.filter { it }.first()
            try {
                val result = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_SETTINGS,
                    queries = listOf(Query.limit(1))
                )

                if (result.documents.isNotEmpty()) {
                    val doc = result.documents.first()
                    val data = doc.data

                    // 🚀 Fetch Custom Time Slots Array (Parsed from String if needed)
                    val customStr = data["customHoursPricing"] as? String
                    val customArray = if (!customStr.isNullOrEmpty()) JSONArray(customStr) else null
                    val slots = mutableListOf<CustomPriceSlot>()

                    if (customArray != null) {
                        for (i in 0 until customArray.length()) {
                            val jsonObj = customArray.getJSONObject(i)
                            slots.add(
                                CustomPriceSlot(
                                    startTime = jsonObj.getInt("startTime"),
                                    endTime = jsonObj.getInt("endTime"),
                                    perKmRate = jsonObj.getInt("perKmRate"),
                                    extraChargeStart = jsonObj.getInt("extraChargeStart")
                                )
                            )
                        }
                    }

                    // 🚀 Fetch Custom Extra Charges
                    val extraChargesStr = data["customExtraCharges"] as? String
                    val customChargesObj = if (!extraChargesStr.isNullOrEmpty()) JSONObject(extraChargesStr) else null
                    val tempCharges = mutableListOf<Pair<String, Int>>()
                    var driverExtraSlot1Name = ""
                    var driverExtraSlot1Price = 0
                    var driverExtraSlot2Name = ""
                    var driverExtraSlot2Price = 0
                    var threeWheelStandRate = 2_000
                    var roundTripRate = 2_000

                    if (customChargesObj != null) {
                        val keys = customChargesObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            // Skip BEFORE parsing: malformed timing values are not fares.
                            if (key == "__MP_ORDER_DISTANCE_WAVE_SECONDS__" ||
                                key == com.chris.mingalarpar.utils.GlobalStaffWaitInputPolicy.KEY) continue
                            val value = customChargesObj.getInt(key)
                            when {

                                key == "သုံးပင်ထောက်" -> threeWheelStandRate = value
                                key == "အသွားအပြန်" -> roundTripRate = value
                                key.startsWith("__MP_EXTRA_SLOT_1__|") -> {
                                    val slotName = key.substringAfter("|").trim()
                                    if (slotName.isNotEmpty()) {
                                        driverExtraSlot1Name = slotName
                                        driverExtraSlot1Price = value.coerceAtLeast(0)
                                        tempCharges.add(Pair(slotName, value.coerceAtLeast(0)))
                                    }
                                }
                                key.startsWith("__MP_EXTRA_SLOT_2__|") -> {
                                    val slotName = key.substringAfter("|").trim()
                                    if (slotName.isNotEmpty()) {
                                        driverExtraSlot2Name = slotName
                                        driverExtraSlot2Price = value.coerceAtLeast(0)
                                        tempCharges.add(Pair(slotName, value.coerceAtLeast(0)))
                                    }
                                }
                                else -> tempCharges.add(Pair(key, value))
                            }
                        }
                    }

                    val settings = AppSettings(
                        perKmRate = (data["perKmRate"] as? Number)?.toInt() ?: 1000,
                        waitingRatePerMin = (data["waitingRatePerMin"] as? Number)?.toInt() ?: 150,
                        extraChargeStart = (data["extraChargeStart"] as? Number)?.toInt() ?: 7000,
                        demandFee = (data["demandFee"] as? Number)?.toInt() ?: 1000,
                        nightPerKmRate = (data["nightPerKmRate"] as? Number)?.toInt() ?: 1500,
                        nightExtraChargeStart = (data["nightExtraChargeStart"] as? Number)?.toInt() ?: 10000,
                        nightDemandFee = (data["nightDemandFee"] as? Number)?.toInt() ?: 1500,
                        nightStartTime = (data["nightStartTime"] as? Number)?.toInt() ?: 0,
                        nightEndTime = (data["nightEndTime"] as? Number)?.toInt() ?: 4,
                        extraDropOffRate = (data["extraDropOffRate"] as? Number)?.toInt() ?: 1000,
                        extraCargoRate = (data["extraCargoRate"] as? Number)?.toInt() ?: 1000,
                        extraPassengerRate = (data["extraPassengerRate"] as? Number)?.toInt() ?: 1000,
                        petRate = (data["petRate"] as? Number)?.toInt() ?: 1000,
                        tollGateRate = (data["tollGateRate"] as? Number)?.toInt() ?: 500,
                        riverCrossingRate = (data["riverCrossingRate"] as? Number)?.toInt() ?: 0,
                        busInterchangeRate = (data["busInterchangeRate"] as? Number)?.toInt() ?: 1000,
                        airportRate = (data["airportRate"] as? Number)?.toInt() ?: 2000,
                        highDemandRate = (data["highDemandRate"] as? Number)?.toInt() ?: 1000,
                        threeWheelStandRate = threeWheelStandRate,
                        roundTripRate = roundTripRate,
                        appCommission = (data["appCommission"] as? Number)?.toInt() ?: 0,
                        adminOrderFee = (data["adminOrderFee"] as? Number)?.toInt() ?: 0,
                        orderIdV2Enabled = data["orderIdV2Enabled"] as? Boolean ?: false,
                        financeV2Enabled = data["financeV2Enabled"] as? Boolean ?: false,
                        cashWithdrawalEnabled = data["cashWithdrawalEnabled"] as? Boolean ?: false,
                        adminCommissionEnabled = data["adminCommissionEnabled"] as? Boolean ?: false,
                        customSlots = slots,
                        driverExtraSlot1Name = driverExtraSlot1Name,
                        driverExtraSlot1Price = driverExtraSlot1Price,
                        driverExtraSlot2Name = driverExtraSlot2Name,
                        driverExtraSlot2Price = driverExtraSlot2Price,
                        customExtraCharges = tempCharges
                    )
                    BackendCapabilityRegistry.updateFrom(settings)
                    emit(settings)
                }
            } catch (e: Exception) {
                com.taxi.core.core.logging.AppLog.w("SettingsRepository", "Handled exception: " + e.javaClass.simpleName, e)
            }
            withTimeoutOrNull(300_000L) {
                AppSyncCoordinator.refreshVersion.first { version ->
                    version != handledRefreshVersion && AppSyncCoordinator.lastRequest.value.refreshSettings
                }
            }
            handledRefreshVersion = AppSyncCoordinator.refreshVersion.value
        }
    }.flowOn(Dispatchers.IO)

    fun saveSettings(settings: AppSettings, onComplete: (Boolean) -> Unit) {
        // Saving logic is handled inside SuperAdminPriceSettingsScreen directly via Appwrite SDK.
    }
}