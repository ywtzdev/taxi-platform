package com.chris.mingalarpar.utils

import java.util.Locale

/** Presentation audience only. The original server-side global history ACL is not changed. */
object TakenNoticePolicy {
    private fun matches(left: String?, right: String?): Boolean =
        !left.isNullOrBlank() && !right.isNullOrBlank() && left.trim() == right.trim()
    fun isStaff(role: String): Boolean = role.trim().lowercase(Locale.ROOT).replace(" ", "") in
        setOf("admin", "superadmin", "monitor")
    fun allowed(role: String, userId: String, phone: String, creatorId: String, creatorPhone: String): Boolean {
        if (userId.isBlank() && phone.isBlank()) return false
        return isStaff(role) || matches(userId, creatorId) || matches(phone, creatorPhone)
    }
    fun isTakenText(text: String): Boolean = listOf("ACCEPT_NOTI|", "ACCEPT_NOTI_V2|", "ACCEPT_NOTI_V3|", "ACCEPT_NOTI_V4|").any(text::startsWith)
    fun allowedText(role: String, userId: String, phone: String, text: String): Boolean {
        if (!isTakenText(text)) return true
        val creator = if (text.startsWith("ACCEPT_NOTI_V4|")) text.split('|').getOrNull(5).orEmpty() else ""
        return allowed(role, userId, phone, "", creator)
    }
}
