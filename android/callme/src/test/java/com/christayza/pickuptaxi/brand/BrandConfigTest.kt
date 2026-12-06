package com.christayza.pickuptaxi.brand

import com.christayza.pickuptaxi.BuildConfig
import com.christayza.pickuptaxi.R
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
    fun callMeBrandConfigMatchesExactProductionLiterals() {
        assertEquals("callme", CallMeBrandConfig.brandId)
        assertEquals("Call Me Taxi", CallMeBrandConfig.displayName)
        assertEquals("Call Me Taxi", CallMeBrandConfig.notificationPublicTitle)
        assertEquals("CallMeTaxiPrefs", CallMeBrandConfig.prefsFile)
        assertEquals("CallMeTaxiSync", CallMeBrandConfig.syncPrefsFile)
        assertEquals("cashWallet", CallMeBrandConfig.commissionWalletAttribute)
        assertEquals(listOf(500, 1000, 1500), CallMeBrandConfig.cashWalletCreditPresets)
        assertEquals(BuildConfig.APPWRITE_ENDPOINT, CallMeBrandConfig.appwriteEndpoint)
        assertEquals(BuildConfig.APPWRITE_PROJECT_ID, CallMeBrandConfig.appwriteProjectId)
        assertEquals("https://callme.kaitykoko.net/v1", CallMeBrandConfig.appwriteEndpoint)
        assertEquals("callme", CallMeBrandConfig.appwriteProjectId)
        assertEquals("callmetaxi", CallMeBrandConfig.appwriteDatabaseId)
        assertEquals(BuildConfig.VERSION_NAME, CallMeBrandConfig.appVersionName)
        assertEquals(BuildConfig.VERSION_CODE, CallMeBrandConfig.appVersionCode)

        assertEquals("OTHERS", CallMeBrandConfig.defaultRequestedVehicleClass)
        assertFalse(CallMeBrandConfig.frozenIsDistinctStatus)
        assertFalse(CallMeBrandConfig.superAdminActsAsAdmin)
        assertFalse(CallMeBrandConfig.acceptRoleSuffixAliases)
        assertFalse(CallMeBrandConfig.customerHomeInRoleRouting)
        assertEquals("CASH_WALLET_SCREEN", CallMeBrandConfig.walletScreenRoute)
        assertTrue(CallMeBrandConfig.routesCustomerAccountCreated)

        assertEquals("Call Me Taxi Alerts", CallMeBrandConfig.generalChannelName)
        assertEquals(R.raw.noti_sound, CallMeBrandConfig.orderSoundRes)
        assertEquals(R.raw.message_sound, CallMeBrandConfig.messageSoundRes)
        assertEquals(R.raw.money_sound, CallMeBrandConfig.walletSoundRes)
        assertTrue(CallMeBrandConfig.registrationChannelForCustomerCreated)

        assertFalse(CallMeBrandConfig.rootSafeDrawingPadding)
        assertEquals(0f, CallMeBrandConfig.customerCarMarkerRotationOffsetDeg, 0.0001f)
        assertFalse(CallMeBrandConfig.customerCanCancelAfterAccept)

        assertEquals("Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ", CallMeBrandConfig.strings.insufficientWithdrawalBalance)
        assertEquals("KPay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်", CallMeBrandConfig.strings.invalidWithdrawalPhoneNumber)
    }

    @Test
    fun installsCleanlyIntoBrandHolder() {
        Brand.install(CallMeBrandConfig)
        assertSame(CallMeBrandConfig, Brand.config)
    }
}
