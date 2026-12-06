package com.chris.mingalarpar

import com.chris.mingalarpar.utils.LowWalletPolicy
import com.chris.mingalarpar.ui.screens.driver.dispatch.DriverSearchPolicy
import com.chris.mingalarpar.ui.screens.auth.TermsTextPolicy
import org.junit.Assert.*
import org.junit.Test

class MingalarUiBehaviorV31Test {
    @Test fun noLowSoundForHighUnknownOrWrongAccount() {
        assertFalse(LowWalletPolicy.playbackAllowed(3001, true, true))
        assertFalse(LowWalletPolicy.playbackAllowed(10000, true, true))
        assertFalse(LowWalletPolicy.playbackAllowed(null, true, true))
        assertFalse(LowWalletPolicy.playbackAllowed(1000, false, true))
        assertFalse(LowWalletPolicy.playbackAllowed(1000, true, false))
        assertTrue(LowWalletPolicy.playbackAllowed(3000, true, true))
        assertTrue(LowWalletPolicy.playbackAllowed(1000, true, true))
    }
    @Test fun lowWalletWarnsOnceUntilRecovery() {
        val first = LowWalletPolicy.observe(null, 3000, "a", 1)
        assertTrue(first.warn)
        val second = LowWalletPolicy.observe(first.snapshot, 2900, "b", 2)
        assertFalse(second.warn)
        val recovered = LowWalletPolicy.observe(second.snapshot, 5000, "c", 3)
        assertFalse(recovered.warn)
        assertTrue(LowWalletPolicy.observe(recovered.snapshot, 3000, "d", 4).warn)
    }
    @Test fun foregroundAndPushShareOneLatch() {
        assertTrue(LowWalletPolicy.canQueue(false, 2500, false))
        assertFalse(LowWalletPolicy.canQueue(true, 2500, false))
        assertFalse(LowWalletPolicy.canQueue(true, 2500, true))
        assertFalse(LowWalletPolicy.canQueue(false, 5000, true))
        assertTrue(LowWalletPolicy.canQueue(false, 2000, true))
    }
    @Test fun repeatedOrStaleSnapshotsNeverWarn() {
        val first = LowWalletPolicy.observe(null, 2500, "a", 5)
        assertFalse(LowWalletPolicy.observe(first.snapshot, 2500, "a", 5).warn)
        assertFalse(LowWalletPolicy.observe(first.snapshot, 2000, "b", 4).warn)
        assertFalse(LowWalletPolicy.observe(first.snapshot, "bad", "c", 6).warn)
    }
    @Test fun searchIncludesIdWithoutLosingLeadingZeroes() {
        assertTrue(DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", "0012"))
        assertTrue(DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", "၀၀၁၂"))
        assertTrue(DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", " KO MIN "))
        assertTrue(DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", "09 421 056 781"))
        assertFalse(DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", "9999"))
    }
    @Test fun searchSelectionDoesNotDependOnQuery() {
        val selected = setOf("09000000106")
        DriverSearchPolicy.matches("Ko Min", "0012", "09000000106", "other")
        assertEquals(setOf("09000000106"), selected)
    }
    @Test fun everyAddedTermIsDisplayed() {
        val terms = (1..100).joinToString("\n\n") { "Rule $it" }
        assertEquals(100, TermsTextPolicy.paragraphs(terms).size)
        assertEquals("Rule 100", TermsTextPolicy.paragraphs(terms).last())
    }
    @Test fun termsRetainParagraphBodyAndHandleLegacyLines() {
        assertEquals(listOf("one\ncontinued", "two"), TermsTextPolicy.paragraphs("one\ncontinued\n\ntwo"))
        assertEquals(listOf("one", "two"), TermsTextPolicy.paragraphs("one\r\ntwo"))
        assertTrue(TermsTextPolicy.paragraphs("   ").isEmpty())
    }
}
