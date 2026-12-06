package com.taxi.core.models

import com.taxi.core.brand.Brand
import com.taxi.core.brand.BrandConfig
import com.taxi.core.brand.BrandStrings
import com.taxi.core.ui.components.orders.TransferOrderUiPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies Phase 4a BrandConfig-driven defaults in AppModels and TransferOrderUiPolicy
 * for BOTH Call Me and Mingalarpar configurations.
 */
class Phase4aModelsAndTransferTest {

    private fun brandFixture(brandId: String, defaultVehicle: String): BrandConfig = object : BrandConfig {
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
        override val defaultRequestedVehicleClass = defaultVehicle
        override val frozenIsDistinctStatus = false
        override val superAdminActsAsAdmin = false
        override val acceptRoleSuffixAliases = false
        override val customerHomeInRoleRouting = false
        override val walletScreenRoute = "WALLET_SCREEN"
        override val routesCustomerAccountCreated = false
        override val generalChannelName = "$brandId Alerts"
        override val orderSoundRes = 1
        override val messageSoundRes = 2
        override val walletSoundRes = 3
        override val registrationChannelForCustomerCreated = false
        override val rootSafeDrawingPadding = false
        override val customerCarMarkerRotationOffsetDeg = 0f
        override val customerCanCancelAfterAccept = false
        override val strings = BrandStrings("Insufficient", "Invalid")
    }

    private fun withBrand(brandId: String, defaultVehicle: String, block: () -> Unit) {
        Brand.resetForTest()
        Brand.install(brandFixture(brandId, defaultVehicle))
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
    fun rideOrderAndTripRecordUseBrandDefaultRequestedVehicleClass() {
        withBrand("callme", "OTHERS") {
            assertEquals("OTHERS", RideOrder().requestedVehicleClass)
            assertEquals("OTHERS", TripRecord().requestedVehicleClass)
        }
        withBrand("mingalarpar", "FIELDER") {
            assertEquals("FIELDER", RideOrder().requestedVehicleClass)
            assertEquals("FIELDER", TripRecord().requestedVehicleClass)
        }
    }

    @Test
    fun allKeepModelsSupportNoArgConstruction() {
        withBrand("callme", "OTHERS") {
            assertEquals("", AppSettings().driverExtraSlot1Name)
            assertEquals(0, UserAccount().coinBalance)
            assertEquals("", DriverProfile().vehicleClass)
            assertEquals(0.0, RoutePoint().lat, 0.0)
            assertEquals("Driver", ActiveDriverLocation().role)
            assertEquals("", ExtraCharge().reason)
            assertEquals("text", ChatMessage().type)
            assertEquals("", TopUpRecord().walletType)
            assertEquals("", RideOrder().specialPricingJson)
            assertEquals(0.0, RideOrder().dropoffLat, 0.0)
            assertEquals(0, TripRecord().coinAwarded)
        }
    }

    @Test
    fun transferOrderUiPolicyResolvesLocalTenantFromBrandId() {
        withBrand("callme", "OTHERS") {
            val outbound = RideOrder(transferId = "t1", transferDirection = "out", creatorId = "0001", acceptedById = "0002")
            val inbound = RideOrder(transferId = "t2", transferDirection = "in", creatorId = "0001", acceptedById = "0002")
            assertEquals("CallMe", TransferOrderUiPolicy.originLabel(outbound))
            assertEquals("Mingalarpar", TransferOrderUiPolicy.originLabel(inbound))
            assertTrue(TransferOrderUiPolicy.participantLabel(outbound, creator = false).endsWith("(Mingalarpar)"))
        }
        withBrand("mingalarpar", "FIELDER") {
            val outbound = RideOrder(transferId = "t1", transferDirection = "out", creatorId = "0001", acceptedById = "0002")
            val inbound = RideOrder(transferId = "t2", transferDirection = "in", creatorId = "0001", acceptedById = "0002")
            assertEquals("Mingalarpar", TransferOrderUiPolicy.originLabel(outbound))
            assertEquals("CallMe", TransferOrderUiPolicy.originLabel(inbound))
            assertTrue(TransferOrderUiPolicy.participantLabel(outbound, creator = false).endsWith("(CallMe)"))
        }
    }
}
