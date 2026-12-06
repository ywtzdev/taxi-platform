package com.christayza.pickuptaxi.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveUserDisplayPolicyTest {
    @Test fun offShowsActualOnly() = assertEquals(70, ActiveUserDisplayPolicy.displayCount(70, false, 30))
    @Test fun onAddsBoost() = assertEquals(100, ActiveUserDisplayPolicy.displayCount(70, true, 30))
    @Test fun zeroActualStillAddsBoost() = assertEquals(30, ActiveUserDisplayPolicy.displayCount(0, true, 30))
    @Test fun negativeBoostIsDefensivelyClamped() = assertEquals(70, ActiveUserDisplayPolicy.displayCount(70, true, -5))
}
