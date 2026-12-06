package com.chris.mingalarpar.navigation

import android.content.SharedPreferences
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
        assertFalse(
            AppResumeStatePolicy.shouldFastResume(
                restoredFromSystem = false,
                hasLoggedInPhone = true,
                lastBackgroundAtMs = 200_000L,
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
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord%20123",
            AppResumeStatePolicy.resolveConcreteRoute(
                "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}",
                orderIdArg = "ord 123"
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
        assertNull(
            AppResumeStatePolicy.resolveConcreteRoute(
                "ADMIN_SUPPORT_CHAT_SCREEN/{phone}",
                phoneArg = "   "
            )
        )
        assertEquals("CHAT_SCREEN", AppResumeStatePolicy.resolveConcreteRoute("CHAT_SCREEN"))
        assertEquals("CUSTOMER_WALLET_SCREEN", AppResumeStatePolicy.resolveConcreteRoute("CUSTOMER_WALLET_SCREEN"))
        assertEquals("ORDER_SETTINGS", AppResumeStatePolicy.resolveConcreteRoute("ORDER_SETTINGS"))
        assertEquals("AUTO_FREEZE_SETTINGS", AppResumeStatePolicy.resolveConcreteRoute("AUTO_FREEZE_SETTINGS"))
        assertEquals("WALLET_SCREEN", AppResumeStatePolicy.resolveConcreteRoute("WALLET_SCREEN"))
        assertEquals("APP_SETTINGS", AppResumeStatePolicy.resolveConcreteRoute("APP_SETTINGS"))
        assertEquals("COIN_REDEEM", AppResumeStatePolicy.resolveConcreteRoute("COIN_REDEEM"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("FAKE_ORDER_SCREEN"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("SPLASH"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("LOGIN"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("PERMISSION_INTRO"))
        assertNull(AppResumeStatePolicy.resolveConcreteRoute("PRIVATE_CHAT_SCREEN"))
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
        assertEquals(
            "DISPATCH_SCREEN",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "DISPATCH_SCREEN",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertEquals(
            "CUSTOMER_ORDERS_SCREEN",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "CUSTOMER_ORDERS_SCREEN",
                savedAtMs = now - 10_000L,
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
                savedRoute = "ORDER_SETTINGS",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "AUTO_FREEZE_SETTINGS",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "DRIVER_DASHBOARD",
                role = "Driver"
            )
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "CUSTOMER_WALLET_SCREEN",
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
            "ORDER_SETTINGS",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "ORDER_SETTINGS",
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
                homeHub = "ADMIN_HUB",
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
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "CUSTOMER_MANAGEMENT_SCREEN",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "CUSTOMER_HOME",
                role = "Customer"
            )
        )
        assertEquals(
            "CUSTOMER_WALLET_SCREEN",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "CUSTOMER_WALLET_SCREEN",
                savedAtMs = now - 10_000L,
                nowMs = now,
                homeHub = "CUSTOMER_HOME",
                role = "Customer"
            )
        )
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord9",
            AppResumeStatePolicy.selectRestoreSubRoute(
                savedRoute = "PRIVATE_CHAT_SCREEN_WITH_ID/ord9",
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
        assertEquals("ADMIN_HUB", AppResumeStatePolicy.homeHubForRole("SuperAdmin", ""))
        assertEquals("DRIVER_DASHBOARD", AppResumeStatePolicy.homeHubForRole("SuperAdmin", "DRIVER_DASHBOARD"))
        assertEquals("MONITOR_HUB", AppResumeStatePolicy.homeHubForRole("Monitor", ""))
        assertEquals("DRIVER_DASHBOARD", AppResumeStatePolicy.homeHubForRole("Monitor", "DRIVER_DASHBOARD"))
    }

    @Test
    fun clearTransientResumeStateRemovesOnlyTransientKeys() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("LOGGED_IN_PHONE", "09123456789")
            .putString("USER_ROLE", "Driver")
            .putString("LAST_SCREEN", "DRIVER_DASHBOARD")
            .putLong(AppResumeStatePolicy.KEY_LAST_BACKGROUND_AT_MS, 500_000L)
            .apply()
        AppResumeStatePolicy.recordRoute(
            prefs = prefs,
            routeTemplate = "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}",
            orderIdArg = "ord-77",
            nowMs = 500_000L
        )
        assertTrue(AppResumeStatePolicy.shouldFastResume(prefs, restoredFromSystem = false, nowMs = 510_000L))
        assertEquals(
            "PRIVATE_CHAT_SCREEN_WITH_ID/ord-77",
            prefs.getString(AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE, "")
        )

        AppResumeStatePolicy.clearTransientResumeState(prefs)

        assertFalse(AppResumeStatePolicy.shouldFastResume(prefs, restoredFromSystem = false, nowMs = 510_000L))
        assertEquals(0L, prefs.getLong(AppResumeStatePolicy.KEY_LAST_BACKGROUND_AT_MS, 0L))
        assertEquals("", prefs.getString(AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE, ""))
        assertEquals(0L, prefs.getLong(AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE_AT_MS, 0L))
        assertEquals("09123456789", prefs.getString("LOGGED_IN_PHONE", ""))
        assertEquals("Driver", prefs.getString("USER_ROLE", ""))
        assertEquals("DRIVER_DASHBOARD", prefs.getString("LAST_SCREEN", ""))
    }

    @Test
    fun resolvesInitialDestinationForPermissionsRolesOnboardingAndLoggedOut() {
        assertEquals(
            "PERMISSION_INTRO",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = false,
                savedPhone = "09123456789",
                savedRole = "Driver",
                lastScreen = "DRIVER_DASHBOARD",
                onboardingComplete = true
            )
        )
        assertEquals(
            "WELCOME",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "",
                savedRole = "",
                lastScreen = "",
                onboardingComplete = false
            )
        )
        assertEquals(
            "LOGIN",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "",
                savedRole = "",
                lastScreen = "",
                onboardingComplete = true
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
            "ADMIN_HUB",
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
                savedRole = "Admin",
                lastScreen = "DRIVER_DASHBOARD"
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
                savedRole = "SuperAdmin",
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

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) { removals.add(key); pending.remove(key) } }
            override fun clear() = apply { clearAll = true; pending.clear(); removals.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
    }
}
