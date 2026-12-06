package com.christayza.pickuptaxi.ui.screens.fakeorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeOrderAccessTest {
    @Test
    fun exactCreatorAllowlistIsLocked() {
        val expected = setOf("0000", "0001")
        assertEquals(expected, FakeOrderAccess.creatorUserIds())
        expected.forEach { assertTrue(FakeOrderAccess.canCreate(it)) }
    }

    @Test
    fun everyOtherIdentityIsRejected() {
        listOf(null, "", "0", "0002", "0006", "0009", "10000", "admin").forEach {
            assertFalse(FakeOrderAccess.canCreate(it))
        }
    }
}
