package com.taxi.core.feature.ticker

import com.taxi.core.backend.V39BackendException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class TickerBannerPolicyTest {

    @Test
    fun visibilityDependsOnlyOnEnabledAndNonBlankText() {
        assertFalse(TickerBannerPolicy.isVisible(TickerBannerState(enabled = false, text = "")))
        assertFalse(TickerBannerPolicy.isVisible(TickerBannerState(enabled = false, text = "Update ရှိသည်")))
        assertFalse(TickerBannerPolicy.isVisible(TickerBannerState(enabled = true, text = "")))
        assertFalse(TickerBannerPolicy.isVisible(TickerBannerState(enabled = true, text = "   \t  ")))
        assertTrue(TickerBannerPolicy.isVisible(TickerBannerState(enabled = true, text = "ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်")))
    }

    @Test
    fun scrollDurationRespects35DpPerSecondAndSixSecondMinimum() {
        // Short text in a small container: (150dp + 40dp) / 35 dp/s = 5.42 s -> clamped to 6,000 ms
        assertEquals(
            6_000L,
            TickerBannerPolicy.scrollDurationMs(containerPx = 450f, textPx = 120f, density = 3f)
        )
        // Normal phone width (360dp) + 340dp text = 700dp / 35 dp/s = 20,000 ms
        assertEquals(
            20_000L,
            TickerBannerPolicy.scrollDurationMs(containerPx = 1080f, textPx = 1020f, density = 3f)
        )
        // Very long 200-char text: (360dp + 1740dp) = 2100dp / 35 dp/s = 60,000 ms
        assertEquals(
            60_000L,
            TickerBannerPolicy.scrollDurationMs(containerPx = 720f, textPx = 3480f, density = 2f)
        )
        // Defensive non-positive inputs return minimum 6 s
        assertEquals(6_000L, TickerBannerPolicy.scrollDurationMs(0f, 100f, 2f))
        assertEquals(6_000L, TickerBannerPolicy.scrollDurationMs(100f, 0f, 2f))
        assertEquals(6_000L, TickerBannerPolicy.scrollDurationMs(100f, 100f, 0f))
    }

    @Test
    fun codePointLengthAndSanitizeHandleMyanmarAndSurrogatePairs() {
        val sample = "ဒီနေ့ည\nUpdate\tလုပ်မည်🚕"
        val sanitized = TickerBannerPolicy.sanitizeSingleLineInput(sample)
        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\t'))
        assertEquals("ဒီနေ့ည Update လုပ်မည်🚕", TickerBannerPolicy.normalizeForSubmit(sanitized))

        val overLimit = "🚕".repeat(205) // 410 UTF-16 code units, 205 Unicode code points
        val capped = TickerBannerPolicy.sanitizeSingleLineInput(overLimit)
        assertEquals(200, TickerBannerPolicy.codePointLength(capped))
        assertEquals(400, capped.length) // no broken surrogate pairs
    }

    @Test
    fun validateForSaveRejectsBlankWhenEnabledAndControlCharsAndOver200() {
        assertNotNull(TickerBannerPolicy.validateForSave(enabled = true, rawText = "   "))
        assertNull(TickerBannerPolicy.validateForSave(enabled = false, rawText = ""))
        assertNotNull(TickerBannerPolicy.validateForSave(enabled = true, rawText = "a".repeat(201)))
        assertNull(TickerBannerPolicy.validateForSave(enabled = true, rawText = "a".repeat(200)))
        assertNotNull(TickerBannerPolicy.validateForSave(enabled = true, rawText = "hello\u0007world"))
    }

    @Test
    fun canEditTickerAllowsOnlyAdminAndSuperAdmin() {
        assertTrue(TickerBannerPolicy.canEditTicker("Admin"))
        assertTrue(TickerBannerPolicy.canEditTicker("admin"))
        assertTrue(TickerBannerPolicy.canEditTicker("SuperAdmin"))
        assertTrue(TickerBannerPolicy.canEditTicker("Super Admin"))
        assertTrue(TickerBannerPolicy.canEditTicker("SUPER_ADMIN"))
        assertFalse(TickerBannerPolicy.canEditTicker("Driver"))
        assertFalse(TickerBannerPolicy.canEditTicker("Monitor"))
        assertFalse(TickerBannerPolicy.canEditTicker("Moderator"))
        assertFalse(TickerBannerPolicy.canEditTicker("Customer"))
        assertFalse(TickerBannerPolicy.canEditTicker(""))
        assertFalse(TickerBannerPolicy.canEditTicker(null))
    }

    @Test
    fun shouldApplyIncomingNeverDowngradesVersion() {
        val v3 = TickerBannerState(enabled = true, text = "New", version = 3, updatedBy = "0001")
        val v2 = TickerBannerState(enabled = true, text = "Old", version = 2, updatedBy = "0000")
        val v4 = TickerBannerState(enabled = false, text = "New", version = 4, updatedBy = "0002")

        assertFalse(TickerBannerPolicy.shouldApplyIncoming(v3, v2))
        assertTrue(TickerBannerPolicy.shouldApplyIncoming(v3, v4))
        assertFalse(TickerBannerPolicy.shouldApplyIncoming(v3, v3.copy()))
        assertTrue(TickerBannerPolicy.shouldApplyIncoming(TickerBannerState(), TickerBannerState(enabled = false, text = "saved", version = 0)))
    }

    @Test
    fun cacheJsonAndServerParsingAndRealtimePayloadRoundTrip() {
        val original = TickerBannerState(
            enabled = true,
            text = "ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်",
            version = 7,
            updatedBy = "0000",
            updatedAt = "2026-12-03T12:30:00.000Z"
        )
        val cached = TickerBannerPolicy.fromCacheJson(TickerBannerPolicy.toCacheJson(original))
        assertEquals(original, cached)

        val fnEnvelope = """{"ok":true,"action":"TICKER_BANNER_GET","result":{"enabled":true,"text":"ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်","version":7,"updatedBy":"0000","updatedAt":"2026-12-03T12:30:00.000Z"}}"""
        assertEquals(original, TickerBannerPolicy.parseServerResponse(fnEnvelope))

        val errorEnvelope = """{"ok":false,"code":"INTERNAL_ERROR","message":"boom"}"""
        assertNull(TickerBannerPolicy.parseServerResponse(errorEnvelope))

        val realtimeMap = mapOf(
            "\$id" to "global",
            "enabled" to false,
            "text" to "Off cached",
            "version" to 8.0,
            "updatedBy" to "0001",
            "updatedAt" to "2026-12-03T13:00:00.000Z"
        )
        val parsedRt = TickerBannerPolicy.parseRealtimePayload(realtimeMap)
        assertEquals(
            TickerBannerState(false, "Off cached", 8L, "0001", "2026-12-03T13:00:00.000Z"),
            parsedRt
        )

        // Non-global document id is ignored
        assertNull(TickerBannerPolicy.parseRealtimePayload(mapOf("\$id" to "other", "enabled" to true, "version" to 9)))
    }

    @Test
    fun formatUpdatedAtDisplayConvertsUtcToTargetTimezone() {
        val yangon = TimeZone.getTimeZone("Asia/Yangon")
        assertEquals(
            "2026-12-03 19:00",
            TickerBannerPolicy.formatUpdatedAtDisplay("2026-12-03T12:30:00.000Z", yangon)
        )
        assertEquals("-", TickerBannerPolicy.formatUpdatedAtDisplay("", yangon))
    }

    @Test
    fun adminSaveHelperReloadsOn409ConflictAndReturnsExactMessage() = runBlocking {
        val latestOnServer = TickerBannerState(
            enabled = true,
            text = "Other admin text",
            version = 5,
            updatedBy = "0002",
            updatedAt = "2026-12-03T12:45:00.000Z"
        )
        var reloaded = false
        val outcome = TickerBannerAdminSaveHelper.saveWithConflictReload(
            enabled = true,
            rawText = "My stale edit",
            expectedVersion = 4,
            saveRemote = { _, _, _ ->
                throw V39BackendException("Ticker banner was updated by another admin", TickerBannerPolicy.ERROR_VERSION_CONFLICT)
            },
            reloadRemote = {
                reloaded = true
                latestOnServer
            }
        )
        assertTrue(reloaded)
        assertTrue(outcome is TickerSaveOutcome.ConflictReloaded)
        val conflict = outcome as TickerSaveOutcome.ConflictReloaded
        assertEquals(TickerBannerPolicy.CONFLICT_MESSAGE, conflict.statusMessage)
        assertEquals("တခြား Admin က ပြင်ထားပါသည်၊ ပြန်စစ်ပါ", conflict.statusMessage)
        assertEquals(latestOnServer, conflict.latestState)
    }
}
