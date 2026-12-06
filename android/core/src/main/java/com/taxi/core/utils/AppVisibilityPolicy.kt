package com.taxi.core.utils

/**
 *
 * Internal authentication/RBAC values are never rewritten. This policy is used
 * only for public list rendering and message parsing.
 */
object AppVisibilityPolicy {
    fun normalizedRole(value: String): String =
        value.trim().lowercase().replace(" ", "").replace("_", "")

    fun isSuperAdminRole(value: String): Boolean =
        normalizedRole(value) == "superadmin"

    fun publicSenderRole(value: String): String =
        if (isSuperAdminRole(value)) "Staff" else value

    fun publicSenderName(name: String, role: String): String {
        if (!isSuperAdminRole(role)) return name
        val clean = name.trim()
        return if (clean.isBlank() || clean.contains("superadmin", ignoreCase = true) ||
            clean.contains("super admin", ignoreCase = true)) {
            "Staff"
        } else {
            clean
        }
    }

    fun publicSenderPhone(value: String, role: String): String =
        if (isSuperAdminRole(role) && isSuperAdminRole(value)) "Staff" else value
}
