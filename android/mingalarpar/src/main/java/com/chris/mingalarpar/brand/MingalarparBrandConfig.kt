package com.chris.mingalarpar.brand

import com.chris.mingalarpar.BuildConfig
import com.chris.mingalarpar.R
import com.taxi.core.brand.BrandConfig
import com.taxi.core.brand.BrandStrings

object MingalarparBrandConfig : BrandConfig {
    override val brandId: String = "mingalarpar"
    override val displayName: String = "Mingalar Par Taxi Group"
    override val notificationPublicTitle: String = "Mingalar Par Taxi"
    override val prefsFile: String = "MingalarParTaxiPrefs"
    override val syncPrefsFile: String = "MingalarParTaxiSync"
    override val commissionWalletAttribute: String = "balance"
    override val cashWalletCreditPresets: List<Int> = listOf(1000, 2000)
    override val appwriteEndpoint: String = BuildConfig.APPWRITE_ENDPOINT
    override val appwriteProjectId: String = BuildConfig.APPWRITE_PROJECT_ID
    override val appwriteDatabaseId: String = "mingalarpartaxi"
    override val appVersionName: String = BuildConfig.VERSION_NAME
    override val appVersionCode: Int = BuildConfig.VERSION_CODE

    override val defaultRequestedVehicleClass: String = "FIELDER"
    override val frozenIsDistinctStatus: Boolean = true
    override val superAdminActsAsAdmin: Boolean = true
    override val acceptRoleSuffixAliases: Boolean = true
    override val customerHomeInRoleRouting: Boolean = true
    override val walletScreenRoute: String = "WALLET_SCREEN"
    override val routesCustomerAccountCreated: Boolean = false

    override val generalChannelName: String = "Mingalar Par Taxi Alerts"
    override val orderSoundRes: Int = R.raw.noti_sound
    override val messageSoundRes: Int = R.raw.message_sound
    override val walletSoundRes: Int = R.raw.money_sound
    override val registrationChannelForCustomerCreated: Boolean = false

    override val rootSafeDrawingPadding: Boolean = true
    override val customerCarMarkerRotationOffsetDeg: Float = -145f
    override val customerCanCancelAfterAccept: Boolean = true

    override val strings: BrandStrings = BrandStrings(
        insufficientWithdrawalBalance = "Wallet Wallet မလုံလောက်ပါ",
        invalidWithdrawalPhoneNumber = "KBZ/Wave Pay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်",
    )
}
