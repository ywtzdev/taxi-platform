package com.christayza.pickuptaxi

import com.taxi.core.models.AppSettings
import com.taxi.core.models.CustomPriceSlot
import com.taxi.core.utils.FareEngine
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression coverage for the V20 trip-start pricing lock. */
class FareEnginePricingSnapshotRegressionTest {
    @Test
    fun tripStartedAtTwoFiftyEightKeepsTenThousandStartFareAfterThreeAm() {
        val settings = AppSettings(
            extraChargeStart = 7_000,
            perKmRate = 1_000,
            customSlots = listOf(
                CustomPriceSlot(
                    id = "night-1-to-3",
                    startTime = 1,
                    endTime = 3,
                    extraChargeStart = 10_000,
                    perKmRate = 2_000
                )
            )
        )

        val lockedAtTwoFiftyEight = FareEngine.lockPricing(settings, timeAt(2, 58))
        val currentSettingsAfterThree = FareEngine.lockPricing(settings, timeAt(3, 5))

        assertEquals(10_000, lockedAtTwoFiftyEight.startFare)
        assertEquals(2_000, lockedAtTwoFiftyEight.ratePerKm)
        assertEquals(7_000, currentSettingsAfterThree.startFare)

        // Active trip calculation must continue using its original snapshot.
        val activeTripFare = FareEngine.calculate(
            distanceKm = 0.0,
            waitingSeconds = 0,
            extraCounts = emptyMap(),
            pricing = lockedAtTwoFiftyEight
        )
        assertEquals(10_000, activeTripFare.meterSubtotal)
    }

    private fun timeAt(hour: Int, minute: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
            set(2026, Calendar.AUGUST, 5, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
