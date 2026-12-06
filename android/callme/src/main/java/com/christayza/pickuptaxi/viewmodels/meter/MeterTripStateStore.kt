package com.christayza.pickuptaxi.viewmodels.meter

import android.content.Context
import com.taxi.core.models.AppSettings
import com.taxi.core.utils.FareEngine
import com.google.android.gms.maps.model.LatLng
import org.json.JSONObject

internal object MeterTripStateStore {
    private const val PREFS_NAME = "MeterActiveTrip"

    fun save(context: Context, state: PersistedMeterTrip, commitNow: Boolean): Boolean {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("isTracking", state.isTracking)
            .putString("trackingType", state.trackingType)
            .putString("activeOrderId", state.activeOrderId)
            .putBoolean("isDongOrder", state.isDongOrder)
            .putInt("dongPrice", state.dongPrice)
            .putFloat("trackingDistance", state.trackingDistance.toFloat())
            .putInt("trackingFare", state.trackingFare)
            .putInt("serviceFee", state.serviceFee)
            .putLong("tripStartTime", state.tripStartTime)
            .putInt("waitSeconds", state.waitSeconds)
            .putBoolean("waitRunning", state.waitRunning)
            .putString("extraCharges", encodeCountMap(state.extraCharges))
            .putString("removedExtraCharges", encodeCountMap(state.removedExtraCharges))
            .putString("lockedSettings", encodeSettings(state.lockedSettings))
            .putBoolean("startedAsNightTrip", state.startedAsNightTrip)
            .putString("meterOwnerPhoneV2", state.ownerPhone)
            .putString("waitOriginV2", encodePoint(state.waitingOrigin))
            .putString("multiStopOrderV2", state.multiStopOrderId)
            .putInt("multiStopNumberV2", state.multiStopActiveStop)
            .putString("multiStopAnchorV2", encodePoint(state.multiStopAnchor))

        state.startLatLng?.let {
            editor.putLong("startLatBits", java.lang.Double.doubleToRawLongBits(it.latitude))
            editor.putLong("startLngBits", java.lang.Double.doubleToRawLongBits(it.longitude))
        }

        state.lockedPricing?.let { pricing ->
            editor
                .putBoolean("hasLockedPricingV20", true)
                .putInt("lockedStartFareV20", pricing.startFare)
                .putInt("lockedRatePerKmV20", pricing.ratePerKm)
                .putInt("lockedWaitingRateV20", pricing.waitingRatePerMinute)
                .putString("lockedSlotIdV20", pricing.selectedSlotId)
                .putString("lockedExtraRatesV20", encodeCountMap(pricing.extraRates))
        } ?: editor
            .remove("hasLockedPricingV20")
            .remove("lockedStartFareV20")
            .remove("lockedRatePerKmV20")
            .remove("lockedWaitingRateV20")
            .remove("lockedSlotIdV20")
            .remove("lockedExtraRatesV20")

        return if (commitNow) editor.commit() else {
            editor.apply()
            true
        }
    }

