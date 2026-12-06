package com.christayza.pickuptaxi.navigation

import com.taxi.core.feature.chat.ChatReadPolicy

internal object CustomerRoutePolicy {
    private val exactAllowedRoutes = setOf(
        "HISTORY",
        "HISTORY_CHAT_VIEWER",
        "PRIVATE_CHAT_SCREEN",
        "NOTIFICATION_CENTER",
        "NOTIFICATION_SOUND_SETTINGS",
        "CHAT_SCREEN",
        "GUIDE_TERMS",
        "CHANGE_PASSWORD"
    )

    fun isAllowedForCustomer(route: String): Boolean {
        val normalized = route.trim()
        if (normalized.isBlank()) return false
        if (normalized == "CUSTOMER_MANAGEMENT_SCREEN") return false
        return normalized.startsWith("CUSTOMER_") ||
            normalized.startsWith("PRIVATE_CHAT_SCREEN_WITH_ID/") ||
            normalized in exactAllowedRoutes
    }

    fun isStaffRole(role: String): Boolean = ChatReadPolicy.isStaff(role)
}
