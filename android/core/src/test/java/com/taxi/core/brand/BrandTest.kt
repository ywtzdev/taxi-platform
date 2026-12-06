package com.taxi.core.brand

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BrandTest {

    private fun testConfig(id: String) = object : BrandConfig {
        override val brandId = id
        override val displayName = "Display $id"
        override val notificationPublicTitle = "Public $id"
        override val prefsFile = "${id}Prefs"
        override val syncPrefsFile = "${id}Sync"
        override val commissionWalletAttribute = "balance"
        override val cashWalletCreditPresets = listOf(1000, 2000)
        override val appwriteEndpoint = "https://$id.example.net/v1"
        override val appwriteProjectId = id
        override val appwriteDatabaseId = "${id}taxi"
        override val appVersionName = "1.8.1"
        override val appVersionCode = 1
        override val defaultRequestedVehicleClass = "OTHERS"
        override val frozenIsDistinctStatus = false
        override val superAdminActsAsAdmin = false
        override val acceptRoleSuffixAliases = false
        override val customerHomeInRoleRouting = false
        override val walletScreenRoute = "WALLET_SCREEN"
        override val routesCustomerAccountCreated = false
        override val generalChannelName = "Display $id Alerts"
        override val orderSoundRes = 1
        override val messageSoundRes = 2
        override val walletSoundRes = 3
        override val registrationChannelForCustomerCreated = false
        override val rootSafeDrawingPadding = false
        override val customerCarMarkerRotationOffsetDeg = 0f
        override val customerCanCancelAfterAccept = false
        override val strings = BrandStrings(
            insufficientWithdrawalBalance = "Insufficient",
            invalidWithdrawalPhoneNumber = "Invalid phone",
        )
    }

    @Before
    fun setUp() = Brand.resetForTest()

    @After
    fun tearDown() = Brand.resetForTest()

    @Test
    fun readingConfigBeforeInstallThrowsClearIllegalStateException() {
        try {
            Brand.config
            fail("Expected IllegalStateException when reading Brand.config before install")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.install"))
        }
    }

    @Test
    fun installExposesConfigAndAllowsSameObjectReinstall() {
        val cfg = testConfig("callme")
        Brand.install(cfg)
        assertSame(cfg, Brand.config)
        assertEquals("callme", Brand.config.brandId)

        // Same instance is idempotent
        Brand.install(cfg)
        assertSame(cfg, Brand.config)
    }

    @Test(expected = IllegalStateException::class)
    fun secondInstallWithDifferentObjectThrowsEvenWithSameBrandId() {
        Brand.install(testConfig("callme"))
        Brand.install(testConfig("callme"))
    }

    @Test(expected = IllegalStateException::class)
    fun secondInstallWithDifferentBrandThrows() {
        Brand.install(testConfig("callme"))
        Brand.install(testConfig("mingalarpar"))
    }
}
