package com.christayza.pickuptaxi.utils

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H2 + H1b: verifies strict push recipient binding and closed-by-default session semantics
 * in Call Me SessionEventGate — both recipientPhone and recipientUserId must be present
 * and equal to the server-authenticated active session (no legacy adoption path).
 */
class SessionEventGatePushBindingTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removed = LinkedHashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) staged[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) staged[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) staged[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) staged[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) staged[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (clearAll) data.clear()
                removed.forEach(data::remove)
                data.putAll(staged)
                return true
            }
            override fun apply() { commit() }
        }
    }

    @Before
    fun setUp() {
        val prefs = InMemorySharedPreferences()
        SessionEventGate.resetForTest { prefs }
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.bindAuthenticated("09123456789", "0101", gen, "Driver"))
    }

    @After
    fun tearDown() {
        SessionEventGate.resetForTest(null)
    }

    @Test
    fun rejectsPayloadWithoutRecipientFields() {
        val startedAt = SessionEventGate.snapshot()!!.startedAt
        assertFalse(SessionEventGate.acceptsPush(emptyMap(), startedAt))
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("action" to "NEW_ORDER", "orderId" to "ord-1"),
                startedAt
            )
        )
    }

    @Test
    fun rejectsPayloadWithOnlyOneRecipientField() {
        val startedAt = SessionEventGate.snapshot()!!.startedAt
        // Only recipientPhone
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("action" to "NEW_ORDER", "recipientPhone" to "09123456789"),
                startedAt
            )
        )
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("action" to "NEW_ORDER", "recipientPhone" to "09123456789", "recipientUserId" to "   "),
                startedAt
            )
        )
        // Only recipientUserId
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("action" to "NEW_ORDER", "recipientUserId" to "0101"),
                startedAt
            )
        )
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("action" to "NEW_ORDER", "recipientPhone" to "", "recipientUserId" to "0101"),
                startedAt
            )
        )
    }

    @Test
    fun rejectsPayloadForAnotherAccount() {
        val startedAt = SessionEventGate.snapshot()!!.startedAt
        // Wrong phone, right userId
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("recipientPhone" to "09999999999", "recipientUserId" to "0101"),
                startedAt
            )
        )
        // Right phone, wrong userId
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("recipientPhone" to "09123456789", "recipientUserId" to "0999"),
                startedAt
            )
        )
        // Both wrong
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("recipientPhone" to "09999999999", "recipientUserId" to "0999"),
                startedAt
            )
        )
    }

    @Test
    fun acceptsPayloadWithOwnRecipientFields() {
        val startedAt = SessionEventGate.snapshot()!!.startedAt
        val ownPayload = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0101"
        )
        assertTrue(SessionEventGate.acceptsPush(ownPayload, startedAt))
        assertTrue(SessionEventGate.acceptsPush(ownPayload, startedAt + 1_000L))
        assertTrue(SessionEventGate.acceptsPush(ownPayload, 0L))
    }

    @Test
    fun rejectsPayloadWhenSessionInactive() {
        val startedAt = SessionEventGate.snapshot()!!.startedAt
        val ownPayload = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0101"
        )
        SessionEventGate.close()
        assertFalse(SessionEventGate.acceptsPush(ownPayload, startedAt))
        assertFalse(SessionEventGate.acceptsPush(ownPayload, 0L))
    }

    @Test
    fun rejectsPreviousAccountPushAfterAccountSwitch() {
        val accountAPayload = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0101"
        )
        SessionEventGate.close()
        val genB = SessionEventGate.generation()
        assertTrue(SessionEventGate.bindAuthenticated("09777777777", "0202", genB, "Driver"))
        val startedAtB = SessionEventGate.snapshot()!!.startedAt
        val accountBPayload = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09777777777",
            "recipientUserId" to "0202"
        )

        assertFalse(SessionEventGate.acceptsPush(accountAPayload, startedAtB))
        assertTrue(SessionEventGate.acceptsPush(accountBPayload, startedAtB))
    }

    @Test
    fun bindAuthenticatedRejectsBlankUserIdAndNoLegacyAdoptionOccurs() {
        val prefs = InMemorySharedPreferences()
        SessionEventGate.resetForTest { prefs }
        val gen = SessionEventGate.generation()

        assertFalse(SessionEventGate.bindAuthenticated("09123456789", "", gen, "Driver"))
        assertFalse(SessionEventGate.isActive())
        assertNull(SessionEventGate.snapshot())

        // Even if activate() is called directly with blank userId, strict acceptsPush must reject (no adoption).
        assertTrue(SessionEventGate.activate("09123456789", "", gen, "Driver"))
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("recipientPhone" to "09123456789", "recipientUserId" to "0555"),
                0L
            )
        )
        assertEquals("", SessionEventGate.snapshot()!!.userId)
    }

    @Test
    fun startsClosedByDefaultBeforeServerAuthentication() {
        val fencePrefs = InMemorySharedPreferences().apply {
            edit()
                .putString("epoch", "stale-epoch")
                .putBoolean("active", true)
                .putString("phone", "09123456789")
                .putString("userId", "0101")
                .commit()
        }
        SessionEventGate.resetForTest { fencePrefs }

        assertFalse(SessionEventGate.isActive())
        assertNull(SessionEventGate.snapshot())
        assertFalse(
            SessionEventGate.acceptsPush(
                mapOf("recipientPhone" to "09123456789", "recipientUserId" to "0101"),
                0L
            )
        )
    }
}
