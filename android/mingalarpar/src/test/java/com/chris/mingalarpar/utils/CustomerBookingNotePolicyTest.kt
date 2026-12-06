package com.chris.mingalarpar.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomerBookingNotePolicyTest {
    @Test fun tagsKeepStableVisibleOrderAndOrdinaryFreeNote() {
        assertEquals("[လူပို] [ကုန်ပို] [Pet] Gate 2", CustomerBookingNotePolicy.compose(
            setOf("Pet", "ကုန်ပို", "လူပို"), "  Gate 2  "))
        assertEquals("Gate 2", CustomerBookingNotePolicy.compose(emptySet(), "  Gate 2  "))
        assertEquals("", CustomerBookingNotePolicy.compose(emptySet(), "   "))
    }

    @Test fun noteLimitPreservesRequirementsBeforeLongFreeText() {
        val composed = CustomerBookingNotePolicy.compose(setOf("Pet", "ကုန်ပို"), "x".repeat(1000))
        assertEquals(1000, composed.length)
        assertTrue(composed.startsWith("[ကုန်ပို] [Pet] "))
    }

    @Test fun unknownTagsDoNotBecomeRequirements() {
        assertEquals("free note", CustomerBookingNotePolicy.compose(setOf("unknown"), "free note"))
        assertEquals("[Pet]", CustomerBookingNotePolicy.compose(setOf("Pet"), ""))
    }
}
