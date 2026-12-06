package com.christayza.pickuptaxi.core.backend

import android.content.SharedPreferences
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.taxi.core.session.SessionReconnectPolicy
import io.appwrite.models.Execution
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H1c: verifies Call Me offline/reconnecting flow —
 * (1) open offline -> network returns -> gate active with no route change,
 * (2) non-blocking reconnecting banner shown on transient failure and hidden on recovery/hard-reject,
 * (3) hard reject transitions to LOGIN and preserves the rejection reason banner across forced logout.
 */
class CallMeOfflineReconnectH1cTest {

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

    private lateinit var prefsByName: MutableMap<String, InMemorySharedPreferences>
    private fun prefs(name: String): InMemorySharedPreferences =
        prefsByName.getOrPut(name) { InMemorySharedPreferences() }

    private fun fakeExecution(status: Long, body: JSONObject): Execution = Execution(
        id = "exec-h1c",
        createdAt = "",
        updatedAt = "",
        permissions = emptyList(),
        functionId = V39BusinessApi.FUNCTION_ID,
        trigger = "http",
        status = "completed",
        requestPath = "/",
        requestMethod = "POST",
        requestHeaders = emptyList(),
        responseStatusCode = status,
        responseBody = body.toString(),
        responseHeaders = emptyList(),
        logs = "",
        errors = "",
        duration = 0.01
    )

    private fun issueSessionOk(userId: String = "0856", role: String = "Driver"): JSONObject =
        JSONObject()
            .put("ok", true)
            .put(
                "result",
                JSONObject()
                    .put("sessionToken", "srv-token-h1c")
                    .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                    .put(
                        "account",
                        JSONObject()
                            .put("accountDocumentId", "doc-drv-1")
                            .put("userId", userId)
                            .put("role", role)
                            .put("name", "Ko Kyaw")
                    )
            )

    private fun seedLoggedInDriver(appPrefs: InMemorySharedPreferences) {
        appPrefs.edit()
            .putString("LOGGED_IN_PHONE", "09123456789")
            .putString("USER_ROLE", "Driver")
            .putString("DEVICE_ID", "dev-h1c-1")
            .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-h1c-1")
            .commit()
    }

    private fun installAuthHooks(appPrefs: InMemorySharedPreferences) {
        AuthViewModel.testHooksForTest = AuthViewModel.TestHooks(
            prefs = { appPrefs },
            deviceId = { "dev-h1c-1" },
            loadStaffAccount = { session, phone ->
                UserAccount(
                    objectId = session.accountDocumentId,
                    phone = phone,
                    passcode = "",
                    role = session.role,
                    firstLogin = false,
                    userId = session.userId,
                    balance = 25_000,
                    cashWallet = 5_000,
                    driverName = session.name
                )
            },
            loadDriverProfile = { account -> DriverProfile(phone = account.phone, name = account.driverName) }
        )
    }

    @Before
    fun setUp() {
        prefsByName = linkedMapOf()
        SessionEventGate.resetForTest { name -> prefs(name) }
        V39BackendSession.clear()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        DeviceIdentityStore.prefsOverrideForTest = { name -> prefs(name) }
        SecureLoginStore.resetForTest(
            prefsOverride = { name -> prefs(name) },
            clockNowMs = { 1_700_000_000_000L }
        )
        BackendSessionRestorer.resetForTest()
        AuthViewModel.testHooksForTest = null
    }

    @After
    fun tearDown() {
        AuthViewModel.testHooksForTest = null
        BackendSessionRestorer.resetForTest()
        SecureLoginStore.resetForTest(null, null)
        DeviceIdentityStore.prefsOverrideForTest = null
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        V39BackendSession.clear()
        SessionEventGate.resetForTest(null)
    }

