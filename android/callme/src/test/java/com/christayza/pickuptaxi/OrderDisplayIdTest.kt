package com.christayza.pickuptaxi

import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.taxi.core.models.AppSettings
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.taxi.core.brand.Brand
import com.christayza.pickuptaxi.brand.CallMeBrandConfig
import org.junit.Before

class OrderDisplayIdTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(CallMeBrandConfig)
    }

    @After
    fun resetCapabilities() {
        BackendCapabilityRegistry.reset()
    }

    @Test
    fun legacyModePreservesCurrentAppOrderDisplay() {
        val order = RideOrder(id = "order-document", visibleOrderId = "7")

        assertEquals("Order-7", OrderDisplayId.forOrder(order))
    }

    @Test
    fun legacyModePreservesCurrentManualTripDisplay() {
        val trip = TripRecord(id = "trip-ABCDEF", isManualTrip = true)

        assertEquals("Man-CDEF", OrderDisplayId.forTrip(trip))
    }

    @Test
    fun enabledModePrefersCanonicalV2Id() {
        enableOrderIdV2()
        val order = RideOrder(
            id = "order-document",
            visibleOrderId = "91",
            isDongOrder = false,
            orderDisplayIdV2 = "app-m001",
            orderIdSchemeVersion = 2
        )

        assertEquals("App-M001", OrderDisplayId.forOrder(order))
    }

    @Test
    fun enabledModeDerivesAppDongIdFromLegacyNumber() {
        enableOrderIdV2()
        val order = RideOrder(
            id = "order-document",
            visibleOrderId = "7",
            isDongOrder = true
        )

        assertEquals("App-D007", OrderDisplayId.forOrder(order))
    }

    @Test
    fun enabledModeUsesManualMeterV2Id() {
        enableOrderIdV2()
        val trip = TripRecord(
            id = "trip-document",
            isManualTrip = true,
            isDongOrder = false,
            orderDisplayIdV2 = "Man-M008",
            orderIdSchemeVersion = 2
        )

        assertEquals("Man-M008", OrderDisplayId.forTrip(trip))
    }

    @Test
    fun enabledModeUsesManualDongV2Id() {
        enableOrderIdV2()
        val trip = TripRecord(
            id = "trip-document",
            isManualTrip = true,
            isDongOrder = true,
            orderDisplayIdV2 = "Man-D009",
            orderIdSchemeVersion = 2
        )

        assertEquals("Man-D009", OrderDisplayId.forTrip(trip))
    }

    @Test
    fun enabledModeKeepsHistoricalManualTripLegacyUntilBackfill() {
        enableOrderIdV2()
        val trip = TripRecord(id = "trip-ABCDEF", isManualTrip = true)

        assertEquals("Man-CDEF", OrderDisplayId.forTrip(trip))
    }

    @Test
    fun canonicalValidationRejectsOutOfRangeValues() {
        assertEquals("App-M999", OrderDisplayId.canonicalOrNull("app-m999"))
        assertNull(OrderDisplayId.canonicalOrNull("App-M000"))
        assertNull(OrderDisplayId.canonicalOrNull("App-M1000"))
    }

    private fun enableOrderIdV2() {
        BackendCapabilityRegistry.updateFrom(AppSettings(orderIdV2Enabled = true))
    }
    @Test
    fun rewritesLegacySystemChatOrderTokens() {
        assertEquals("Order ID App-M007 ကို User ID 001 က လက်ခံလိုက်ပါပြီ။", OrderDisplayId.rewriteLegacySystemText("Order ID Order-7 ကို User ID 001 က လက်ခံလိုက်ပါပြီ။", "App-M007"))
        assertEquals("App-D009 ကို userID 010 မှ ကောက်ယူသွားပါပြီ။", OrderDisplayId.rewriteLegacySystemText("OrderID009 ကို userID 010 မှ ကောက်ယူသွားပါပြီ။", "App-D009"))
        assertEquals("Man-M008 ခရီးစဉ်ပြီးဆုံးပါပြီ။", OrderDisplayId.rewriteLegacySystemText("Man-CDEF ခရီးစဉ်ပြီးဆုံးပါပြီ။", "Man-M008"))
    }


    @Test
    fun customerCsIdsRemainCanonicalInBothCapabilityModes() {
        for (enabled in listOf(false, true)) {
            BackendCapabilityRegistry.updateFrom(AppSettings(orderIdV2Enabled = enabled))
            for (id in listOf("CS-M001", "CS-D007")) {
                val order = RideOrder(id = "uuid", visibleOrderId = id, orderDisplayIdV2 = id, customerPortalOrder = true)
                assertEquals(id, OrderDisplayId.forOrder(order))
                assertEquals(id, OrderDisplayId.tokenForOrder(order))
                assertEquals(id, OrderDisplayId.forAppOrderData(id, false, id, "uuid"))
                assertEquals(id, OrderDisplayId.forTrip(TripRecord(id = "uuid", visibleOrderId = id, orderDisplayIdV2 = id)))
            }
        }
    }

    @Test
    fun authoritativeCustomerIdWinsOverAnOldDisplayField() {
        val order = RideOrder(id = "uuid", visibleOrderId = "App-M001", orderDisplayIdV2 = "CS-M001", customerPortalOrder = true)
        assertEquals("CS-M001", OrderDisplayId.forOrder(order))
        assertEquals("CS-M001", OrderDisplayId.forAppOrderData("App-M001", false, "CS-M001", "uuid"))
        assertEquals("CS-D007", OrderDisplayId.canonicalOrNull("cs-d007"))
        assertNull(OrderDisplayId.canonicalOrNull("CS-M000"))
        assertNull(OrderDisplayId.canonicalOrNull("CS-M1000"))
    }
}
