package com.chris.mingalarpar.utils

import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H5: verifies Mingalarpar SessionEventGate persists the active/closed session stamp synchronously
 * via commit() (changed from apply()) so it survives an immediate process kill.
 */
class SessionEventGatePersistTest {

    private class SyncOnlySharedPreferences : SharedPreferences {
        private val committed = LinkedHashMap<String, Any?>()
        var commitCalls = 0
            private set
        var applyCalls = 0
            private set

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(committed)
        override fun getString(key: String?, defValue: String?): String? =
            (committed[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (committed[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int =
            (committed[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long =
            (committed[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            (committed[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (committed[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = committed.containsKey(key)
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
                commitCalls++
                if (clearAll) committed.clear()
                removed.forEach(committed::remove)
                committed.putAll(staged)
                return true
            }

            override fun apply() {
                // Intentionally does NOT flush into `committed`: a regression to apply() must fail the test.
                applyCalls++
            }
        }
    }

    private lateinit var prefs: SyncOnlySharedPreferences
    private var requestedPrefsName: String? = null

    @Before
    fun setUp() {
        prefs = SyncOnlySharedPreferences()
        requestedPrefsName = null
        SessionEventGate.resetForTest { name ->
            requestedPrefsName = name
            prefs
        }
    }

    @After
    fun tearDown() {
        SessionEventGate.resetForTest(null)
    }

    @Test
    fun activateWritesStampSynchronouslyViaCommit() {
        val expectedGen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0202", expectedGen, role = "Driver"))

        val stamp = SessionEventGate.snapshot()
        assertNotNull(stamp)
        assertEquals("callme_session_event_fence_v1", requestedPrefsName)
        assertEquals(1, prefs.commitCalls)
        assertEquals(0, prefs.applyCalls)
        assertTrue(prefs.getBoolean("active", false))
        assertEquals(stamp!!.epoch, prefs.getString("epoch", ""))
        assertEquals("09123456789", prefs.getString("phone", ""))
        assertEquals("0202", prefs.getString("userId", ""))
        assertEquals("Driver", prefs.getString("role", ""))
        assertTrue(prefs.getLong("startedAt", 0L) > 0L)
    }

    @Test
    fun bindAuthenticatedRoleUpdateAndCloseCommitSynchronously() {
        val initialGen = SessionEventGate.generation()
        assertTrue(SessionEventGate.bindAuthenticated("09123456789", "0202", initialGen, role = "Driver"))
        val boundEpoch = SessionEventGate.snapshot()!!.epoch
        assertEquals(1, prefs.commitCalls)
        assertEquals(0, prefs.applyCalls)
        assertEquals("Driver", prefs.getString("role", ""))

        // Re-binding same user with updated role persists synchronously.
        assertTrue(SessionEventGate.bindAuthenticated("09123456789", "0202", boundEpoch, role = "Admin"))
        assertEquals(2, prefs.commitCalls)
        assertEquals(0, prefs.applyCalls)
        assertEquals("Admin", prefs.getString("role", ""))

        SessionEventGate.close()
        assertEquals(3, prefs.commitCalls)
        assertEquals(0, prefs.applyCalls)
        assertFalse(prefs.getBoolean("active", true))
        assertEquals("", prefs.getString("phone", "stale"))
        assertEquals("", prefs.getString("userId", "stale"))
        assertEquals("", prefs.getString("role", "stale"))
        assertEquals(0L, prefs.getLong("startedAt", -1L))
        assertNotEquals(boundEpoch, prefs.getString("epoch", ""))
    }
}
