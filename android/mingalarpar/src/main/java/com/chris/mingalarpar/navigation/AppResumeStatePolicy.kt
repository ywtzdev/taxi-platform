package com.chris.mingalarpar.navigation

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.net.URLEncoder

/**
 * Preserves the active screen across brief backgrounding / OS process death
 * without breaking genuine cold launches or explicit logout/close flows.
 */
object AppResumeStatePolicy {
    private const val PREFS_NAME = "MingalarParTaxiPrefs"
    const val KEY_LAST_BACKGROUND_AT_MS = "LAST_BACKGROUND_AT_MS"
    const val KEY_LAST_RESUME_ROUTE = "LAST_RESUME_ROUTE"
    const val KEY_LAST_RESUME_ROUTE_AT_MS = "LAST_RESUME_ROUTE_AT_MS"

    const val FAST_RESUME_WINDOW_MS = 60L * 60L * 1_000L
    const val SUB_ROUTE_RESTORE_WINDOW_MS = 30L * 60L * 1_000L

    private val RESTORABLE_STATIC_ROUTES = setOf(
        "DRIVER_DASHBOARD",
        "ADMIN_HUB",
        "SUPER_ADMIN_HUB",
        "MONITOR_HUB",
        "CUSTOMER_HOME",
        "CHAT_SCREEN",
        "ADMIN_GROUP_CHAT",
        "ADMIN_SUPPORT_SESSIONS",
        "CUSTOMER_ORDERS_SCREEN",
        "ACTIVE_ORDERS",
        "ICE_ORDERS",
        "HISTORY",
        "PERSONAL_REPORT",
        "DISPATCH_SCREEN",
        "WALLET_SCREEN",
        "TOP_UP_SCREEN",
        "CASH_WALLET_SCREEN",
        "CASH_CREDIT_SCREEN",
        "MONITOR_CASH_CREDIT_SCREEN",
        "COIN_REDEEM",
        "NOTIFICATION_CENTER",
        "APP_SETTINGS",
        "TICKER_BANNER_SETTINGS",
        "ANNOUNCEMENT_ADMIN",
        "ORDER_SETTINGS",
        "AUTO_FREEZE_SETTINGS",
        "TRANSFER_RECORDS",
        "ADMIN_HISTORY_ORDERS",
        "ADMIN_MANAGE_USERS",
        "SUPER_ADMIN_MANAGE_USERS",
        "ADMIN_REPORTS",
        "SUPER_ADMIN_REPORTS",
        "SUPER_ADMIN_SETTINGS",
        "STAFF_PORTAL_LIVE_MAP",
        "CUSTOMER_MANAGEMENT_SCREEN",
        "SAVED_LOCATIONS_SCREEN",
        "CUSTOMER_HISTORY_SCREEN",
        "CUSTOMER_PROFILE_SCREEN",
        "CUSTOMER_WALLET_SCREEN",
        "CUSTOMER_WALLET",
        "CUSTOMER_TRIPS"
    )

    private val STAFF_ONLY_PREFIXES = setOf(
        "ADMIN_",
        "SUPER_ADMIN_",
        "MONITOR_",
        "STAFF_"
    )

    private val STAFF_ONLY_EXACT = setOf(
        "ANNOUNCEMENT_ADMIN",
        "ORDER_SETTINGS",
        "AUTO_FREEZE_SETTINGS",
        "TRANSFER_RECORDS",
        "CASH_CREDIT_SCREEN",
        "CUSTOMER_MANAGEMENT_SCREEN",
        "TICKER_BANNER_SETTINGS"
    )

    private val CUSTOMER_ONLY_EXACT = setOf(
        "CUSTOMER_HOME",
        "CUSTOMER_HISTORY_SCREEN",
        "CUSTOMER_PROFILE_SCREEN",
        "CUSTOMER_WALLET_SCREEN",
        "CUSTOMER_WALLET",
        "CUSTOMER_TRIPS"
    )

    private val CUSTOMER_ALLOWED_EXACT = setOf(
        "NOTIFICATION_CENTER",
        "CHAT_SCREEN",
        "TOP_UP_SCREEN"
    )

    fun hasStoredLogin(savedPhone: String?): Boolean = !savedPhone.isNullOrBlank()

    fun hasStoredLogin(prefs: SharedPreferences): Boolean =
        hasStoredLogin(prefs.getString("LOGGED_IN_PHONE", ""))

    fun shouldSkipStartupIntro(
        restoredFromSystem: Boolean,
        hasLoggedInPhone: Boolean
    ): Boolean = restoredFromSystem || hasLoggedInPhone

    fun shouldSkipStartupIntro(
        prefs: SharedPreferences,
        restoredFromSystem: Boolean
    ): Boolean = shouldSkipStartupIntro(
        restoredFromSystem = restoredFromSystem,
        hasLoggedInPhone = hasStoredLogin(prefs)
    )

