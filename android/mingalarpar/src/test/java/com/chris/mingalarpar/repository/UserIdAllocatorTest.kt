package com.chris.mingalarpar.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UserIdAllocatorTest {
    @Test
    fun formatsFourDigitBoundaryValues() {
        assertEquals("0001", UserIdAllocator.formatUserId(1))
        assertEquals("0010", UserIdAllocator.formatUserId(10))
        assertEquals("9999", UserIdAllocator.formatUserId(9_999))
    }

    @Test
    fun rejectsValuesOutsideFourDigitAllocationRange() {
        assertThrows(IllegalArgumentException::class.java) {
            UserIdAllocator.formatUserId(0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UserIdAllocator.formatUserId(10_000)
        }
    }
}
