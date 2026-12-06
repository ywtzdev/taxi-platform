package com.chris.mingalarpar.feature.ticker

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.chris.mingalarpar.navigation.AppResumeStatePolicy
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.SessionEventGate
import com.taxi.core.backend.V39BackendException
import com.taxi.core.feature.ticker.TickerBannerAdminSaveHelper
import com.taxi.core.feature.ticker.TickerBannerPolicy
import com.taxi.core.feature.ticker.TickerBannerState
import com.taxi.core.feature.ticker.TickerSaveOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class MingalarparTickerBannerF1Test {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = synchronized(data) { LinkedHashMap(data) }
        override fun getString(key: String?, defValue: String?): String? = synchronized(data) { data[key] as? String ?: defValue }
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = synchronized(data) { data[key] as? Int ?: defValue }
        override fun getLong(key: String?, defValue: Long): Long = synchronized(data) { data[key] as? Long ?: defValue }
        override fun getFloat(key: String?, defValue: Float): Float = synchronized(data) { data[key] as? Float ?: defValue }
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = synchronized(data) { data[key] as? Boolean ?: defValue }
        override fun contains(key: String?): Boolean = synchronized(data) { data.containsKey(key) }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() = synchronized(data) {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
    }

    private lateinit var mockContext: Context
    private lateinit var cachePrefs: InMemorySharedPreferences

    @Before
    fun setUp() {
        TickerBannerRepository.resetForTest()
        SessionEventGate.close()
        AppSyncCoordinator.setForeground(false)
        cachePrefs = InMemorySharedPreferences()
        mockContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = cachePrefs
        }
    }

    @After
    fun tearDown() {
        AppSyncCoordinator.setForeground(false)
        TickerBannerRepository.resetForTest()
        SessionEventGate.close()
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10)
        }
        assertTrue("Condition timed out", predicate())
    }

    @Test
    fun signedOutWelcomeAndLoginRoutesShowTickerWithoutSessionGate() = runBlocking {
        // SessionEventGate is CLOSED (signed-out user on WELCOME / LOGIN)
        assertFalse(SessionEventGate.isActive())
        assertEquals(
            "WELCOME",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "",
                savedRole = "",
                lastScreen = "",
                onboardingComplete = false
            )
        )
        assertEquals(
            "LOGIN",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = "",
                savedRole = "",
                lastScreen = "",
                onboardingComplete = true
            )
        )

        TickerBannerRepository.prefsOverrideForTest = cachePrefs
        TickerBannerRepository.fetchOverrideForTest = {
            TickerBannerState(
                enabled = true,
                text = "ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်",
                version = 3L,
                updatedBy = "0000",
                updatedAt = "2026-12-03T12:00:00.000Z"
            )
        }

        TickerBannerRepository.start(mockContext)
        waitUntil { TickerBannerRepository.state.value.version == 3L }
        waitUntil { cachePrefs.getString(TickerBannerPolicy.CACHE_PREFS_KEY, null) != null }

        assertTrue(TickerBannerPolicy.isVisible(TickerBannerRepository.state.value))
        assertEquals("ဒီနေ့ည Update လုပ်ရန်ရှိပါသည်", TickerBannerRepository.state.value.text)
        val cachedJson = cachePrefs.getString(TickerBannerPolicy.CACHE_PREFS_KEY, null)
        assertNotNull(cachedJson)
        assertEquals(3L, TickerBannerPolicy.fromCacheJson(cachedJson)?.version)
    }

    @Test
    fun cacheRestoreVersionOrderingAndForegroundPollingStopInBackground() = runBlocking {
        cachePrefs.edit()
            .putString(
                TickerBannerPolicy.CACHE_PREFS_KEY,
                TickerBannerPolicy.toCacheJson(
                    TickerBannerState(enabled = true, text = "Cached v5", version = 5L)
                )
            )
            .commit()

        val fetches = AtomicInteger(0)
        TickerBannerRepository.prefsOverrideForTest = cachePrefs
        TickerBannerRepository.pollIntervalMsForTest = 40L
        TickerBannerRepository.fetchOverrideForTest = {
            val n = fetches.incrementAndGet()
            if (n == 1) {
                TickerBannerState(enabled = false, text = "Stale v2", version = 2L)
            } else {
                TickerBannerState(enabled = true, text = "Live v${5 + n}", version = (5 + n).toLong())
            }
        }

        TickerBannerRepository.start(mockContext)
        assertEquals("Cached v5", TickerBannerRepository.state.value.text)
        assertEquals(5L, TickerBannerRepository.state.value.version)

        waitUntil { fetches.get() >= 1 }
        // Stale v2 rejected
        assertEquals(5L, TickerBannerRepository.state.value.version)
        assertEquals("Cached v5", TickerBannerRepository.state.value.text)
        assertFalse(TickerBannerRepository.isPollingActiveForTest())

        // Stale realtime v4 rejected
        assertFalse(TickerBannerRepository.onRealtimeEventForTest(mapOf("\$id" to "global", "enabled" to false, "text" to "v4", "version" to 4)))
        assertEquals(5L, TickerBannerRepository.state.value.version)

        // Un-gated networkAvailableVersion triggers refresh while signed out
        AppSyncCoordinator.notifyNetworkAvailableForTest()
        waitUntil { fetches.get() >= 2 && TickerBannerRepository.state.value.version >= 7L }
        assertTrue(TickerBannerRepository.state.value.version >= 7L)

        // Foreground starts polling; background stops polling
        AppSyncCoordinator.setForeground(true)
        waitUntil { TickerBannerRepository.isPollingActiveForTest() }
        val duringFg = fetches.get()
        waitUntil { fetches.get() >= duringFg + 2 }

        AppSyncCoordinator.setForeground(false)
        waitUntil { !TickerBannerRepository.isPollingActiveForTest() }
    }

    @Test
    fun adminSettingsRouteAllowedOnlyForAdminAndSuperAdmin() {
        val now = 1_700_000_000_000L
        val savedAt = now - 5_000L
        assertEquals(
            "TICKER_BANNER_SETTINGS",
            AppResumeStatePolicy.selectRestoreSubRoute("TICKER_BANNER_SETTINGS", savedAt, now, "ADMIN_HUB", "Admin")
        )
        assertEquals(
            "TICKER_BANNER_SETTINGS",
            AppResumeStatePolicy.selectRestoreSubRoute("TICKER_BANNER_SETTINGS", savedAt, now, "ADMIN_HUB", "SuperAdmin")
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute("TICKER_BANNER_SETTINGS", savedAt, now, "MONITOR_HUB", "Monitor")
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute("TICKER_BANNER_SETTINGS", savedAt, now, "DRIVER_DASHBOARD", "Driver")
        )
        assertNull(
            AppResumeStatePolicy.selectRestoreSubRoute("TICKER_BANNER_SETTINGS", savedAt, now, "CUSTOMER_HOME", "Customer")
        )
    }

    @Test
    fun adminSave409ConflictReloadsLatestAndShowsExactMessage() = runBlocking {
        val latest = TickerBannerState(
            enabled = true,
            text = "Updated by SuperAdmin",
            version = 11L,
            updatedBy = "0001",
            updatedAt = "2026-12-03T13:15:00.000Z"
        )
        TickerBannerRepository.prefsOverrideForTest = cachePrefs
        TickerBannerRepository.fetchOverrideForTest = { latest }
        TickerBannerRepository.saveOverrideForTest = { _, _, _ ->
            throw V39BackendException("conflict", TickerBannerPolicy.ERROR_VERSION_CONFLICT)
        }
        TickerBannerRepository.start(mockContext)

        val outcome = TickerBannerAdminSaveHelper.saveWithConflictReload(
            enabled = true,
            rawText = "Stale Admin text",
            expectedVersion = 10L,
            saveRemote = { en, txt, ver -> TickerBannerRepository.save(en, txt, ver) },
            reloadRemote = { TickerBannerRepository.refreshFromServerOrThrow() }
        )

        assertTrue(outcome is TickerSaveOutcome.ConflictReloaded)
        val conflict = outcome as TickerSaveOutcome.ConflictReloaded
        assertEquals("တခြား Admin က ပြင်ထားပါသည်၊ ပြန်စစ်ပါ", conflict.statusMessage)
        assertEquals(latest, conflict.latestState)
        assertEquals(11L, TickerBannerRepository.state.value.version)
    }
}