    fun hasMandatoryPermissions(context: Context): Boolean {
        val mandatoryPermissions = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val hasRuntimePermissions = mandatoryPermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        val hasOverlayPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            Settings.canDrawOverlays(context)
        return hasRuntimePermissions && hasOverlayPermission
    }

    fun resolveInitialDestination(
        hasAllPermissions: Boolean,
        savedPhone: String?,
        savedRole: String?,
        lastScreen: String?,
        customerMode: Boolean = false,
        onboardingComplete: Boolean = false
    ): String {
        if (!hasAllPermissions) return "PERMISSION_INTRO"
        if (hasStoredLogin(savedPhone)) {
            val effectiveRole = savedRole?.trim().orEmpty().ifBlank {
                if (customerMode) "Customer" else "Driver"
            }
            return homeHubForRole(effectiveRole, lastScreen)
        }
        return if (onboardingComplete) "LOGIN" else "WELCOME"
    }

    fun resolveInitialDestination(
        context: Context,
        prefs: SharedPreferences
    ): String {
        val onboardingComplete = context.getSharedPreferences(
            "MingalarParIntroPrefs",
            Context.MODE_PRIVATE
        ).getBoolean("onboarding_complete_v1", false)
        return resolveInitialDestination(
            hasAllPermissions = hasMandatoryPermissions(context),
            savedPhone = prefs.getString("LOGGED_IN_PHONE", ""),
            savedRole = prefs.getString("USER_ROLE", ""),
            lastScreen = prefs.getString("LAST_SCREEN", ""),
            customerMode = prefs.getBoolean("CALLME_CUSTOMER_MODE", false),
            onboardingComplete = onboardingComplete
        )
    }

    fun resolvePostPermissionDestination(
        savedPhone: String?,
        savedRole: String?,
        lastScreen: String?,
        customerMode: Boolean = false
    ): String {
        if (hasStoredLogin(savedPhone)) {
            val effectiveRole = savedRole?.trim().orEmpty().ifBlank {
                if (customerMode) "Customer" else "Driver"
            }
            return homeHubForRole(effectiveRole, lastScreen)
        }
        return "WELCOME"
    }

    fun resolvePostPermissionDestination(prefs: SharedPreferences): String =
        resolvePostPermissionDestination(
            savedPhone = prefs.getString("LOGGED_IN_PHONE", ""),
            savedRole = prefs.getString("USER_ROLE", ""),
            lastScreen = prefs.getString("LAST_SCREEN", ""),
            customerMode = prefs.getBoolean("CALLME_CUSTOMER_MODE", false)
        )

