package com.taxi.core.brand

import com.taxi.core.core.domain.AccountRole
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.core.notification.NotificationIdentity
import com.taxi.core.core.notification.NotificationRoutingPolicy
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRules
import com.taxi.core.navigation.homeRouteForRole
import com.taxi.core.utils.CustomerTrackingPresentation
import com.taxi.core.utils.NotificationChannels
import com.taxi.core.utils.TripAuditCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies BOTH brand behaviours for every BrandConfig flag introduced in Phase 3.
 */
class Phase3BrandFlagsTest {

    private fun brandFixture(
        brandId: String,
        frozenIsDistinctStatus: Boolean = false,
        superAdminActsAsAdmin: Boolean = false,
        acceptRoleSuffixAliases: Boolean = false,
        customerHomeInRoleRouting: Boolean = false,
        walletScreenRoute: String = "CASH_WALLET_SCREEN",
        routesCustomerAccountCreated: Boolean = true,
        registrationChannelForCustomerCreated: Boolean = true,
        rootSafeDrawingPadding: Boolean = false,
        customerCarMarkerRotationOffsetDeg: Float = 0f,
        customerCanCancelAfterAccept: Boolean = false,
        insufficientWithdrawalBalance: String = "Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ",
        invalidWithdrawalPhoneNumber: String = "KPay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်",
    ): BrandConfig = object : BrandConfig {
        override val brandId = brandId
        override val displayName = brandId
        override val notificationPublicTitle = brandId
        override val prefsFile = "${brandId}Prefs"
        override val syncPrefsFile = "${brandId}Sync"
        override val commissionWalletAttribute = "balance"
        override val cashWalletCreditPresets = listOf(1000, 2000)
        override val appwriteEndpoint = "https://example.invalid/v1"
        override val appwriteProjectId = brandId
        override val appwriteDatabaseId = "${brandId}taxi"
        override val appVersionName = "1.8.1"
        override val appVersionCode = 1
        override val defaultRequestedVehicleClass = "OTHERS"
        override val frozenIsDistinctStatus = frozenIsDistinctStatus
        override val superAdminActsAsAdmin = superAdminActsAsAdmin
        override val acceptRoleSuffixAliases = acceptRoleSuffixAliases
        override val customerHomeInRoleRouting = customerHomeInRoleRouting
        override val walletScreenRoute = walletScreenRoute
        override val routesCustomerAccountCreated = routesCustomerAccountCreated
        override val generalChannelName = "$brandId Alerts"
        override val orderSoundRes = 1
        override val messageSoundRes = 2
        override val walletSoundRes = 3
        override val registrationChannelForCustomerCreated = registrationChannelForCustomerCreated
        override val rootSafeDrawingPadding = rootSafeDrawingPadding
        override val customerCarMarkerRotationOffsetDeg = customerCarMarkerRotationOffsetDeg
        override val customerCanCancelAfterAccept = customerCanCancelAfterAccept
        override val strings = BrandStrings(
            insufficientWithdrawalBalance = insufficientWithdrawalBalance,
            invalidWithdrawalPhoneNumber = invalidWithdrawalPhoneNumber,
        )
    }

    private fun withBrand(config: BrandConfig, block: () -> Unit) {
        Brand.resetForTest()
        Brand.install(config)
        try {
            block()
        } finally {
            Brand.resetForTest()
        }
    }

    @Before
    fun setUp() = Brand.resetForTest()

    @After
    fun tearDown() = Brand.resetForTest()

    @Test
    fun frozenIsDistinctStatusControlsOrderStatusFromWire() {
        withBrand(brandFixture("brandA", frozenIsDistinctStatus = false)) {
            assertEquals(OrderStatus.CANCELLED, OrderStatus.fromWire("frozen"))
            assertEquals(OrderStatus.CANCELLED, OrderStatus.fromWire("ice"))
            assertEquals(OrderStatus.CANCELLED, OrderStatus.fromWire("iced"))
        }
        withBrand(brandFixture("brandB", frozenIsDistinctStatus = true)) {
            assertEquals(OrderStatus.FROZEN, OrderStatus.fromWire("frozen"))
            assertEquals(OrderStatus.FROZEN, OrderStatus.fromWire("ice"))
            assertEquals(OrderStatus.FROZEN, OrderStatus.fromWire("iced"))
        }
    }

