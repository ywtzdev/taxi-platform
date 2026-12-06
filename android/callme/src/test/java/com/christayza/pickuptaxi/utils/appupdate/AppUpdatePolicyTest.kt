package com.christayza.pickuptaxi.utils.appupdate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.utils.appupdate.AppUpdatePolicy
import com.taxi.core.utils.appupdate.AppUpdateSettings
import com.taxi.core.utils.appupdate.UpdateEvaluation

class AppUpdatePolicyTest {

    @Test
    fun outdatedVersionTriggersRequiredUpdateBeforeLogin() {
        val settings = AppUpdateSettings(
            latestVersionCode = 59,
            latestVersionName = "1.8.1",
            minimumSupportedVersionCode = 1,
            apkUrl = "https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi",
            forceUpdate = false,
            updatesEnabled = true,
            maintenanceMode = false
        )

        val evaluation = AppUpdatePolicy.evaluate(settings, currentVersionCode = 54)
        assertTrue(evaluation is UpdateEvaluation.Required)

        val current = AppUpdatePolicy.evaluate(settings, currentVersionCode = 59)
        assertTrue(current is UpdateEvaluation.UpToDate)
    }

    @Test
    fun disabledUpdatesAndMaintenanceAreRespected() {
        val disabled = AppUpdateSettings(latestVersionCode = 99, updatesEnabled = false)
        assertTrue(AppUpdatePolicy.evaluate(disabled, 50) is UpdateEvaluation.UpToDate)

        val maintenance = AppUpdateSettings(latestVersionCode = 99, updatesEnabled = true, maintenanceMode = true)
        assertTrue(AppUpdatePolicy.evaluate(maintenance, 50) is UpdateEvaluation.Maintenance)
    }

    @Test
    fun playStoreTargetsUseConfiguredOrFallbackCanonicalPackageUrl() {
        val configured = AppUpdatePolicy.resolvePlayStoreTargets(
            configuredUrl = "https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi",
            packageName = "com.christayza.pickuptaxi"
        )
        assertEquals("market://details?id=com.christayza.pickuptaxi", configured.marketUri)
        assertEquals("https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi", configured.webUrl)

        val blankFallback = AppUpdatePolicy.resolvePlayStoreTargets(
            configuredUrl = "",
            packageName = "com.christayza.pickuptaxi"
        )
        assertEquals("market://details?id=com.christayza.pickuptaxi", blankFallback.marketUri)
        assertEquals("https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi", blankFallback.webUrl)

        val attempts = AppUpdatePolicy.buildPlayStoreLaunchAttempts(
            configuredUrl = "https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi",
            packageName = "com.christayza.pickuptaxi"
        )
        // Play installed: Play-only, HTTPS first (OEM ROMs hijack market://), never a generic intent.
        assertEquals(2, attempts.size)
        assertEquals("https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi", attempts[0].uri)
        assertEquals(AppUpdatePolicy.GOOGLE_PLAY_STORE_PACKAGE, attempts[0].targetPackage)
        assertEquals("market://details?id=com.christayza.pickuptaxi", attempts[1].uri)
        assertEquals(AppUpdatePolicy.GOOGLE_PLAY_STORE_PACKAGE, attempts[1].targetPackage)
        assertTrue(attempts.all { it.targetPackage == AppUpdatePolicy.GOOGLE_PLAY_STORE_PACKAGE })

        val noPlay = AppUpdatePolicy.buildPlayStoreLaunchAttempts(
            configuredUrl = "https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi",
            packageName = "com.christayza.pickuptaxi",
            playStoreInstalled = false
        )
        assertEquals(1, noPlay.size)
        assertEquals("https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi", noPlay[0].uri)
        assertEquals(null, noPlay[0].targetPackage)
    }

    @Test
    fun parsesPublicAppUpdateDocumentsJsonCleanlyWithNullFields() {
        val raw = """
            {"total":1,"documents":[{"${'$'}id":"stable","latestVersionCode":59,"latestVersionName":"1.8.1","minimumSupportedVersionCode":50,"apkUrl":"https://play.google.com/store/apps/details?id=com.christayza.pickuptaxi","forceUpdate":true,"releaseNotes":null,"apkFileSize":null,"apkChecksum":null,"updateChannel":"stable","updatesEnabled":true,"maintenanceMode":false}]}
        """.trimIndent()

        val parsed = AppUpdatePolicy.parseSettingsFromDocumentsJson(raw, "stable")
        assertNotNull(parsed)
        assertEquals(59, parsed!!.latestVersionCode)
        assertEquals("1.8.1", parsed.latestVersionName)
        assertEquals("", parsed.releaseNotes)
        assertTrue(parsed.updatesEnabled)
    }

    @Test
    fun defersUpdateDialogDuringActiveManualOrTaxiTripAndAllowsWhenIdleOrLoggedOut() {
        org.junit.Assert.assertFalse(
            AppUpdatePolicy.shouldDeferBlockingPrompt(
                isMeterTracking = false,
                hasOpenTripReceipt = false,
                hasActiveAssignedOrder = false
            )
        )
        assertTrue(
            AppUpdatePolicy.shouldDeferBlockingPrompt(
                isMeterTracking = true,
                hasOpenTripReceipt = false,
                hasActiveAssignedOrder = false
            )
        )
        assertTrue(
            AppUpdatePolicy.shouldDeferBlockingPrompt(
                isMeterTracking = false,
                hasOpenTripReceipt = true,
                hasActiveAssignedOrder = false
            )
        )
        assertTrue(
            AppUpdatePolicy.isActiveAssignedDriverOrder(
                status = "accepted",
                iceOrder = false,
                acceptedByPhone = "09123456789",
                acceptedById = "0005",
                currentPhone = "09123456789",
                currentUserId = "0005"
            )
        )
        org.junit.Assert.assertFalse(
            AppUpdatePolicy.isActiveAssignedDriverOrder(
                status = "completed",
                iceOrder = false,
                acceptedByPhone = "09123456789",
                acceptedById = "0005",
                currentPhone = "09123456789",
                currentUserId = "0005"
            )
        )
    }
}
