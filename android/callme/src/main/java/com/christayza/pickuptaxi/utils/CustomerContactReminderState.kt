package com.christayza.pickuptaxi.utils

import android.content.Context

object CustomerContactReminderState {
    private const val PREFS = "callmetaxi_customer_contact_reminder_v1"
    private const val ACCEPT_PREFIX = "accepted_at:"
    private const val CONTACT_PREFIX = "contacted:"
    private const val REMINDED_PREFIX = "reminded:"
    const val REMINDER_MS = 60_000L

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun firstAcceptedAt(context: Context, orderId: String, now: Long = System.currentTimeMillis()): Long {
        if (orderId.isBlank()) return now
        val key = ACCEPT_PREFIX + orderId
        val p = prefs(context)
        val existing = p.getLong(key, 0L)
        if (existing > 0L) return existing
        p.edit().putLong(key, now).apply()
        return now
    }

    fun markContacted(context: Context, orderId: String) {
        if (orderId.isBlank()) return
        prefs(context).edit().putBoolean(CONTACT_PREFIX + orderId, true).apply()
    }

    fun wasContacted(context: Context, orderId: String): Boolean =
        orderId.isNotBlank() && prefs(context).getBoolean(CONTACT_PREFIX + orderId, false)

    fun markReminded(context: Context, orderId: String) {
        if (orderId.isBlank()) return
        prefs(context).edit().putBoolean(REMINDED_PREFIX + orderId, true).apply()
    }

    fun wasReminded(context: Context, orderId: String): Boolean =
        orderId.isNotBlank() && prefs(context).getBoolean(REMINDED_PREFIX + orderId, false)

    fun remainingMs(context: Context, orderId: String, now: Long = System.currentTimeMillis()): Long =
        (REMINDER_MS - (now - firstAcceptedAt(context, orderId, now))).coerceAtLeast(0L)

    fun clear(context: Context, orderId: String) {
        if (orderId.isBlank()) return
        prefs(context).edit()
            .remove(ACCEPT_PREFIX + orderId)
            .remove(CONTACT_PREFIX + orderId)
            .remove(REMINDED_PREFIX + orderId)
            .apply()
    }
}
