package com.christayza.pickuptaxi.core.logging

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.logging.sanitizeForLog

class AppLogTest {
    @Test
    fun redactsSensitiveValues() {
        val sanitized = sanitizeForLog(
            "phone=09912345678 location=16.840900,96.173500 " +
                "url=https://maps.google.com/?q=16.8,96.1 token=abc123"
        )

        assertFalse(sanitized.contains("09912345678"))
        assertFalse(sanitized.contains("16.840900"))
        assertFalse(sanitized.contains("https://"))
        assertFalse(sanitized.contains("abc123"))
        assertTrue(sanitized.contains("<phone>"))
        assertTrue(sanitized.contains("<coordinates>"))
        assertTrue(sanitized.contains("<url>"))
        assertTrue(sanitized.contains("token=<redacted>"))
    }
}