    fun shouldFastResume(
        restoredFromSystem: Boolean,
        hasLoggedInPhone: Boolean,
        lastBackgroundAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!hasLoggedInPhone) return false
        if (restoredFromSystem) return true
        return lastBackgroundAtMs > 0L &&
            nowMs >= lastBackgroundAtMs &&
            (nowMs - lastBackgroundAtMs) <= FAST_RESUME_WINDOW_MS
    }

    fun shouldFastResume(
        prefs: SharedPreferences,
        restoredFromSystem: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val hasPhone = !prefs.getString("LOGGED_IN_PHONE", "").isNullOrBlank()
        val lastBg = prefs.getLong(KEY_LAST_BACKGROUND_AT_MS, 0L)
        return shouldFastResume(
            restoredFromSystem = restoredFromSystem,
            hasLoggedInPhone = hasPhone,
            lastBackgroundAtMs = lastBg,
            nowMs = nowMs
        )
    }

    fun resolveConcreteRoute(
        routeTemplate: String?,
        orderIdArg: String? = null,
        phoneArg: String? = null
    ): String? {
        val template = routeTemplate?.trim().orEmpty()
        if (template.isEmpty()) return null
        return when (template) {
            "PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}" -> {
                val id = orderIdArg?.trim().orEmpty()
                if (id.isEmpty()) null else "PRIVATE_CHAT_SCREEN_WITH_ID/${encodeSegment(id)}"
            }
            "ADMIN_SUPPORT_CHAT_SCREEN/{phone}" -> {
                val phone = phoneArg?.trim().orEmpty()
                if (phone.isEmpty()) null else "ADMIN_SUPPORT_CHAT_SCREEN/${encodeSegment(phone)}"
            }
            else -> if (template in RESTORABLE_STATIC_ROUTES) template else null
        }
    }

    fun selectStartupRestoreSubRoute(
        restoredFromSystem: Boolean,
        fastResume: Boolean,
        hasPendingNotificationTarget: Boolean,
        savedRoute: String?,
        savedAtMs: Long,
        nowMs: Long,
        homeHub: String,
        role: String
    ): String? {
        if (restoredFromSystem || !fastResume || hasPendingNotificationTarget) return null
        return selectRestoreSubRoute(
            savedRoute = savedRoute,
            savedAtMs = savedAtMs,
            nowMs = nowMs,
            homeHub = homeHub,
            role = role
        )
    }

    fun selectRestoreSubRoute(
        savedRoute: String?,
        savedAtMs: Long,
        nowMs: Long,
        homeHub: String,
        role: String
    ): String? {
        val route = savedRoute?.trim().orEmpty()
        if (route.isEmpty() || route == homeHub) return null
        if (!isRestorableConcreteRoute(route)) return null
        if (savedAtMs <= 0L || nowMs < savedAtMs || (nowMs - savedAtMs) > SUB_ROUTE_RESTORE_WINDOW_MS) {
            return null
        }
        val normalizedRole = role.trim()
        if (normalizedRole.equals("Customer", ignoreCase = true) ||
            normalizedRole.equals("Passenger", ignoreCase = true)
        ) {
            return if (isAllowedForCustomer(route)) route else null
        }
        if (route in CUSTOMER_ONLY_EXACT) return null
        val isStaff = isStaffRole(normalizedRole)
        if (!isStaff && isStaffOnlyRoute(route)) return null
        if (route == "TICKER_BANNER_SETTINGS" &&
            !com.taxi.core.feature.ticker.TickerBannerPolicy.canEditTicker(normalizedRole)
        ) return null
        val isSuperAdmin = normalizedRole.equals("SuperAdmin", ignoreCase = true) ||
            normalizedRole.equals("Super Admin", ignoreCase = true)
        if (!isSuperAdmin && route.startsWith("SUPER_ADMIN_")) return null
        return route
    }

    fun homeHubForRole(savedRole: String?, lastScreen: String?): String = when (savedRole?.trim()) {
        "SuperAdmin", "Super Admin" -> if (lastScreen == "DRIVER_DASHBOARD") "DRIVER_DASHBOARD" else "ADMIN_HUB"
        "Admin", "Moderator" -> if (lastScreen == "DRIVER_DASHBOARD") "DRIVER_DASHBOARD" else "ADMIN_HUB"
        "Monitor" -> if (lastScreen == "DRIVER_DASHBOARD") "DRIVER_DASHBOARD" else "MONITOR_HUB"
        "Customer", "Passenger" -> "CUSTOMER_HOME"
        else -> "DRIVER_DASHBOARD"
    }

    fun markBackgrounded(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString("LOGGED_IN_PHONE", "").isNullOrBlank()) return
        prefs.edit().putLong(KEY_LAST_BACKGROUND_AT_MS, nowMs).commit()
    }

    fun recordRoute(
        prefs: SharedPreferences,
        routeTemplate: String?,
        orderIdArg: String? = null,
        phoneArg: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val concrete = resolveConcreteRoute(routeTemplate, orderIdArg, phoneArg) ?: return
        prefs.edit()
            .putString(KEY_LAST_RESUME_ROUTE, concrete)
            .putLong(KEY_LAST_RESUME_ROUTE_AT_MS, nowMs)
            .apply()
    }

    fun clearTransientResumeState(prefs: SharedPreferences) {
        prefs.edit()
            .remove(KEY_LAST_BACKGROUND_AT_MS)
            .remove(KEY_LAST_RESUME_ROUTE)
            .remove(KEY_LAST_RESUME_ROUTE_AT_MS)
            .commit()
    }

    fun clearTransientResumeState(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        clearTransientResumeState(prefs)
    }

    private fun isRestorableConcreteRoute(route: String): Boolean {
        if (route in RESTORABLE_STATIC_ROUTES) return true
        if (route.startsWith("PRIVATE_CHAT_SCREEN_WITH_ID/")) {
            return route.substringAfter("PRIVATE_CHAT_SCREEN_WITH_ID/").isNotBlank()
        }
        if (route.startsWith("ADMIN_SUPPORT_CHAT_SCREEN/")) {
            return route.substringAfter("ADMIN_SUPPORT_CHAT_SCREEN/").isNotBlank()
        }
        return false
    }

    private fun isAllowedForCustomer(route: String): Boolean {
        val normalized = route.trim()
        if (normalized.isBlank() || normalized == "CUSTOMER_MANAGEMENT_SCREEN") return false
        return normalized.startsWith("CUSTOMER_") ||
            normalized.startsWith("PRIVATE_CHAT_SCREEN_WITH_ID/") ||
            normalized in CUSTOMER_ALLOWED_EXACT
    }

    private fun isStaffRole(role: String): Boolean =
        role.trim().lowercase().replace(" ", "").replace("_", "") in
            setOf("superadmin", "admin", "monitor", "moderator")

    private fun isStaffOnlyRoute(route: String): Boolean =
        route in STAFF_ONLY_EXACT || STAFF_ONLY_PREFIXES.any { route.startsWith(it) }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