    @Test
    fun openOfflineThenNetworkReturnsActivatesGateWithoutRouteChange() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS)
        seedLoggedInDriver(appPrefs)
        installAuthHooks(appPrefs)
        val vm = AuthViewModel()

        // Step 1: cold start offline — restore fails transiently, stays on DRIVER_DASHBOARD with banner.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ -> throw IOException("offline") }
        assertNull(vm.restoreUser("09123456789", "dev-h1c-1"))
        assertFalse(SessionEventGate.isActive())
        assertNull(vm.signInRequired.value)
        assertTrue(vm.reconnectingBanner.value)
        assertTrue(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = SessionEventGate.isActive(),
                hasSignInRequired = vm.signInRequired.value != null,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )

        // Confirm gated refreshVersion stays frozen while gate is closed (the section 31 bug).
        val refreshBefore = AppSyncCoordinator.refreshVersion.value
        AppSyncCoordinator.requestFullRefresh("NETWORK_AVAILABLE", reconnectRealtime = true)
        assertEquals(refreshBefore, AppSyncCoordinator.refreshVersion.value)

        // Step 2: start foreground reconnect loop (staying on DRIVER_DASHBOARD — no route change).
        val reconnectJob = async {
            SessionReconnectPolicy.runForegroundReconnectLoop(
                networkAvailableVersion = AppSyncCoordinator.networkAvailableVersion,
                isSessionGateActive = { SessionEventGate.isActive() },
                hasSignInRequired = { vm.signInRequired.value != null },
                onAttemptRestore = {
                    vm.restoreUser("09123456789", "dev-h1c-1")
                    SessionEventGate.isActive()
                },
                backoffStepsMs = longArrayOf(60_000L) // Long backoff proves network signal wakes it.
            )
        }

        delay(40L)
        assertFalse(SessionEventGate.isActive())

        // Step 3: network comes back while staying on DRIVER_DASHBOARD.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            fakeExecution(200L, issueSessionOk(userId = "0856", role = "Driver"))
        }
        val beforeMs = System.currentTimeMillis()
        AppSyncCoordinator.notifyNetworkAvailableForTest()
        reconnectJob.await()
        val elapsedMs = System.currentTimeMillis() - beforeMs

        assertTrue("Expected fast network-triggered restore, took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertTrue(SessionEventGate.isActive())
        assertEquals("0856", SessionEventGate.snapshot()!!.userId)
        assertEquals("Driver", SessionEventGate.snapshot()!!.role)
        assertNull(vm.signInRequired.value)
        assertFalse(vm.reconnectingBanner.value)
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = SessionEventGate.isActive(),
                hasSignInRequired = vm.signInRequired.value != null,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
    }

    @Test
    fun bannerShownOnTransient5xxAndHiddenOnAuthRoutesAndRecovery() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS)
        seedLoggedInDriver(appPrefs)
        installAuthHooks(appPrefs)
        val vm = AuthViewModel()

        // Initially hidden before any failure.
        assertFalse(vm.reconnectingBanner.value)
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )

        // Transient 503 shows banner on home routes (including CUSTOMER_HOME) but never on LOGIN.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            fakeExecution(503L, JSONObject().put("ok", false).put("code", "BACKEND_ERROR").put("message", "503"))
        }
        assertNull(vm.restoreUser("09123456789", "dev-h1c-1"))
        assertTrue(vm.reconnectingBanner.value)
        assertTrue(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "DRIVER_DASHBOARD"
            )
        )
        assertTrue(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "CUSTOMER_HOME"
            )
        )
        assertFalse(
            SessionReconnectPolicy.shouldShowReconnectingBanner(
                hasSavedLogin = true,
                sessionGateActive = false,
                hasSignInRequired = false,
                transientRestoreFailure = vm.reconnectingBanner.value,
                currentRoute = "LOGIN"
            )
        )

        // Server recovers -> banner hides.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            fakeExecution(200L, issueSessionOk(userId = "0856", role = "Driver"))
        }
        assertNotNull(vm.restoreUser("09123456789", "dev-h1c-1"))
        assertFalse(vm.reconnectingBanner.value)
        assertTrue(SessionEventGate.isActive())
    }

    @Test
    fun hardRejectHidesReconnectingBannerAndPreservesLoginReasonAcrossForcedLogout() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS)
        seedLoggedInDriver(appPrefs)
        installAuthHooks(appPrefs)
        val vm = AuthViewModel()

        // First fail offline so reconnecting banner is visible.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ -> throw IOException("offline") }
        assertNull(vm.restoreUser("09123456789", "dev-h1c-1"))
        assertTrue(vm.reconnectingBanner.value)

        // Network returns and server hard-rejects with AUTH_FAILED.
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            fakeExecution(401L, JSONObject().put("ok", false).put("code", "AUTH_FAILED").put("message", "Invalid proof"))
        }
        assertNull(vm.restoreUser("09123456789", "dev-h1c-1"))
        val reason = vm.signInRequired.value
        assertNotNull(reason)
        assertFalse("Reconnecting banner must hide on hard reject", vm.reconnectingBanner.value)

        // AppNavigatorEffects stores reason before forced logout so LOGIN displays it.
        vm.setLoginBannerReason(reason)
        vm.consumeSignInRequired()
        var loggedOut = false
        vm.logoutUser(preserveLoginBannerReason = true) { loggedOut = true }
        assertTrue(loggedOut)
        assertEquals(reason, vm.loginBannerReason.value)

        // Voluntary logout clears any banner reason.
        vm.logoutUser(preserveLoginBannerReason = false) {}
        assertNull(vm.loginBannerReason.value)
    }
}
