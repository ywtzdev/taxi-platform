package com.christayza.pickuptaxi.core.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import com.taxi.core.core.domain.MoneyKs

class MoneyKsTest {
    @Test
    fun invalidOrNegativeWireValuesNeverBecomeNegativeMoney() {
        assertEquals(0L, MoneyKs.fromWire(-500).value)
        assertEquals(0L, MoneyKs.fromWire("not-a-number").value)
        assertEquals(12_500L, MoneyKs.fromWire("12,500").value)
    }

    @Test
    fun arithmeticFloorsAtZeroAndClampsForLegacyIntFields() {
        assertEquals(500L, MoneyKs.of(1_000).minusFloorZero(MoneyKs.of(500)).value)
        assertEquals(0L, MoneyKs.of(500).minusFloorZero(MoneyKs.of(1_000)).value)
        assertEquals(Int.MAX_VALUE, MoneyKs.of(Long.MAX_VALUE).toIntClamped())
    }
}
