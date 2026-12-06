package com.chris.mingalarpar.brand

import com.chris.mingalarpar.BuildConfig
import com.chris.mingalarpar.R
import com.taxi.core.brand.Brand
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BrandConfigTest {
    @Before
    fun setUp() = Brand.resetForTest()

    @After
    fun tearDown() = Brand.resetForTest()

    @Test
    fun mingalarparBrandConfigMatchesExactProductionLiterals() {
        assertEquals("mingalarpar", MingalarparBrandConfig.brandId)
        assertEquals("Mingalar Par Taxi Group", MingalarparBrandConfig.displayName)
        assertEquals("Mingalar Par Taxi", MingalarparBrandConfig.notificationPublicTitle)
        assertEquals("MingalarParTaxiPrefs", MingalarparBrandConfig.prefsFile)
        assertEquals("MingalarParTaxiSync", MingalarparBrandConfig.syncPrefsFile)
        assertEquals("balance", MingalarparBrandConfig.commissionWalletAttribute)
        assertEquals(listOf(1000, 2000), MingalarparBrandConfig.cashWalletCreditPresets)
        assertEquals(BuildConfig.APPWRITE_ENDPOINT, MingalarparBrandConfig.appwriteEndpoint)
        assertEquals(BuildConfig.APPWRITE_PROJECT_ID, MingalarparBrandConfig.appwriteProjectId)
        assertEquals("https://api.kaitykoko.net/v1", MingalarparBrandConfig.appwriteEndpoint)
        assertEquals("6ae4b0900030be62d5e3", MingalarparBrandConfig.appwriteProjectId)
        assertEquals("mingalarpartaxi", MingalarparBrandConfig.appwriteDatabaseId)
        assertEquals(BuildConfig.VERSION_NAME, MingalarparBrandConfig.appVersionName)
        assertEquals(BuildConfig.VERSION_CODE, MingalarparBrandConfig.appVersionCode)

        assertEquals("FIELDER", MingalarparBrandConfig.defaultRequestedVehicleClass)
        assertTrue(MingalarparBrandConfig.frozenIsDistinctStatus)
        assertTrue(MingalarparBrandConfig.superAdminActsAsAdmin)
        assertTrue(MingalarparBrandConfig.acceptRoleSuffixAliases)
        assertTrue(MingalarparBrandConfig.customerHomeInRoleRouting)
        assertEquals("WALLET_SCREEN", MingalarparBrandConfig.walletScreenRoute)
        assertFalse(MingalarparBrandConfig.routesCustomerAccountCreated)

        assertEquals("Mingalar Par Taxi Alerts", MingalarparBrandConfig.generalChannelName)
        assertEquals(R.raw.noti_sound, MingalarparBrandConfig.orderSoundRes)
        assertEquals(R.raw.message_sound, MingalarparBrandConfig.messageSoundRes)
        assertEquals(R.raw.money_sound, MingalarparBrandConfig.walletSoundRes)
        assertFalse(MingalarparBrandConfig.registrationChannelForCustomerCreated)

        assertTrue(MingalarparBrandConfig.rootSafeDrawingPadding)
        assertEquals(-145f, MingalarparBrandConfig.customerCarMarkerRotationOffsetDeg, 0.0001f)
        assertTrue(MingalarparBrandConfig.customerCanCancelAfterAccept)

        assertEquals("Wallet Wallet မလုံလောက်ပါ", MingalarparBrandConfig.strings.insufficientWithdrawalBalance)
        assertEquals("KBZ/Wave Pay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်", MingalarparBrandConfig.strings.invalidWithdrawalPhoneNumber)
    }

    @Test
    fun installsCleanlyIntoBrandHolder() {
        Brand.install(MingalarparBrandConfig)
        assertSame(MingalarparBrandConfig, Brand.config)
    }
}
