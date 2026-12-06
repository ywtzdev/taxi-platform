package com.taxi.core.utils

import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.floor

object FareEngine {
    const val DISTANCE_STEP_KM = 0.1
    const val FREE_WAIT_SECONDS = 10 * 60
    private const val MAX_COMPONENT_KS = 100_000_000
    private const val DISTANCE_EPSILON_KM = 1e-7
    private val yangonTimeZone: TimeZone = TimeZone.getTimeZone("Asia/Yangon")

    data class PricingSnapshot(
        val startFare: Int,
        val ratePerKm: Int,
        val waitingRatePerMinute: Int,
        val selectedSlotId: String,
        val extraRates: Map<String, Int>
    )

    data class ExtraLine(
        val name: String,
        val count: Int,
        val unitRate: Int,
        val amount: Int
    )

    data class FareBreakdown(
        val startFare: Int,
        val distanceSteps100m: Int,
        val distanceFare: Int,
        val waitingFare: Int,
        val extraLines: List<ExtraLine>,
        val extraFare: Int,
        val meterSubtotal: Int
    )

    fun lockPricing(settings: AppSettings, startedAtMillis: Long): PricingSnapshot {
        validateSettings(settings)
        val slot = selectSlot(settings.customSlots, startedAtMillis)
        val startFare = nonNegative(slot?.extraChargeStart ?: settings.extraChargeStart, "startFare")
        val perKm = nonNegative(slot?.perKmRate ?: settings.perKmRate, "ratePerKm")
        require(perKm % 10 == 0) { "Price per Km must be divisible by 10" }
        return PricingSnapshot(
            startFare = startFare,
            ratePerKm = perKm,
            waitingRatePerMinute = nonNegative(settings.waitingRatePerMin, "waitingRatePerMinute"),
            selectedSlotId = slot?.id.orEmpty(),
            extraRates = buildExtraRates(settings)
        )
    }

    fun validateSettings(settings: AppSettings) {
        nonNegative(settings.extraChargeStart, "startFare")
        nonNegative(settings.perKmRate, "ratePerKm")
        require(settings.perKmRate % 10 == 0) { "Price per Km must be divisible by 10" }
        nonNegative(settings.waitingRatePerMin, "waitingRatePerMinute")
        buildExtraRates(settings)

        settings.customSlots.forEach { slot ->
            require(slot.startTime in 0..23 && slot.endTime in 0..23) {
                "Custom price slot hours must be between 0 and 23"
            }
            nonNegative(slot.extraChargeStart, "customStartFare")
            nonNegative(slot.perKmRate, "customRatePerKm")
            require(slot.perKmRate % 10 == 0) {
                "Every custom Price per Km must be divisible by 10"
            }
        }
        for (minute in 0 until 24 * 60) {
            val matches = settings.customSlots.count { slot -> slotMatchesMinute(slot, minute) }
            require(matches <= 1) { "Custom price slots must not overlap" }
        }
    }

    fun calculate(
        distanceKm: Double,
        waitingSeconds: Int,
        extraCounts: Map<String, Int>,
        pricing: PricingSnapshot
    ): FareBreakdown {
        require(distanceKm.isFinite() && distanceKm >= 0.0) { "Distance must be finite and non-negative" }
        val steps = floor((distanceKm + DISTANCE_EPSILON_KM) / DISTANCE_STEP_KM)
            .toLong()
            .coerceIn(0L, Int.MAX_VALUE.toLong())
            .toInt()
        val ratePerStep = pricing.ratePerKm / 10
        val distanceFare = safeMoney(steps.toLong() * ratePerStep, "distanceFare")
        val chargeableMinutes = ((waitingSeconds.coerceAtLeast(0) - FREE_WAIT_SECONDS) / 60)
            .coerceAtLeast(0)
        val waitingFare = safeMoney(
            chargeableMinutes.toLong() * pricing.waitingRatePerMinute,
            "waitingFare"
        )
        val lines = extraCounts.entries
            .asSequence()
            .mapNotNull { (rawName, rawCount) ->
                val name = rawName.trim()
                val count = rawCount.coerceAtLeast(0)
                if (name.isBlank() || count == 0) return@mapNotNull null
                val unitRate = pricing.extraRates[name]
                    ?: throw IllegalArgumentException("Unknown extra charge: $name")
                if (unitRate == 0) return@mapNotNull null
                require(count <= 100) { "Extra charge count is too high: $name" }
                ExtraLine(
                    name = name,
                    count = count,
                    unitRate = unitRate,
                    amount = safeMoney(count.toLong() * unitRate, "extra:$name")
                )
            }
            .sortedBy { it.name }
            .toList()
        val extraFare = safeMoney(lines.sumOf { it.amount.toLong() }, "extraFare")
        val subtotal = safeMoney(
            pricing.startFare.toLong() + distanceFare + waitingFare + extraFare,
            "meterSubtotal"
        )
        return FareBreakdown(
            startFare = pricing.startFare,
            distanceSteps100m = steps,
            distanceFare = distanceFare,
            waitingFare = waitingFare,
            extraLines = lines,
            extraFare = extraFare,
            meterSubtotal = subtotal
        )
    }

