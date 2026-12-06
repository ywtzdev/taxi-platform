package com.christayza.pickuptaxi.utils

import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import com.taxi.core.utils.FareEngine

class CustomerFixedFareContractTest {
    private fun yangonHour(hour: Int, minute: Int = 0): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
        clear(); set(2026, Calendar.JANUARY, 1, hour, minute, 0)
    }.timeInMillis

    @Test fun customTariffOvernightAndEqualHourMatchServerQuote() {
        val settings = AppSettings(perKmRate = 1000, extraChargeStart = 4000,
            customSlots = listOf(
                CustomPriceSlot(id = "night", startTime = 22, endTime = 3, perKmRate = 2000, extraChargeStart = 5000),
                CustomPriceSlot(id = "hour", startTime = 7, endTime = 7, perKmRate = 3000, extraChargeStart = 6000)
            ))
        assertEquals(2000, FareEngine.lockPricing(settings, yangonHour(22)).ratePerKm)
        assertEquals(5000, FareEngine.lockPricing(settings, yangonHour(2, 59)).startFare)
        assertEquals(1000, FareEngine.lockPricing(settings, yangonHour(3)).ratePerKm)
        assertEquals(3000, FareEngine.lockPricing(settings, yangonHour(7, 59)).ratePerKm)
        assertEquals(1000, FareEngine.lockPricing(settings, yangonHour(8)).ratePerKm)
    }

    @Test fun overlappingTariffsCannotProduceAnAmbiguousQuote() {
        val settings = AppSettings(customSlots = listOf(
            CustomPriceSlot(startTime = 22, endTime = 3, perKmRate = 2000, extraChargeStart = 5000),
            CustomPriceSlot(startTime = 0, endTime = 1, perKmRate = 3000, extraChargeStart = 6000)
        ))
        try { FareEngine.lockPricing(settings, yangonHour(0)); fail("Overlapping slots accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun customerCommissionIsSeparateAndDoesNotBecomeDriverCreatorCredit() {
        assertEquals(300, CommissionRules.slipCreatorCommission(false, false, 300, 1500, 9999, isCustomerOrder = true))
        assertEquals(10300, 10000 + CommissionRules.slipCreatorCommission(false, false, 300, 0, 0, isCustomerOrder = true))
        assertEquals(0, CommissionRules.cashWalletCreatorCredit(false, false, 1500, 0, isCustomerOrder = true))
        assertEquals("Admin Commission", CommissionRules.receiptCommissionLabel(false, 0, isCustomerOrder = true))
        // Existing ordinary Driver order keeps hidden first 500 Ks.
        assertEquals(1000, CommissionRules.slipCreatorCommission(false, false, 300, 1500, 0))
    }
}
