package com.christayza.pickuptaxi.utils
import org.junit.Assert.*
import org.junit.Test
import com.taxi.core.utils.CustomerTrackingPresentation
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before
class SequentialOfferVisibilityTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    @Test fun previousTurnNeverRemainsVisible() {
        for (wave in listOf("D1S", "D2S", "D3S", "D4S")) {
            assertTrue(SequentialOfferVisibility.matches(wave, 1000, wave, 1000))
            assertFalse(SequentialOfferVisibility.matches(wave, 1000, wave, 11000))
            assertFalse(SequentialOfferVisibility.matches(wave, 1000, "GLOBAL", 11000))
            assertFalse(SequentialOfferVisibility.matches(wave, 1000, "D2S", 11000))
            assertFalse(SequentialOfferVisibility.matches(wave, 0, wave, 0))
        }
    }
    @Test fun overheadCarNoseFollowsCompass() {
        for (course in listOf(0f, 90f, 180f, 270f, 360f, -90f))
            assertEquals(CustomerTrackingPresentation.normalizedDegrees(course), CustomerTrackingPresentation.markerRotation(course), 0.001f)
    }
}