    @Test
    fun superAdminAndRoleSuffixAliasesControlAccountRole() {
        withBrand(brandFixture("brandA", superAdminActsAsAdmin = false, acceptRoleSuffixAliases = false)) {
            assertEquals(AccountRole.SUPER_ADMIN, AccountRole.fromWire("SuperAdmin"))
            assertEquals("SUPER_ADMIN_HUB", AccountRole.SUPER_ADMIN.homeRoute)
            assertEquals("SUPER_ADMIN_MANAGE_USERS", AccountRole.SUPER_ADMIN.manageUsersRoute)
            assertEquals(AccountRole.UNKNOWN, AccountRole.fromWire("admin_role"))
            assertEquals(AccountRole.UNKNOWN, AccountRole.fromWire("driver_role"))
            assertEquals(AccountRole.UNKNOWN, AccountRole.fromWire("monitor_role"))
            assertEquals(AccountRole.UNKNOWN, AccountRole.fromWire("superadmin_role"))
        }
        withBrand(brandFixture("brandB", superAdminActsAsAdmin = true, acceptRoleSuffixAliases = true)) {
            assertEquals(AccountRole.ADMIN, AccountRole.fromWire("SuperAdmin"))
            assertEquals("ADMIN_HUB", AccountRole.SUPER_ADMIN.homeRoute)
            assertEquals("ADMIN_MANAGE_USERS", AccountRole.SUPER_ADMIN.manageUsersRoute)
            assertEquals(AccountRole.ADMIN, AccountRole.fromWire("admin_role"))
            assertEquals(AccountRole.DRIVER, AccountRole.fromWire("driver_role"))
            assertEquals(AccountRole.MONITOR, AccountRole.fromWire("monitor_role"))
            assertEquals(AccountRole.ADMIN, AccountRole.fromWire("superadmin_role"))
        }
    }

    @Test
    fun homeRouteForRoleRespectsSuperAdminAndCustomerRoutingFlags() {
        withBrand(brandFixture("brandA", superAdminActsAsAdmin = false, customerHomeInRoleRouting = false)) {
            assertEquals("SUPER_ADMIN_HUB", homeRouteForRole("SuperAdmin"))
            assertEquals("DRIVER_DASHBOARD", homeRouteForRole("Customer"))
            assertEquals("DRIVER_DASHBOARD", homeRouteForRole("Passenger"))
        }
        withBrand(brandFixture("brandB", superAdminActsAsAdmin = true, customerHomeInRoleRouting = true)) {
            assertEquals("ADMIN_HUB", homeRouteForRole("SuperAdmin"))
            assertEquals("CUSTOMER_HOME", homeRouteForRole("Customer"))
            assertEquals("CUSTOMER_HOME", homeRouteForRole("Passenger"))
        }
    }

    @Test
    fun notificationRoutingPolicyRespectsWalletRouteAndCustomerCreatedFlag() {
        withBrand(brandFixture("brandA", walletScreenRoute = "CASH_WALLET_SCREEN", routesCustomerAccountCreated = true)) {
            val admin = NotificationIdentity("u1", "09111", "Admin")
            assertEquals("CASH_WALLET_SCREEN", NotificationRoutingPolicy.localPushRoute("WALLET_EVENT", "", "", admin))
            assertEquals("CUSTOMER_MANAGEMENT_SCREEN", NotificationRoutingPolicy.localPushRoute("CUSTOMER_ACCOUNT_CREATED", "", "", admin))
        }
        withBrand(brandFixture("brandB", walletScreenRoute = "WALLET_SCREEN", routesCustomerAccountCreated = false)) {
            val admin = NotificationIdentity("u1", "09111", "Admin")
            assertEquals("WALLET_SCREEN", NotificationRoutingPolicy.localPushRoute("WALLET_EVENT", "", "", admin))
            assertEquals("ADMIN_HUB", NotificationRoutingPolicy.localPushRoute("CUSTOMER_ACCOUNT_CREATED", "", "", admin))
        }
    }

