package com.christayza.pickuptaxi.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingSilenceRulesTest {
    @Test fun secondRecordingIsHardBlocked() {
        assertEquals("RECORDING_ALREADY_ACTIVE", RecordingSilenceRules.hardBlockReason(true, false))
    }

    @Test fun activeCallIsHardBlocked() {
        assertEquals("CALL_OR_COMMUNICATION_ACTIVE", RecordingSilenceRules.hardBlockReason(false, true))
    }

    @Test fun normalAudioStateAllowsRecording() {
        assertNull(RecordingSilenceRules.hardBlockReason(false, false))
    }

    @Test fun zeroOwnedVolumeMayBeRestored() {
        assertTrue(RecordingSilenceRules.shouldRestore(0, 5))
    }

    @Test fun nonzeroUserChangeIsPreserved() {
        assertFalse(RecordingSilenceRules.shouldRestore(3, 5))
    }
}