    fun calculateExtras(extraCounts: Map<String, Int>, settings: AppSettings): Int =
        calculate(
            distanceKm = 0.0,
            waitingSeconds = 0,
            extraCounts = extraCounts,
            pricing = lockPricing(settings, System.currentTimeMillis()).copy(startFare = 0)
        ).extraFare

    private fun selectSlot(slots: List<CustomPriceSlot>, startedAtMillis: Long): CustomPriceSlot? {
        val calendar = Calendar.getInstance(yangonTimeZone).apply { timeInMillis = startedAtMillis }
        val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        return slots.firstOrNull { slot -> slotMatchesMinute(slot, minuteOfDay) }
    }

    private fun slotMatchesMinute(slot: CustomPriceSlot, minuteOfDay: Int): Boolean {
        val start = slot.startTime * 60
        val end = slot.endTime * 60
        return when {
            start < end -> minuteOfDay in start until end
            start > end -> minuteOfDay >= start || minuteOfDay < end
            else -> minuteOfDay / 60 == slot.startTime
        }
    }

    private fun buildExtraRates(settings: AppSettings): Map<String, Int> {
        val rates = linkedMapOf(
            "တစ်နေရာဆင်း/ကြို (Drop Off)" to settings.extraDropOffRate,
            "ကုန်ပို (Extra Cargo)" to settings.extraCargoRate,
            "လူပို (Extra Passenger)" to settings.extraPassengerRate,
            "ခွေး/ကြောင် (Pet)" to settings.petRate,
            "ဂိတ်ကြေး (Toll Gate)" to settings.tollGateRate,
            "သန်လျင်/ဒလ" to settings.riverCrossingRate,
            "ကားကွင်း (Bus Station)" to settings.busInterchangeRate,
            "လေဆိပ်ကွင်း (Airport)" to settings.airportRate,
            "High Demand" to settings.highDemandRate,
            "သုံးပင်ထောက်" to settings.threeWheelStandRate,
            "အသွားအပြန်" to settings.roundTripRate
        ).mapValuesTo(linkedMapOf()) { (_, value) -> nonNegative(value, "extraRate") }
        // Keep old saved trips/count maps billable after the display-name migration.
        rates["ကမ်းကူး (River Crossing)"] = nonNegative(settings.riverCrossingRate, "extraRate")
        val customNames = mutableSetOf<String>()
        settings.customExtraCharges.forEach { (rawName, rawRate) ->
            val name = rawName.trim()
            require(name.isNotEmpty()) { "Custom extra charge name cannot be blank" }
            require(name !in rates && customNames.add(name)) { "Extra charge names must be unique: $name" }
            rates[name] = nonNegative(rawRate, "customExtraRate")
        }
        return rates
    }

    private fun nonNegative(value: Int, field: String): Int {
        require(value >= 0) { "$field cannot be negative" }
        require(value <= MAX_COMPONENT_KS) { "$field is too large" }
        return value
    }

    private fun safeMoney(value: Long, field: String): Int {
        require(value in 0..MAX_COMPONENT_KS.toLong()) { "$field is outside the supported range" }
        return value.toInt()
    }
}