    fun restore(context: Context): PersistedMeterTrip? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("isTracking", false)) return null
        val startLatLng = if (prefs.contains("startLatBits") && prefs.contains("startLngBits")) {
            LatLng(
                java.lang.Double.longBitsToDouble(prefs.getLong("startLatBits", 0L)),
                java.lang.Double.longBitsToDouble(prefs.getLong("startLngBits", 0L))
            )
        } else null
        return PersistedMeterTrip(
            isTracking = true,
            ownerPhone = prefs.getString("meterOwnerPhoneV2", "").orEmpty(),
            waitingOrigin = decodePoint(prefs.getString("waitOriginV2", null)),
            multiStopOrderId = prefs.getString("multiStopOrderV2", "").orEmpty(),
            multiStopActiveStop = prefs.getInt("multiStopNumberV2", 0).takeIf { it in 1..6 } ?: 0,
            multiStopAnchor = decodePoint(prefs.getString("multiStopAnchorV2", null)),
            trackingType = prefs.getString("trackingType", "MANUAL") ?: "MANUAL",
            activeOrderId = prefs.getString("activeOrderId", null),
            isDongOrder = prefs.getBoolean("isDongOrder", false),
            dongPrice = prefs.getInt("dongPrice", 0),
            trackingDistance = prefs.getFloat("trackingDistance", 0f).toDouble(),
            trackingFare = prefs.getInt("trackingFare", 0),
            serviceFee = prefs.getInt("serviceFee", 0),
            tripStartTime = prefs.getLong("tripStartTime", System.currentTimeMillis()),
            waitSeconds = prefs.getInt("waitSeconds", 0).coerceAtLeast(0),
            waitRunning = prefs.getBoolean("waitRunning", false),
            extraCharges = decodeCountMap(prefs.getString("extraCharges", null)),
            removedExtraCharges = decodeCountMap(prefs.getString("removedExtraCharges", null)),
            lockedSettings = decodeSettings(prefs.getString("lockedSettings", null)),
            startedAsNightTrip = prefs.getBoolean("startedAsNightTrip", false),
            startLatLng = startLatLng,
            lockedPricing = decodePricing(
                hasPricing = prefs.getBoolean("hasLockedPricingV20", false),
                startFare = prefs.getInt("lockedStartFareV20", -1),
                ratePerKm = prefs.getInt("lockedRatePerKmV20", -1),
                waitingRate = prefs.getInt("lockedWaitingRateV20", -1),
                slotId = prefs.getString("lockedSlotIdV20", "").orEmpty(),
                extraRatesRaw = prefs.getString("lockedExtraRatesV20", "{}")
            )
        )
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun encodePoint(point: LatLng?): String =
        point?.let { "${it.latitude},${it.longitude}" }.orEmpty()

    private fun decodePoint(raw: String?): LatLng? = runCatching {
        val parts = raw.orEmpty().split(',')
        if (parts.size != 2) return@runCatching null
        val lat = parts[0].toDouble()
        val lng = parts[1].toDouble()
        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0 ||
            (lat == 0.0 && lng == 0.0)) return@runCatching null
        LatLng(lat, lng)
    }.getOrNull()

    internal fun encodeSettings(settings: AppSettings?): String {
        if (settings == null) return ""
        return JSONObject().apply {
            put("perKmRate", settings.perKmRate)
            put("waitingRatePerMin", settings.waitingRatePerMin)
            put("extraChargeStart", settings.extraChargeStart)
            put("extraDropOffRate", settings.extraDropOffRate)
            put("extraCargoRate", settings.extraCargoRate)
            put("extraPassengerRate", settings.extraPassengerRate)
            put("petRate", settings.petRate)
            put("tollGateRate", settings.tollGateRate)
            put("riverCrossingRate", settings.riverCrossingRate)
            put("busInterchangeRate", settings.busInterchangeRate)
            put("airportRate", settings.airportRate)
            put("highDemandRate", settings.highDemandRate)
            put("threeWheelStandRate", settings.threeWheelStandRate)
            put("roundTripRate", settings.roundTripRate)
            put("appCommission", settings.appCommission)
            put("adminOrderFee", settings.adminOrderFee)
            put("customExtraCharges", JSONObject(settings.customExtraCharges.toMap()))
        }.toString()
    }

    internal fun decodeSettings(raw: String?): AppSettings? = runCatching {
        if (raw.isNullOrBlank()) return@runCatching null
        val json = JSONObject(raw)
        val customObject = json.optJSONObject("customExtraCharges") ?: JSONObject()
        val custom = buildList {
            val keys = customObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                add(key to customObject.optInt(key, 0))
            }
        }
        AppSettings(
            perKmRate = json.getInt("perKmRate"),
            waitingRatePerMin = json.getInt("waitingRatePerMin"),
            extraChargeStart = json.getInt("extraChargeStart"),
            extraDropOffRate = json.getInt("extraDropOffRate"),
            extraCargoRate = json.getInt("extraCargoRate"),
            extraPassengerRate = json.getInt("extraPassengerRate"),
            petRate = json.getInt("petRate"),
            tollGateRate = json.getInt("tollGateRate"),
            riverCrossingRate = json.getInt("riverCrossingRate"),
            busInterchangeRate = json.getInt("busInterchangeRate"),
            airportRate = json.getInt("airportRate"),
            highDemandRate = json.getInt("highDemandRate"),
            threeWheelStandRate = json.optInt("threeWheelStandRate", 2_000),
            roundTripRate = json.optInt("roundTripRate", 2_000),
            appCommission = json.getInt("appCommission"),
            adminOrderFee = json.getInt("adminOrderFee"),
            customSlots = emptyList(),
            customExtraCharges = custom
        )
    }.getOrNull()

    internal fun decodePricing(
        hasPricing: Boolean,
        startFare: Int,
        ratePerKm: Int,
        waitingRate: Int,
        slotId: String,
        extraRatesRaw: String?
    ): FareEngine.PricingSnapshot? = runCatching {
        if (!hasPricing) return@runCatching null
        require(startFare >= 0)
        require(ratePerKm >= 0 && ratePerKm % 10 == 0)
        require(waitingRate >= 0)
        FareEngine.PricingSnapshot(
            startFare = startFare,
            ratePerKm = ratePerKm,
            waitingRatePerMinute = waitingRate,
            selectedSlotId = slotId,
            extraRates = decodeCountMap(extraRatesRaw)
        )
    }.getOrNull()

    internal fun encodeCountMap(values: Map<String, Int>): String =
        JSONObject(values.mapValues { (_, value) -> value.coerceAtLeast(0) }).toString()

    internal fun decodeCountMap(raw: String?): Map<String, Int> = runCatching {
        if (raw.isNullOrBlank()) return@runCatching emptyMap()
        val json = JSONObject(raw)
        buildMap {
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, json.optInt(key, 0).coerceAtLeast(0))
            }
        }
    }.getOrDefault(emptyMap())
}

internal data class PersistedMeterTrip(
    val isTracking: Boolean,
    val trackingType: String,
    val activeOrderId: String?,
    val isDongOrder: Boolean,
    val dongPrice: Int,
    val trackingDistance: Double,
    val trackingFare: Int,
    val serviceFee: Int,
    val tripStartTime: Long,
    val waitSeconds: Int,
    val waitRunning: Boolean,
    val extraCharges: Map<String, Int>,
    val removedExtraCharges: Map<String, Int>,
    val lockedSettings: AppSettings?,
    val startedAsNightTrip: Boolean,
    val startLatLng: LatLng?,
    val lockedPricing: FareEngine.PricingSnapshot?,
    val ownerPhone: String = "",
    val waitingOrigin: LatLng? = null,
    val multiStopOrderId: String = "",
    val multiStopActiveStop: Int = 0,
    val multiStopAnchor: LatLng? = null
)
