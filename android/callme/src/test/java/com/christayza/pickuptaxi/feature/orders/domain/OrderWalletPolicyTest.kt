package com.christayza.pickuptaxi.feature.orders.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderWalletPolicyTest {
    @Test
    fun `only balances below 2000 block create or accept`() {
        assertFalse(OrderWalletPolicy.canCreateOrAccept(0))
        assertFalse(OrderWalletPolicy.canCreateOrAccept(1_999))
        assertTrue(OrderWalletPolicy.canCreateOrAccept(2_000))
        assertTrue(OrderWalletPolicy.canCreateOrAccept(2_001))
    }
}
