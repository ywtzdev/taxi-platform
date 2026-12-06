package com.taxi.core.feature.chat

import com.taxi.core.models.ChatMessage

/** CALLME_CHAT_READ_SUPPORT_V1: shared support read is directional, never a group-chat receipt. */
object ChatReadPolicy {
    fun role(value: String): String = value.trim().lowercase().replace(" ", "").replace("_", "").replace("-", "")
    fun isStaff(value: String): Boolean = role(value) in setOf("admin", "superadmin", "monitor", "moderator")
    fun isStaffSender(message: ChatMessage): Boolean = isStaff(message.senderRole) ||
        role(message.senderRole) == "staff" || role(message.senderPhone) in setOf("admin", "staff", "superadmin")
    fun isCustomerSupport(message: ChatMessage): Boolean =
        message.senderId != "system" && !isStaffSender(message)
    fun incoming(message: ChatMessage, category: String, channel: String,
                 userId: String, phone: String, staff: Boolean): Boolean {
        if (message.type.trim().equals("chat_bell", ignoreCase = true)) return false
        if (message.senderId == userId && userId.isNotBlank()) return false
        if (message.senderPhone == phone && phone.isNotBlank()) return false
        return when (category) {
            "support_chats" -> if (staff) isCustomerSupport(message)
                else channel == phone && !isCustomerSupport(message)
            "admin_group_chat" -> staff
            "private_messages", "group_chat" -> true
            else -> false
        }
    }
    fun legacyKey(category: String, channel: String, staff: Boolean): String = when (category) {
        "support_chats" -> if (staff) "LAST_SEEN_ADMIN_SUPPORT_$channel" else "LAST_SEEN_SUPPORT"
        "admin_group_chat" -> "LAST_SEEN_ADMIN_GROUP"
        "private_messages" -> "LAST_SEEN_PRIVATE_$channel"
        else -> "LAST_SEEN_GROUP"
    }
}

enum class SupportReadFilter { ALL, UNREAD, READ }
enum class ChatTimeOrder { LATEST, EARLIEST }

data class SupportIdentity(val phone: String, val userId: String, val name: String,
                           val hidden: Boolean = false, val ambiguous: Boolean = false)
data class SupportThread(val phone: String, val timestamp: Long, val unread: Int,
                         val identity: SupportIdentity)

object SupportListPolicy {
    fun cleanName(value: String): String = value.trim().takeUnless {
        it.isEmpty() || it.lowercase() in setOf("null", "unknown", "unknown user", "n/a")
    }.orEmpty()
    // Only exact account/profile phone relationships are joined. No fuzzy identity merge.
    fun identity(phone: String, accounts: List<Triple<String, String, String>>,
                 profileNames: List<String>, senderName: String = ""): SupportIdentity {
        val uniqueIds = accounts.map { it.first }.filter { it.isNotBlank() }.distinct()
        val ambiguous = uniqueIds.size > 1 || accounts.size > 1
        val id = if (ambiguous) "" else uniqueIds.singleOrNull().orEmpty()
        val hidden = accounts.any { ChatReadPolicy.role(it.third) == "superadmin" }
        val name = if (ambiguous) "Identity conflict" else
            accounts.firstOrNull()?.second?.let(::cleanName).orEmpty().ifBlank {
                profileNames.map(::cleanName).filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty()
            }.ifBlank { cleanName(senderName) }.ifBlank {
                if (id.isNotBlank()) "User $id" else "User (${phone.takeLast(4)})"
            }
        return SupportIdentity(phone, id, name, hidden, ambiguous)
    }
    fun sorted(rows: List<SupportThread>, filter: SupportReadFilter, order: ChatTimeOrder,
               search: String): List<SupportThread> {
        val q = search.trim()
        val selected = rows.filter { row ->
            !row.identity.hidden && when (filter) {
                SupportReadFilter.ALL -> true
                SupportReadFilter.UNREAD -> row.unread > 0
                SupportReadFilter.READ -> row.unread == 0
            } && (q.isBlank() || row.phone.contains(q, true) || row.identity.userId.contains(q, true) ||
                row.identity.name.contains(q, true))
        }
        return if (order == ChatTimeOrder.LATEST)
            selected.sortedWith(compareByDescending<SupportThread> { it.timestamp }.thenBy { it.phone })
        else selected.sortedWith(compareBy<SupportThread> { it.timestamp }.thenBy { it.phone })
    }
}
