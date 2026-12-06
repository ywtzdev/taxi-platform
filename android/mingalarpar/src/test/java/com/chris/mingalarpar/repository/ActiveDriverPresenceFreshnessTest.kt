package com.chris.mingalarpar.repository

// The current project unit-test source set is JUnit4-based.
// Do not require kotlin-test, because it is not on this project's test classpath.
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ActiveDriverPresenceFreshnessTest {
    @Test
    fun firstRowWinsEmptySlot() {
        assertTrue(ActiveDriverPresenceFreshness.shouldReplace(null, 100L))
    }

    @Test
    fun newerAndEqualReplace() {
        assertTrue(ActiveDriverPresenceFreshness.shouldReplace(100L, 101L))
        assertTrue(ActiveDriverPresenceFreshness.shouldReplace(100L, 100L))
    }

    @Test
    fun olderDuplicateCannotOverwriteNewer() {
        assertFalse(ActiveDriverPresenceFreshness.shouldReplace(101L, 100L))
    }
}
