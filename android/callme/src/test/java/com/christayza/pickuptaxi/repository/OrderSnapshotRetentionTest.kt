package com.christayza.pickuptaxi.repository
import org.junit.Assert.*
import org.junit.Test
class OrderSnapshotRetentionTest {
    @Test fun activeOrderOutsideFirst200OrOlderThan48HoursIsRetained() {
        assertTrue(OrderSnapshotRetention.keepMissing(false,1L,1000L))
    }
    @Test fun onlyOldTerminalCacheEntryMayBeEvicted() {
        assertFalse(OrderSnapshotRetention.keepMissing(true,1L,1000L))
        assertTrue(OrderSnapshotRetention.keepMissing(true,2000L,1000L))
    }
}