    @Test
    fun notificationChannelsRespectsCustomerCreatedChannelFlag() {
        withBrand(brandFixture("brandA", registrationChannelForCustomerCreated = true)) {
            assertEquals(NotificationChannels.REGISTRATION, NotificationChannels.channelFor("CUSTOMER_ACCOUNT_CREATED", null))
        }
        withBrand(brandFixture("brandB", registrationChannelForCustomerCreated = false)) {
            assertEquals(NotificationChannels.GENERAL, NotificationChannels.channelFor("CUSTOMER_ACCOUNT_CREATED", null))
            assertEquals("custom_ch", NotificationChannels.channelFor("CUSTOMER_ACCOUNT_CREATED", "custom_ch"))
        }
    }

    @Test
    fun customerTrackingPresentationRespectsRotationOffsetAndCancelFlag() {
        withBrand(brandFixture("brandA", customerCarMarkerRotationOffsetDeg = 0f, customerCanCancelAfterAccept = false)) {
            assertEquals(90f, CustomerTrackingPresentation.markerRotation(90f), 0.001f)
            assertTrue(CustomerTrackingPresentation.canCancel(accepted = false, arrived = false, departed = false))
            assertFalse(CustomerTrackingPresentation.canCancel(accepted = true, arrived = false, departed = false))
        }
        withBrand(brandFixture("brandB", customerCarMarkerRotationOffsetDeg = -145f, customerCanCancelAfterAccept = true)) {
            assertEquals(305f, CustomerTrackingPresentation.markerRotation(90f), 0.001f)
            assertTrue(CustomerTrackingPresentation.canCancel(accepted = true, arrived = false, departed = false))
            assertFalse(CustomerTrackingPresentation.canCancel(accepted = true, arrived = true, departed = false))
            assertFalse(CustomerTrackingPresentation.canCancel(accepted = true, arrived = false, departed = true))
        }
    }

    @Test
    fun financeWithdrawalValidationUsesBrandStrings() {
        val draftOverBalance = CashWithdrawalDraft("U Aung", "0001", "09123456789", "5000", "09123456789")
        val draftBadPhone = CashWithdrawalDraft("U Aung", "0001", "09123456789", "1000", "123")

        withBrand(
            brandFixture(
                "brandA",
                insufficientWithdrawalBalance = "Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ",
                invalidWithdrawalPhoneNumber = "KPay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်",
            )
        ) {
            assertEquals("Cash Wallet လက်ကျန်ငွေ မလုံလောက်ပါ", CashWithdrawalRules.validateDraft(draftOverBalance, 1000).message)
            assertEquals("KPay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်", CashWithdrawalRules.validateDraft(draftBadPhone, 5000).message)
        }

        withBrand(
            brandFixture(
                "brandB",
                insufficientWithdrawalBalance = "Wallet Wallet မလုံလောက်ပါ",
                invalidWithdrawalPhoneNumber = "KBZ/Wave Pay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်",
            )
        ) {
            assertEquals("Wallet Wallet မလုံလောက်ပါ", CashWithdrawalRules.validateDraft(draftOverBalance, 1000).message)
            assertEquals("KBZ/Wave Pay နံပါတ်သည် 09 ဖြင့်စပြီး 9 မှ 11 လုံးဖြစ်ရမည်", CashWithdrawalRules.validateDraft(draftBadPhone, 5000).message)
        }
    }

    @Test
    fun tripAuditCodecPreservesLegacyReservedKey() {
        assertEquals("__callmetaxiFareAuditV13", TripAuditCodec.RESERVED_KEY)
    }
}
