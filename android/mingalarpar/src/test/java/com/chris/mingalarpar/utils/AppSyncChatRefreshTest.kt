package com.chris.mingalarpar.utils

import android.content.SharedPreferences
import com.chris.mingalarpar.feature.chat.ChatSyncGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * H4: verifies Mingalarpar AppSyncCoordinator preserves chat-refresh intent via ChatSyncGate.Signal
 * across conflated order refreshes and guards publish()/markPendingSync() behind
 * SessionEventGate.isActive().
 */
class AppSyncChatRefreshTest {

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

    private var savedInitialized: Boolean = false

    private fun setLastFullRefreshAt(value: Long) {
        val field = AppSyncCoordinator::class.java.getDeclaredField("lastFullRefreshAt")
        field.isAccessible = true
        (field.get(AppSyncCoordinator) as AtomicLong).set(value)
    }

    private fun getInitialized(): Boolean {
        val field = AppSyncCoordinator::class.java.getDeclaredField("initialized")
        field.isAccessible = true
        return field.getBoolean(AppSyncCoordinator)
    }

    private fun setInitialized(value: Boolean) {
        val field = AppSyncCoordinator::class.java.getDeclaredField("initialized")
        field.isAccessible = true
        field.setBoolean(AppSyncCoordinator, value)
    }

    /**
     * Simulates ChatStreams' per-feed ChatSyncGate consumer observing AppSyncCoordinator.chatRefresh
     * after conflation (only seeing the latest StateFlow snapshot).
     */
    private fun observeFeedReload(
        seenVersion: Long,
        seenFullVersion: Long,
        latest: ChatSyncGate.Signal
    ): Int {
        val gate = ChatSyncGate()
        if (latest.version != seenVersion) {
            gate.request(latest.fullVersion > seenFullVersion)
        }
        return gate.take()
    }

    @Before
    fun setUp() {
        savedInitialized = getInitialized()
        setLastFullRefreshAt(0L)
        val prefs = InMemorySharedPreferences()
        SessionEventGate.resetForTest { prefs }
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0202", gen, role = "Driver"))
    }

    @After
    fun tearDown() {
        setInitialized(savedInitialized)
        setLastFullRefreshAt(0L)
        SessionEventGate.resetForTest(null)
    }

    @Test
    fun chatFcmFullRefreshImmediatelyFollowedByOrderRefreshStillTriggersChatReload() {
        val before = AppSyncCoordinator.chatRefresh.value

        AppSyncCoordinator.requestFullRefresh("FCM_CHAT_MESSAGE_SUPPORT_FOREGROUND", reconnectRealtime = false)
        AppSyncCoordinator.requestOrderRefresh("ord-follow-1", "FCM_ORDER")

        // lastRequest was conflated/overwritten by the order refresh.
        assertEquals("FCM_ORDER", AppSyncCoordinator.lastRequest.value.reason)
        assertFalse(AppSyncCoordinator.lastRequest.value.refreshChat)

        // chatRefresh still carries the chat revision and triggers a delta reload on the gate.
        val after = AppSyncCoordinator.chatRefresh.value
        assertEquals(before.version + 1L, after.version)
        assertEquals(before.fullVersion, after.fullVersion)
        assertEquals(ChatSyncGate.DELTA, observeFeedReload(before.version, before.fullVersion, after))
    }

    @Test
    fun orderLinkedChatFcmImmediatelyFollowedByOrderRefreshStillTriggersChatReload() {
        val before = AppSyncCoordinator.chatRefresh.value

        // FcmService routes order-linked CHAT_MESSAGE via requestOrderRefresh (refreshChat = false).
        AppSyncCoordinator.requestOrderRefresh("ord-chat-1", "FCM_CHAT_MESSAGE")
        AppSyncCoordinator.requestOrderRefresh("ord-next-1", "FCM_ORDER")

        assertEquals("FCM_ORDER", AppSyncCoordinator.lastRequest.value.reason)
        assertFalse(AppSyncCoordinator.lastRequest.value.refreshChat)

        val after = AppSyncCoordinator.chatRefresh.value
        assertEquals(before.version + 1L, after.version)
        assertEquals(before.fullVersion, after.fullVersion)
        assertEquals(ChatSyncGate.DELTA, observeFeedReload(before.version, before.fullVersion, after))
    }

    @Test
    fun manualRefreshFullVersionSurvivesSubsequentDeltaAndOrderRefresh() {
        val before = AppSyncCoordinator.chatRefresh.value

        AppSyncCoordinator.requestFullRefresh("MANUAL_REFRESH", reconnectRealtime = true)
        AppSyncCoordinator.requestOrderRefresh("ord-chat-2", "FCM_CHAT_MESSAGE")
        AppSyncCoordinator.requestOrderRefresh("ord-2", "FCM_ORDER")

        val after = AppSyncCoordinator.chatRefresh.value
        assertEquals(before.version + 2L, after.version)
        assertEquals(before.version + 1L, after.fullVersion)
        assertEquals(ChatSyncGate.FULL, observeFeedReload(before.version, before.fullVersion, after))
    }

    @Test
    fun orderOnlyRefreshDoesNotAdvanceChatRefresh() {
        val beforeChat = AppSyncCoordinator.chatRefresh.value
        val beforeVersion = AppSyncCoordinator.refreshVersion.value

        AppSyncCoordinator.requestOrderRefresh("ord-only-1", "FCM_SYNC_ORDER")

        assertEquals(beforeVersion + 1L, AppSyncCoordinator.refreshVersion.value)
        assertEquals("FCM_SYNC_ORDER", AppSyncCoordinator.lastRequest.value.reason)
        assertEquals(beforeChat.version, AppSyncCoordinator.chatRefresh.value.version)
        assertEquals(beforeChat.fullVersion, AppSyncCoordinator.chatRefresh.value.fullVersion)
        assertEquals(
            ChatSyncGate.NONE,
            observeFeedReload(beforeChat.version, beforeChat.fullVersion, AppSyncCoordinator.chatRefresh.value)
        )
    }

    @Test
    fun publishAndMarkPendingSyncAreGuardedWhenSessionInactive() {
        SessionEventGate.close()
        val beforeChat = AppSyncCoordinator.chatRefresh.value
        val beforeLast = AppSyncCoordinator.lastRequest.value
        val beforeVersion = AppSyncCoordinator.refreshVersion.value

        AppSyncCoordinator.requestOrderRefresh("ord-closed", "FCM_CHAT_MESSAGE")
        AppSyncCoordinator.requestFullRefresh("MANUAL_REFRESH", reconnectRealtime = true)

        assertEquals(beforeChat.version, AppSyncCoordinator.chatRefresh.value.version)
        assertEquals(beforeChat.fullVersion, AppSyncCoordinator.chatRefresh.value.fullVersion)
        assertEquals(beforeLast, AppSyncCoordinator.lastRequest.value)
        assertEquals(beforeVersion, AppSyncCoordinator.refreshVersion.value)

        // Even when initialized == true, markPendingSync must return at the SessionEventGate guard
        // before touching appContext.
        setInitialized(true)
        AppSyncCoordinator.markPendingSync("ord-closed")

        // Re-activating the session allows markPendingSync past the guard (reaches uninitialized appContext).
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0202", gen, role = "Driver"))
        var reachedPrefs = false
        try {
            AppSyncCoordinator.markPendingSync("ord-active")
        } catch (_: UninitializedPropertyAccessException) {
            reachedPrefs = true
        }
        assertTrue("Active session should pass SessionEventGate.isActive() guard in markPendingSync", reachedPrefs)
    }
}
