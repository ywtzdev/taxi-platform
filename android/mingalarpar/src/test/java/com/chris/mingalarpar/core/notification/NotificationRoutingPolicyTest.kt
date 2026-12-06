package com.chris.mingalarpar.core.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.taxi.core.core.notification.NotificationIdentity
import com.taxi.core.core.notification.NotificationRoutingPolicy
import com.taxi.core.brand.Brand
import com.chris.mingalarpar.brand.MingalarparBrandConfig
import org.junit.Before

class NotificationRoutingPolicyTest {
    @Before
    fun installBrandConfig() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
    }

    private val creator = NotificationIdentity("creator-id", "09910000001", "Driver")
    private val taker = NotificationIdentity("driver-b", "09910000002", "Driver")
    private val staff = NotificationIdentity("admin-id", "09910000003", "Admin")

    @Test
    fun acceptingUserIsSuppressedByEitherStableIdentity() {
        assertTrue(
            NotificationRoutingPolicy.shouldSuppressAcceptedForTaker(
                taker,
                acceptedUserId = "driver-b",
                acceptedPhone = ""
            )
        )
        assertTrue(
            NotificationRoutingPolicy.shouldSuppressAcceptedForTaker(
                taker,
                acceptedUserId = "",
                acceptedPhone = "09910000002"
            )
        )
        assertFalse(
            NotificationRoutingPolicy.shouldSuppressAcceptedForTaker(
                creator,
                acceptedUserId = "driver-b",
                acceptedPhone = "09910000002"
            )
        )
    }

    @Test
    fun acceptedOrderRoutesCreatorAndStaffCorrectly() {
        assertEquals(
            "CUSTOMER_ORDERS_SCREEN",
            NotificationRoutingPolicy.acceptedRoute(creator, creatorPhone = creator.phone)
        )
        assertEquals(
            "ADMIN_HISTORY_ORDERS",
            NotificationRoutingPolicy.acceptedRoute(staff, creatorPhone = creator.phone)
        )
        assertEquals(
            "DRIVER_DASHBOARD",
            NotificationRoutingPolicy.acceptedRoute(taker, creatorPhone = creator.phone)
        )
    }

    @Test
    fun privateChatAndRegistrationRoutesKeepProductionStrings() {
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/order-77",
            NotificationRoutingPolicy.localPushRoute(
                action = "CHAT_MESSAGE",
                orderId = "order-77",
                creatorPhone = "",
                identity = creator
            )
        )
        assertEquals(
            "ADMIN_MANAGE_USERS",
            NotificationRoutingPolicy.localPushRoute(
                action = "REGISTRATION_PENDING",
                orderId = "",
                creatorPhone = "",
                identity = staff
            )
        )
    }

    @Test
    fun previousSignedInAccountHistoryIsRejected() {
        assertTrue(NotificationRoutingPolicy.shouldHidePreviousAccountItem("09999999999", creator))
        assertFalse(NotificationRoutingPolicy.shouldHidePreviousAccountItem(creator.phone, creator))
        assertFalse(NotificationRoutingPolicy.shouldHidePreviousAccountItem("", creator))
    }
}
