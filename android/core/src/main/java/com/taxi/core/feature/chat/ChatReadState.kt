package com.taxi.core.feature.chat

import android.content.Context
import android.content.SharedPreferences
import com.taxi.core.brand.Brand
import com.taxi.core.models.ChatMessage
import com.taxi.core.session.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/** Exact message receipts persist separately from auth preferences. Logout never deletes these.
 * Personal/group read state is device-local and account-scoped; Support is additionally server-shared.
 * Server-backed reads require exact acknowledged document IDs; legacy visibility is never a server receipt.
 * No clock-now cursor is written, so delayed messages and same-millisecond messages stay unread.
 */
object ChatReadState {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private val hexChars = "0123456789abcdef".toCharArray()
    private val keyCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal fun persistEditor(editor: SharedPreferences.Editor, errorMessage: String) {
        check(editor.commit()) { errorMessage }
    }

    private fun SharedPreferences.Editor.persist(errorMessage: String) =
        persistEditor(this, errorMessage)

    private fun key(value: String): String = keyCache.getOrPut(value) {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        String(out)
    }
    private fun store(phone: String): SharedPreferences? {
        val ctx = Session.appContext() ?: return null
        if (phone.isBlank()) return null
        return ctx.getSharedPreferences("CallMeChatReadV1_${key(phone)}", Context.MODE_PRIVATE)
    }
    // Old read_ sets came from whole-conversation visibility, sometimes before a failed backend write.
    // Preserve them on disk, but only successful server acknowledgements may populate ack_.
    private fun receiptKey(category: String, channel: String): String {
        val prefix = if (category in setOf("support_chats", "private_messages")) "ack" else "read"
        return "${prefix}_${key("$category\n$channel")}"
    }
    private fun teamKey(channel: String) = "team_doc_v2_${key(channel)}"
    private fun ids(message: ChatMessage): Set<String> = ChatTimelinePolicy.receiptIds(message)

    @Synchronized fun migrateLegacy(phone: String) {
        if (Session.snapshot()?.phone != phone) return
        val prefs = store(phone) ?: return
        if (prefs.getBoolean("legacy_imported", false)) return
        val ctx = Session.appContext() ?: return
        val legacy = ctx.getSharedPreferences(Brand.config.prefsFile, Context.MODE_PRIVATE)
        // Import only when the old auth store identifies this exact account.
        if (legacy.getString("LOGGED_IN_PHONE", "").orEmpty().trim() != phone) return
        val editor = prefs.edit()
        legacy.all.forEach { (k, v) ->
            if (k.startsWith("LAST_SEEN_") && v is Long && v > 0) editor.putLong("legacy_$k", v)
        }
        editor.putBoolean("legacy_imported", true).persist("Chat read history could not be saved")
    }
    @Synchronized fun isRead(phone: String, category: String, channel: String,
                             message: ChatMessage, staff: Boolean): Boolean {
        if (category in setOf("support_chats", "private_messages") && message.isRead) return true
        val prefs = store(phone) ?: return false
        val local = prefs.getStringSet(receiptKey(category, channel), emptySet()).orEmpty()
        if (ids(message).any { it in local }) return true
        if (category == "support_chats") {
            if (ids(message).any { it in prefs.getStringSet(teamKey(channel), emptySet()).orEmpty() }) return true
        }
        if (category in setOf("support_chats", "private_messages")) return false
        val legacy = prefs.getLong("legacy_${ChatReadPolicy.legacyKey(category, channel, staff)}", 0L)
        return legacy > 0L && message.timestamp > 0L && message.timestamp <= legacy
    }
    /** One preference snapshot per conversation, not one copy of each receipt set per message. */
    @Synchronized fun countSupportUnread(phone: String, channel: String, messages: List<ChatMessage>): Int {
        val prefs = store(phone)
        val local = prefs?.getStringSet(receiptKey("support_chats", channel), emptySet()).orEmpty()
        val team = prefs?.getStringSet(teamKey(channel), emptySet()).orEmpty()
        return messages.count { message ->
            !message.type.trim().equals("chat_bell", ignoreCase = true) &&
                ChatReadPolicy.isCustomerSupport(message) && !message.isRead &&
                ids(message).none { it in local || it in team }
        }
    }
    @Synchronized fun markVisible(phone: String, category: String, channel: String, messages: List<ChatMessage>) {
        if (category in setOf("support_chats", "private_messages")) return
        if (Session.snapshot()?.phone != phone) return
        val prefs = store(phone) ?: return
        val name = receiptKey(category, channel)
        val before = prefs.getStringSet(name, emptySet()).orEmpty()
        val next = before + messages.flatMap { ids(it) }
        if (next != before) {
            prefs.edit().putStringSet(name, next).persist("Chat read history could not be saved")
            revision.value++
        }
    }
    /** Server-backed conversations become locally read only after a successful exact-ID acknowledgement. */
    @Synchronized fun markAcknowledged(phone: String, category: String, channel: String, submitted: Set<String>) {
        if (Session.snapshot()?.phone != phone || submitted.isEmpty()) return
        val prefs = store(phone) ?: return
        val name = receiptKey(category, channel)
        val before = prefs.getStringSet(name, emptySet()).orEmpty()
        val next = before + submitted.filter { it.isNotBlank() }
        if (next != before) {
            prefs.edit().putStringSet(name, next).persist("Chat acknowledgement could not be saved")
            revision.value++
        }
    }
    @Synchronized fun observeShared(phone: String, channel: String, messages: List<ChatMessage>) {
        if (Session.snapshot()?.phone != phone) return
        val prefs = store(phone) ?: return
        val name = teamKey(channel)
        val before = prefs.getStringSet(name, emptySet()).orEmpty()
        val next = before + messages.filter { it.isRead }.flatMap { ids(it) }
        if (next != before) {
            prefs.edit().putStringSet(name, next).persist("Shared read cache could not be saved")
            revision.value++
        }
    }
    @Synchronized fun enqueueSupport(phone: String, channel: String, messages: List<ChatMessage>) {
        val prefs = store(phone) ?: return
        if (Session.snapshot()?.phone != phone) return
        val name = "pending_v2_$channel"
        val next = prefs.getStringSet(name, emptySet()).orEmpty() +
            messages.filter { !it.isRead && !isRead(phone, "support_chats", channel, it, false) }.map { it.documentId }.filter { it.isNotBlank() }
        if (next.isNotEmpty()) prefs.edit().putStringSet(name, next).persist("Read sync could not be queued")
    }
    @Synchronized fun pending(phone: String): Map<String, Set<String>> = store(phone)?.all.orEmpty()
        .filterKeys { it.startsWith("pending_v2_") }.mapKeys { it.key.removePrefix("pending_v2_") }
        .mapValues { (_, v) -> (v as? Set<*>)?.filterIsInstance<String>()?.toSet().orEmpty() }
    @Synchronized fun acknowledged(phone: String, channel: String, submitted: Set<String>) {
        val prefs = store(phone) ?: return
        if (Session.snapshot()?.phone != phone) return
        val name = "pending_v2_$channel"
        val remaining = prefs.getStringSet(name, emptySet()).orEmpty() - submitted
        prefs.edit().putStringSet(name, remaining).persist("Read sync result could not be saved")
        revision.value++
    }
}
