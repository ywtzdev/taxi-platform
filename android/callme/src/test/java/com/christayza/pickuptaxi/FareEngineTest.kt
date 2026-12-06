package com.christayza.pickuptaxi

import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import com.taxi.core.utils.FareEngine
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FareEngineTest {
    @Test
    fun distanceIsChargedOnlyForCompleted100mSteps() {
        val pricing = FareEngine.lockPricing(AppSettings(perKmRate = 1_500, extraChargeStart = 7_000), noon())
        assertEquals(7_000, FareEngine.calculate(0.099, 0, emptyMap(), pricing).meterSubtotal)
        assertEquals(7_150, FareEngine.calculate(0.1, 0, emptyMap(), pricing).meterSubtotal)
        assertEquals(7_450, FareEngine.calculate(0.2999999999, 0, emptyMap(), pricing).meterSubtotal)
    }

    @Test
    fun waitingStartsAfterTenCompleteMinutes() {
        val pricing = FareEngine.lockPricing(AppSettings(waitingRatePerMin = 150), noon())
        assertEquals(0, FareEngine.calculate(0.0, 659, emptyMap(), pricing).waitingFare)
        assertEquals(150, FareEngine.calculate(0.0, 660, emptyMap(), pricing).waitingFare)
        assertEquals(300, FareEngine.calculate(0.0, 720, emptyMap(), pricing).waitingFare)
    }

    @Test
    fun builtInAndCustomExtrasAreBothCounted() {
        val settings = AppSettings(
            extraChargeStart = 0,
            tollGateRate = 500,
            customExtraCharges = listOf("Wheelchair" to 750)
        )
        val result = FareEngine.calculate(
            0.0,
            0,
            mapOf("ဂိတ်ကြေး (Toll Gate)" to 2, "Wheelchair" to 1),
            FareEngine.lockPricing(settings, noon())
        )
        assertEquals(1_750, result.extraFare)
    }

    @Test
    fun requestedSpecialExtrasUseConfiguredRates() {
        val pricing = FareEngine.lockPricing(
            AppSettings(
                extraChargeStart = 0,
                threeWheelStandRate = 2_500,
                roundTripRate = 3_500
            ),
            noon()
        )
        val result = FareEngine.calculate(
            0.0,
            0,
            mapOf("သုံးပင်ထောက်" to 1, "အသွားအပြန်" to 1),
            pricing
        )
        assertEquals(6_000, result.extraFare)
        assertEquals(2_500, result.extraLines.first { it.name == "သုံးပင်ထောက်" }.unitRate)
        assertEquals(3_500, result.extraLines.first { it.name == "အသွားအပြန်" }.unitRate)
    }

    @Test
    fun customSlotIsStartInclusiveAndEndExclusive() {
        val settings = AppSettings(
            perKmRate = 1_000,
            extraChargeStart = 7_000,
            customSlots = listOf(CustomPriceSlot(startTime = 22, endTime = 4, perKmRate = 2_000, extraChargeStart = 9_000))
        )
        assertEquals(2_000, FareEngine.lockPricing(settings, atHour(23)).ratePerKm)
        assertEquals(1_000, FareEngine.lockPricing(settings, atHour(4)).ratePerKm)
    }

    @Test
    fun invalidRateCannotSilentlyCreateFractional100mFare() {
        assertThrows(IllegalArgumentException::class.java) {
            FareEngine.lockPricing(AppSettings(perKmRate = 1_005), noon())
        }
    }

    @Test
    fun overlappingCustomSlotsAreRejected() {
        val settings = AppSettings(
            customSlots = listOf(
                CustomPriceSlot(startTime = 8, endTime = 12, perKmRate = 1_000, extraChargeStart = 7_000),
                CustomPriceSlot(startTime = 11, endTime = 14, perKmRate = 1_500, extraChargeStart = 8_000)
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            FareEngine.validateSettings(settings)
        }
    }

    @Test
    fun unknownExtraCannotDisappearFromTheReceipt() {
        val pricing = FareEngine.lockPricing(AppSettings(), noon())
        assertThrows(IllegalArgumentException::class.java) {
            FareEngine.calculate(0.0, 0, mapOf("Unknown" to 1), pricing)
        }
    }

    private fun noon(): Long = atHour(12)

    private fun atHour(hour: Int): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
        set(2026, Calendar.AUGUST, 2, hour, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
