package com.christayza.pickuptaxi.repository

import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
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
                    var threeWheelStandRate = 2_000
                    var roundTripRate = 2_000

                    if (customChargesObj != null) {
                        val keys = customChargesObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val value = customChargesObj.getInt(key)
                            when (key) {
                                "သုံးပင်ထောက်" -> threeWheelStandRate = value
                                "အသွားအပြန်" -> roundTripRate = value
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