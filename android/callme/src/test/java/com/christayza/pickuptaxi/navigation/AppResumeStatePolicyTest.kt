package com.christayza.pickuptaxi.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppResumeStatePolicyTest {

    @Test
    fun fastResumeRequiresLoggedInUser() {
        assertFalse(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = true,
                hasLoggedInPhone = false,
                lastBackgroundAtMs = 1_000L,
                nowMs = 2_000L
            )
        )
    }

    @Test
    fun fastResumeAllowsSystemRestorationOrRecentBackground() {
        assertTrue(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = true,
                hasLoggedInPhone = true,
                lastBackgroundAtMs = 0L,
                nowMs = 10_000L
            )
        )
        assertTrue(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = false,
                hasLoggedInPhone = true,
                lastBackgroundAtMs = 100_000L,
                nowMs = 100_000L + 5L * 60L * 1_000L
            )
        )
        assertFalse(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = false,
                hasLoggedInPhone = true,
                lastBackgroundAtMs = 100_000L,
                nowMs = 100_000L + AppResumeStatePolicy.FAST_RESUME_WINDOW_MS + 1_000L
            )
        )
        assertFalse(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = false,
                hasLoggedInPhone = true,
                lastBackgroundAtMs = 0L,
                nowMs = 100_000L
            )
        )
    }

    @Test
    fun resolvesParameterizedAndStaticRoutesSafely() {
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord-123",
            AppResumeStatePolicy.resolveConcreteRoute(
                "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}",
                orderIdArg = "ord-123"
            )
        )
        assertNull(
            AppResumeStatePolicy.resolveConcreteRoute(
                "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}",
                orderIdArg = ""
            )
        )
        assertEquals(
            "ADMIN_SUPPORT_CHAT_SCREEN/09123456789",
            AppResumeStatePolicy.resolveConcreteRoute(
                "ADMIN_SUPPORT_CHAT_SCREEN/{phone}",
                phoneArg = "09123456789"
            )
        )
        assertEquals("CHAT_SCREEN", AppResumeStatePolicy.resolveConcreteRoute("CHAT_SCREEN"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("SPLASH"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("LOGIN"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("PERMISSION_INTRO"))
    }

    @Test
    fun restoresSubRoutesWithinWindowAndRespectsRoleBoundaries() {
        val now = 1_000_000L
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - 60_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - AppResumeStatePolicy.SUB_ROUTE_RESTORE_WINDOW_MS - 1_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "DRIVER_DASHBOARD",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "ADMIN_MANAGE_USERS",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "SUPER_ADMIN_SETTINGS",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "ADMIN_HUB",
                role = "Admin"
            )
        )
        assertEquals(
            "SUPER_ADMIN_SETTINGS",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "SUPER_ADMIN_SETTINGS",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "SUPER_ADMIN_HUB",
                role = "SuperAdmin"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "DRIVER_DASHBOARD",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "CUSTOMER_HOME",
                role = "Customer"
            )
        )
        assertEquals(
            "CUSTOMER_PRIVATE_CHAT_SCREEN/ord9",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "CUSTOMER_PRIVATE_CHAT_SCREEN/ord9",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "CUSTOMER_HOME",
                role = "Customer"
            )
        )
    }

    @Test
    fun mapsHomeHubByRole() {
        assertEquals("CUSTOMER_HOME", AppResumeStatePolicy.homeHubForRole("Customer", ""))
        assertEquals("DRIVER_DASHBOARD", AppResumeStatePolicy.homeHubForRole("Driver", ""))
        assertEquals("ADMIN_HUB", AppResumeStatePolicy.homeHubForRole("Admin", ""))
        assertEquals("DRIVER_DASHBOARD", AppResumeStatePolicy.homeHubForRole("Admin", "DRIVER_DASHBOARD"))
        assertEquals("SUPER_ADMIN_HUB", AppResumeStatePolicy.homeHubForRole("SuperAdmin", ""))
        assertEquals("MONITOR_HUB", AppResumeStatePolicy.homeHubForRole("Monitor", ""))
    }

    @Test
    fun resolvesInitialDestinationForPermissionsRolesAndLoggedOut() {
        assertEquals(
            "PERMISSION_INTRO",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = false,
                savedPhone = "09123456789",
                savedRole = "Driver",
                lastScreen = "DRIVER_DASHBOARD"
            )
        )
        assertEquals(
            "PERMISSION_INTRO",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = false,
                savedPhone = "",
                savedRole = "",
                lastScreen = ""
            )
        )
        assertEquals(
            "LOGIN",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "",
                savedRole = "",
                lastScreen = ""
            )
        )
        assertEquals(
            "DRIVER_DASHBOARD",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "Driver",
                lastScreen = ""
            )
        )
        assertEquals(
            "DRIVER_DASHBOARD",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "",
                lastScreen = "",
                customerMode = false
            )
        )
        assertEquals(
            "CUSTOMER_HOME",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "",
                lastScreen = "",
                customerMode = true
            )
        )
        assertEquals(
            "SUPER_ADMIN_HUB",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "SuperAdmin",
                lastScreen = ""
            )
        )
        assertEquals(
            "DRIVER_DASHBOARD",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "SuperAdmin",
                lastScreen = "DRIVER_DASHBOARD"
            )
        )
        assertEquals(
            "ADMIN_HUB",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "Admin",
                lastScreen = ""
            )
        )
        assertEquals(
            "MONITOR_HUB",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "09123456789",
                savedRole = "Monitor",
                lastScreen = ""
            )
        )
    }

    @Test
    fun postPermissionDestinationRoutesStoredLoginsToRoleHomeInsteadOfWelcome() {
        assertEquals(
            "WELCOME",
            AppResumeStatePolicy.resolvePostPermissionDestination(
                savedPhone = "",
                savedRole = "",
                lastScreen = ""
            )
        )
        assertEquals(
            "DRIVER_DASHBOARD",
            AppResumeStatePolicy.resolvePostPermissionDestination(
                savedPhone = "09123456789",
                savedRole = "Driver",
                lastScreen = ""
            )
        )
        assertEquals(
            "ADMIN_HUB",
            AppResumeStatePolicy.resolvePostPermissionDestination(
                savedPhone = "09123456789",
                savedRole = "Admin",
                lastScreen = ""
            )
        )
        assertEquals(
            "CUSTOMER_HOME",
            AppResumeStatePolicy.resolvePostPermissionDestination(
                savedPhone = "09123456789",
                savedRole = "",
                lastScreen = "",
                customerMode = true
            )
        )
    }

    @Test
    fun skipsStartupIntroForStoredLoginsOrSystemRestore() {
        assertFalse(
            AppResumeStatePolicy.shouldSkipStartupIntro(
                restoredFromSystem = false,
                hasLoggedInPhone = false
            )
        )
        assertTrue(
            AppResumeStatePolicy.shouldSkipStartupIntro(
                restoredFromSystem = false,
                hasLoggedInPhone = true
            )
        )
        assertTrue(
            AppResumeStatePolicy.shouldSkipStartupIntro(
                restoredFromSystem = true,
                hasLoggedInPhone = false
            )
        )
        assertTrue(
            AppResumeStatePolicy.shouldSkipStartupIntro(
                restoredFromSystem = true,
                hasLoggedInPhone = true
            )
        )
    }

    @Test
    fun startupRestoreSubRouteSkipsSystemRestoreNonFastResumeAndPendingNotification() {
        val now = 1_000_000L
        assertNull(
            AppResumeStatePolicy.selectStartupRestoreSubRoute(
                restoredFromSystem = true,
                fastResume = true,
                hasPendingNotificationTarget = false,
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - 30_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectStartupRestoreSubRoute(
                restoredFromSystem = false,
                fastResume = false,
                hasPendingNotificationTarget = false,
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - 30_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectStartupRestoreSubRoute(
                restoredFromSystem = false,
                fastResume = true,
                hasPendingNotificationTarget = true,
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - 30_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
            AppResumeStatePolicy.selectStartupRestoreSubRoute(
                restoredFromSystem = false,
                fastResume = true,
                hasPendingNotificationTarget = false,
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord1",
                savedAtMs = now - 30_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
    }
}
