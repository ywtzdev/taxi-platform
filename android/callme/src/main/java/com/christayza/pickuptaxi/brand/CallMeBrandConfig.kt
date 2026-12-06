package com.christayza.pickuptaxi.brand

import com.christayza.pickuptaxi.BuildConfig
import com.christayza.pickuptaxi.R
import com.taxi.core.brand.BrandConfig
import com.taxi.core.brand.BrandStrings

object CallMeBrandConfig : BrandConfig {
    override val brandId: String = "callme"
    override val displayName: String = "Call Me Taxi"
    override val notificationPublicTitle: String = "Call Me Taxi"
    override val prefsFile: String = "CallMeTaxiPrefs"
    override val syncPrefsFile: String = "CallMeTaxiSync"
    override val commissionWalletAttribute: String = "cashWallet"
    override val cashWalletCreditPresets: List<Int> = listOf(500, 1000, 1500)
    override val appwriteEndpoint: String = BuildConfig.APPWRITE_ENDPOINT
    override val appwriteProjectId: String = BuildConfig.APPWRITE_PROJECT_ID
    override val appwriteDatabaseId: String = "callmetaxi"
    override val appVersionName: String = BuildConfig.VERSION_NAME
    override val appVersionCode: Int = BuildConfig.VERSION_CODE

    override val defaultRequestedVehicleClass: String = "OTHERS"
    override val frozenIsDistinctStatus: Boolean = false
    override val superAdminActsAsAdmin: Boolean = false
    override val acceptRoleSuffixAliases: Boolean = false
    override val customerHomeInRoleRouting: Boolean = false
    override val walletScreenRoute: String = "CASH_WALLET_SCREEN"
    override val routesCustomerAccountCreated: Boolean = true

    override val generalChannelName: String = "Call Me Taxi Alerts"
    override val orderSoundRes: Int = R.raw.noti_sound
    override val messageSoundRes: Int = R.raw.message_sound
    override val walletSoundRes: Int = R.raw.money_sound
    override val registrationChannelForCustomerCreated: Boolean = true

    override val rootSafeDrawingPadding: Boolean = false
    override val customerCarMarkerRotationOffsetDeg: Float = 0f
    override val customerCanCancelAfterAccept: Boolean = false

    override val strings: BrandStrings = BrandStrings(
        insufficientWithdrawalBalance = "Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ",
        invalidWithdrawalPhoneNumber = "KPay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်",
    )
}
