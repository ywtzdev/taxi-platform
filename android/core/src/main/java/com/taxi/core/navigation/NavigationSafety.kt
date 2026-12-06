package com.taxi.core.navigation

import androidx.navigation.NavHostController
import com.taxi.core.brand.Brand

/** Prevents rapid double-back taps from removing the final NavHost entry. */
private object BackNavigationGate {
    var lastAcceptedAt: Long = 0L
}

fun NavHostController.safeBack(fallbackRoute: String) {
    val now = System.currentTimeMillis()
    if (now - BackNavigationGate.lastAcceptedAt < 700L) return
    BackNavigationGate.lastAcceptedAt = now

    val popped = if (previousBackStackEntry != null) {
        runCatching { popBackStack() }.getOrDefault(false)
    } else {
        false
    }
    if (!popped) {
        runCatching {
            navigate(fallbackRoute) {
                launchSingleTop = true
                restoreState = true
            }
        }
    }
}

fun homeRouteForRole(role: String?): String {
    val cfg = Brand.config
    return when {
        role.orEmpty().replace(" ", "").equals("SuperAdmin", ignoreCase = true) ->
            if (cfg.superAdminActsAsAdmin) "ADMIN_HUB" else "SUPER_ADMIN_HUB"
        role.equals("Monitor", ignoreCase = true) -> "MONITOR_HUB"
        role.equals("Admin", ignoreCase = true) -> "ADMIN_HUB"
        cfg.customerHomeInRoleRouting &&
            (role.equals("Customer", ignoreCase = true) || role.equals("Passenger", ignoreCase = true)) ->
            "CUSTOMER_HOME"
        else -> "DRIVER_DASHBOARD"
    }
}
