package com.christayza.pickuptaxi.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomerRoutePolicyTest {

    @Test
    fun customerAllowedRoutesIncludePrivateChatWithIdSupportChatAndNotifications() {
        val allowed = listOf(
            "CUSTOMER_HOME",
            "CUSTOMER_ORDERS_SCREEN",
            "CUSTOMER_HISTORY_SCREEN",
            "CUSTOMER_PROFILE_SCREEN",
            "CUSTOMER_SUPPORT_CHAT",
            "CUSTOMER_PRIVATE_CHAT_SCREEN/{orderId}",
            "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}",
            "PRIVATE_CHAT_SCREEN_WITH_ID/order-123",
            "PRIVATE_CHAT_SCREEN",
            "CHAT_SCREEN",
            "NOTIFICATION_CENTER",
            "NOTIFICATION_SOUND_SETTINGS",
            "HISTORY",
            "HISTORY_CHAT_VIEWER"
        )
        for (route in allowed) {
            assertTrue("Expected customer route to be allowed: $route", CustomerRoutePolicy.isAllowedForCustomer(route))
        }
    }

    @Test
    fun customerRoutePolicyBlocksStaffAndDriverRoutes() {
        val blocked = listOf(
            "",
            "CUSTOMER_MANAGEMENT_SCREEN",
            "DRIVER_DASHBOARD",
            "DISPATCH_SCREEN",
            "ADMIN_HUB",
            "SUPER_ADMIN_HUB",
            "MONITOR_HUB",
            "ADMIN_SUPPORT_SESSIONS",
            "ADMIN_SUPPORT_CHAT_SCREEN/{phone}",
            "ADMIN_GROUP_CHAT",
            "TOP_UP_SCREEN",
            "CASH_WALLET_SCREEN"
        )
        for (route in blocked) {
            assertFalse("Expected route to be blocked for customer: $route", CustomerRoutePolicy.isAllowedForCustomer(route))
        }
    }

    @Test
    fun staffRoleDetectionNormalizesSpacingAndCase() {
        for (role in listOf("Admin", "SuperAdmin", "Super Admin", "super_admin", "Monitor", "Moderator")) {
            assertTrue("Expected staff role: $role", CustomerRoutePolicy.isStaffRole(role))
        }
        for (role in listOf("Driver", "Customer", "", "User")) {
            assertFalse("Expected non-staff role: $role", CustomerRoutePolicy.isStaffRole(role))
        }
    }
}
