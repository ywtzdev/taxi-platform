package com.christayza.pickuptaxi.core.backend

import android.content.SharedPreferences
import com.christayza.pickuptaxi.navigation.AppResumeStatePolicy
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import io.appwrite.models.Execution
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * H1b: verifies Call Me device-id & proof migration (non-destructive), server-owned session
 * restore for all roles, hard-vs-transient error handling, and killed-state background push restore.
 */
class CallMeAuthMigrationAndRestoreTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        var commitCount = 0
            private set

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
                commitCount++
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
        id = "exec-1",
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

    private fun issueSessionSuccessBody(
        token: String = "srv-token-1",
        accountDocumentId: String = "doc-driver-1",
        userId: String = "0856",
        role: String = "Driver",
        name: String = "Ko Kyaw"
    ): JSONObject = JSONObject()
        .put("ok", true)
        .put(
            "result",
            JSONObject()
                .put("sessionToken", token)
                .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                .put(
                    "account",
                    JSONObject()
                        .put("accountDocumentId", accountDocumentId)
                        .put("userId", userId)
                        .put("role", role)
                        .put("name", name)
                )
        )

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
    fun deviceIdMigrationKeepsExactDriverValueAndSurvivesAppPrefsClear() {
        val identityPrefs = prefs(DeviceIdentityStore.IDENTITY_PREFS)
        val legacyPrefs = prefs(DeviceIdentityStore.LEGACY_PREFS).apply {
            edit()
                .putString("USER_ROLE", "Driver")
                .putString("DEVICE_ID", "legacy-driver-dev-001")
                .commit()
        }

        val resolved = DeviceIdentityStore.getOrCreateForTest(identityPrefs, legacyPrefs) {
            fail("Must never generate a new device ID when legacy DEVICE_ID exists")
            "unexpected-uuid"
        }

        assertEquals("legacy-driver-dev-001", resolved)
        assertEquals("legacy-driver-dev-001", identityPrefs.getString("DEVICE_ID", ""))
        assertEquals("legacy-driver-dev-001", legacyPrefs.getString("DEVICE_ID", ""))
        assertEquals("legacy-driver-dev-001", legacyPrefs.getString("CALLME_CUSTOMER_DEVICE_ID", ""))

        // Logout clears CallMeTaxiPrefs; dedicated store must still preserve the exact same device ID.
        legacyPrefs.edit().clear().commit()
        val afterClear = DeviceIdentityStore.getOrCreateForTest(identityPrefs, legacyPrefs) {
            fail("Must never regenerate after CallMeTaxiPrefs.clear()")
            "unexpected-uuid"
        }
        assertEquals("legacy-driver-dev-001", afterClear)
    }

    @Test
    fun deviceIdMigrationKeepsExactCustomerValueAndFallsBackToDeviceId() {
        // Case A: customer has CALLME_CUSTOMER_DEVICE_ID (even if DEVICE_ID holds a stale different value).
        val idA = InMemorySharedPreferences()
        val legacyA = InMemorySharedPreferences().apply {
            edit()
                .putBoolean("CALLME_CUSTOMER_MODE", true)
                .putString("USER_ROLE", "Customer")
                .putString("CALLME_CUSTOMER_DEVICE_ID", "legacy-cust-dev-002")
                .putString("DEVICE_ID", "older-unrelated-dev")
                .commit()
        }
        val resolvedA = DeviceIdentityStore.getOrCreateForTest(idA, legacyA) {
            fail("Must not generate when CALLME_CUSTOMER_DEVICE_ID exists")
            "unexpected"
        }
        assertEquals("legacy-cust-dev-002", resolvedA)
        assertEquals("legacy-cust-dev-002", idA.getString("DEVICE_ID", ""))

        // Case B: customer has only DEVICE_ID (no CALLME_CUSTOMER_DEVICE_ID).
        val idB = InMemorySharedPreferences()
        val legacyB = InMemorySharedPreferences().apply {
            edit()
                .putBoolean("CALLME_CUSTOMER_MODE", true)
                .putString("DEVICE_ID", "legacy-shared-dev-003")
                .commit()
        }
        val resolvedB = DeviceIdentityStore.getOrCreateForTest(idB, legacyB) {
            fail("Must not generate when DEVICE_ID exists")
            "unexpected"
        }
        assertEquals("legacy-shared-dev-003", resolvedB)
        assertEquals("legacy-shared-dev-003", idB.getString("DEVICE_ID", ""))

        // Case C: brand-new install with no legacy keys generates once and reuses.
        val idC = InMemorySharedPreferences()
        val legacyC = InMemorySharedPreferences()
        var generated = 0
        val first = DeviceIdentityStore.getOrCreateForTest(idC, legacyC) {
            generated++
            "fresh-dev-004"
        }
        val second = DeviceIdentityStore.getOrCreateForTest(idC, legacyC) {
            generated++
            "should-not-happen"
        }
        assertEquals("fresh-dev-004", first)
        assertEquals("fresh-dev-004", second)
        assertEquals(1, generated)
    }

    @Test
    fun staffProofMigrationCopiesAndPreservesOldPlaintextKey() {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09123456789")
                .putString("USER_ROLE", "Driver")
                .putString("CALLME_STAFF_PASSCODE_PROOF", "staff-proof-abc")
                .commit()
        }

        val migrated = SecureLoginStore.read("09123456789")
        assertNotNull(migrated)
        assertEquals("09123456789", migrated!!.phone)
        assertEquals("staff-proof-abc", migrated.proof)

        // Copied to dedicated store.
        val proofPrefs = prefs(SecureLoginStore.PROOF_STORE_PREFS)
        assertEquals("09123456789", proofPrefs.getString("phone", ""))
        assertEquals("staff-proof-abc", proofPrefs.getString("proof", ""))

        // Hard Rule (2): old plaintext key MUST remain untouched for rollback safety.
        assertEquals("staff-proof-abc", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))

        // Saving after restore/login also keeps old plaintext key untouched.
        SecureLoginStore.save("09123456789", "staff-proof-abc", 1_700_000_000_000L)
        assertEquals("staff-proof-abc", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))

        // Explicit clear (logout / hard reject) removes all proof copies.
        SecureLoginStore.clear()
        assertNull(SecureLoginStore.read("09123456789"))
        assertEquals("", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))
    }

    @Test
    fun customerProofMigrationCopiesAndPreservesOldPlaintextKey() {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09777777777")
                .putBoolean("CALLME_CUSTOMER_MODE", true)
                .putString("USER_ROLE", "Customer")
                .putString("CALLME_CUSTOMER_PASSCODE_PROOF", "cust-proof-xyz")
                .commit()
        }

        val migrated = SecureLoginStore.read("09777777777")
        assertNotNull(migrated)
        assertEquals("09777777777", migrated!!.phone)
        assertEquals("cust-proof-xyz", migrated.proof)

        val proofPrefs = prefs(SecureLoginStore.PROOF_STORE_PREFS)
        assertEquals("09777777777", proofPrefs.getString("phone", ""))
        assertEquals("cust-proof-xyz", proofPrefs.getString("proof", ""))

        // Hard Rule (2): old plaintext customer proof MUST NOT be deleted during migration or save.
        assertEquals("cust-proof-xyz", appPrefs.getString("CALLME_CUSTOMER_PASSCODE_PROOF", ""))
        SecureLoginStore.save("09777777777", "cust-proof-xyz", 1_700_000_000_000L)
        assertEquals("cust-proof-xyz", appPrefs.getString("CALLME_CUSTOMER_PASSCODE_PROOF", ""))
    }

    @Test
    fun existingLoggedInDriverColdStartsToHomeAndGetsServerRoleAndUserIdInSessionEventGate() = runBlocking {
        val identityPrefs = prefs(DeviceIdentityStore.IDENTITY_PREFS)
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09123456789")
                .putString("USER_ROLE", "") // Legacy driver with blank role
                .putString("DEVICE_ID", "legacy-drv-id-77")
                .putString("CALLME_STAFF_PASSCODE_PROOF", "hash-driver-proof")
                .commit()
        }

        // Cold-start route goes straight to home (NO LOGIN).
        assertEquals(
            "DRIVER_DASHBOARD",
            AppResumeStatePolicy.resolveInitialDestination(
                hasAllPermissions = true,
                savedPhone = appPrefs.getString("LOGGED_IN_PHONE", ""),
                savedRole = appPrefs.getString("USER_ROLE", ""),
                lastScreen = "",
                customerMode = false
            )
        )
        assertFalse(SessionEventGate.isActive())

        val resolvedDevice = DeviceIdentityStore.getOrCreateForTest(identityPrefs, appPrefs) {
            fail("Must reuse legacy DEVICE_ID")
            ""
        }
        assertEquals("legacy-drv-id-77", resolvedDevice)

        var capturedAction = ""
        var capturedDeviceId = ""
        var capturedProof = ""
        var capturedTakeover = true
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, body ->
            val json = JSONObject(body)
            capturedAction = json.optString("action")
            capturedDeviceId = json.optString("deviceId")
            capturedProof = json.optString("passcodeProof")
            capturedTakeover = json.optBoolean("allowDeviceTakeover", true)
            fakeExecution(200L, issueSessionSuccessBody(userId = "0856", role = "Driver", name = "Ko Kyaw"))
        }

        val readyIdentities = mutableListOf<String>()
        AuthViewModel.testHooksForTest = AuthViewModel.TestHooks(
            prefs = { appPrefs },
            deviceId = { resolvedDevice },
            loadStaffAccount = { session, phone ->
                UserAccount(
                    objectId = session.accountDocumentId,
                    phone = phone,
                    passcode = "",
                    role = session.role,
                    firstLogin = false,
                    userId = session.userId,
                    balance = 12_000,
                    cashWallet = 3_000,
                    driverName = session.name
                )
            },
            loadDriverProfile = { account -> DriverProfile(phone = account.phone, name = account.driverName) },
            onSessionReady = { readyIdentities += it }
        )

        val vm = AuthViewModel()
        val restored = vm.restoreUser("09123456789", resolvedDevice)

        assertNotNull(restored)
        assertNull(vm.signInRequired.value)
        assertEquals("ISSUE_SESSION", capturedAction)
        assertEquals("legacy-drv-id-77", capturedDeviceId)
        assertEquals("hash-driver-proof", capturedProof)
        assertFalse(capturedTakeover)

        // SessionEventGate now carries canonical server role & userId, enabling announcements & strict pushes.
        assertTrue(SessionEventGate.isActive())
        val stamp = SessionEventGate.snapshot()!!
        assertEquals("09123456789", stamp.phone)
        assertEquals("0856", stamp.userId)
        assertEquals("Driver", stamp.role)
        assertTrue(SessionEventGate.canHearAnnouncements())
        assertEquals(listOf("0856"), readyIdentities)

        // Identity mirror updated and legacy plaintext proof preserved (Hard Rule 2).
        assertEquals("0856", appPrefs.getString("LOGGED_IN_USER_ID", ""))
        assertEquals("Driver", appPrefs.getString("USER_ROLE", ""))
        assertEquals("hash-driver-proof", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))
    }

    @Test
    fun transientServer5xxAndNetworkErrorsKeepUserLoggedIn() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09123456789")
                .putString("USER_ROLE", "Driver")
                .putString("DEVICE_ID", "legacy-drv-id-88")
                .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-88")
                .commit()
        }
        AuthViewModel.testHooksForTest = AuthViewModel.TestHooks(
            prefs = { appPrefs },
            deviceId = { "legacy-drv-id-88" },
            loadStaffAccount = { _, _ -> fail("Should not reach loadStaffAccount on issueSession failure"); error("unreachable") }
        )

        val transientCases: List<suspend (String, String) -> Execution> = listOf(
            // 1. Server 503 BACKEND_ERROR
            { _, _ ->
                fakeExecution(
                    503L,
                    JSONObject().put("ok", false).put("code", "BACKEND_ERROR").put("message", "Temporary outage")
                )
            },
            // 2. Ambiguous transient conflict (not in the 3 hard-reject codes)
            { _, _ ->
                fakeExecution(
                    409L,
                    JSONObject().put("ok", false).put("code", "SESSION_STATE_AMBIGUOUS").put("message", "Busy")
                )
            },
            // 3. Offline / network IOException (non-retryable message to avoid test delay)
            { _, _ -> throw IOException("offline") }
        )

        val vm = AuthViewModel()
        for (handler in transientCases) {
            V39IsolatedFunctionsExecutor.executionOverrideForTest = handler
            val result = vm.restoreUser("09123456789", "legacy-drv-id-88")
            assertNull(result)
            assertNull("Transient error must NOT force LOGIN", vm.signInRequired.value)
            assertNotNull("Transient error must NOT wipe SecureLoginStore", SecureLoginStore.read("09123456789"))
            assertEquals("proof-88", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))
        }
    }

    @Test
    fun hardRejectCodesForceLoginAndClearStoredProof() = runBlocking {
        for (hardCode in listOf("AUTH_FAILED", "ACCOUNT_BANNED", "DEVICE_MISMATCH")) {
            setUp()
            val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
                edit()
                    .putString("LOGGED_IN_PHONE", "09123456789")
                    .putString("USER_ROLE", "Driver")
                    .putString("DEVICE_ID", "legacy-drv-id-90")
                    .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-90")
                    .commit()
            }
            AuthViewModel.testHooksForTest = AuthViewModel.TestHooks(
                prefs = { appPrefs },
                deviceId = { "legacy-drv-id-90" },
                loadStaffAccount = { _, _ -> error("unreachable") }
            )
            V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
                fakeExecution(
                    401L,
                    JSONObject().put("ok", false).put("code", hardCode).put("message", "Rejected: $hardCode")
                )
            }

            val vm = AuthViewModel()
            val result = vm.restoreUser("09123456789", "legacy-drv-id-90")

            assertNull(result)
            assertNotNull("Hard reject $hardCode must trigger LOGIN", vm.signInRequired.value)
            assertTrue(vm.signInRequired.value!!.isNotBlank())
            assertNull("Hard reject $hardCode must clear SecureLoginStore", SecureLoginStore.read("09123456789"))
        }
    }

    @Test
    fun killedStatePushRestoresBackgroundSessionAndAcceptsOwnPayload() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09123456789")
                .putString("USER_ROLE", "Driver")
                .putString("DEVICE_ID", "legacy-drv-id-99")
                .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-99")
                .commit()
        }
        val ownPush = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0420"
        )
        val otherAccountPush = mapOf(
            "action" to "NEW_ORDER",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "9999"
        )

        // Killed state: SessionEventGate starts closed and drops pushes until server restore succeeds.
        assertFalse(SessionEventGate.isActive())
        assertFalse(SessionEventGate.acceptsPush(ownPush, 1_700_000_005_000L))

        var sentDeviceId = ""
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, body ->
            sentDeviceId = JSONObject(body).optString("deviceId")
            fakeExecution(200L, issueSessionSuccessBody(userId = "0420", role = "Driver", name = "Ko Min"))
        }
        BackendSessionRestorer.prefsProviderForTest = { appPrefs }
        BackendSessionRestorer.deviceIdProviderForTest = {
            DeviceIdentityStore.getOrCreateForTest(prefs(DeviceIdentityStore.IDENTITY_PREFS), appPrefs)
        }
        BackendSessionRestorer.elapsedRealtimeProviderForTest = { 10_000L }
        val readyIds = mutableListOf<String>()
        BackendSessionRestorer.onSessionReadyForTest = { readyIds += it }

        val restored = BackendSessionRestorer.restoreForBackground()

        assertTrue(restored)
        assertEquals("legacy-drv-id-99", sentDeviceId)
        assertTrue(SessionEventGate.isActive())
        assertEquals("0420", SessionEventGate.snapshot()!!.userId)
        assertEquals("Driver", SessionEventGate.snapshot()!!.role)
        assertEquals(listOf("0420"), readyIds)

        // Strict push acceptance now succeeds for own account and rejects other accounts / missing fields.
        assertTrue(SessionEventGate.acceptsPush(ownPush, 1_700_000_005_000L))
        assertFalse(SessionEventGate.acceptsPush(otherAccountPush, 1_700_000_005_000L))
        assertFalse(SessionEventGate.acceptsPush(mapOf("action" to "NEW_ORDER"), 1_700_000_005_000L))
        // Legacy plaintext proof still preserved after background migration.
        assertEquals("proof-99", appPrefs.getString("CALLME_STAFF_PASSCODE_PROOF", ""))
    }

    @Test
    fun backgroundRestoreHardRejectBacksOffWithoutWipingProof() = runBlocking {
        val appPrefs = prefs(SecureLoginStore.APP_PREFS).apply {
            edit()
                .putString("LOGGED_IN_PHONE", "09123456789")
                .putString("DEVICE_ID", "legacy-drv-id-100")
                .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-100")
                .commit()
        }
        var callCount = 0
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            callCount++
            fakeExecution(
                401L,
                JSONObject().put("ok", false).put("code", "AUTH_FAILED").put("message", "Invalid")
            )
        }
        var nowElapsed = 50_000L
        BackendSessionRestorer.prefsProviderForTest = { appPrefs }
        BackendSessionRestorer.deviceIdProviderForTest = { "legacy-drv-id-100" }
        BackendSessionRestorer.elapsedRealtimeProviderForTest = { nowElapsed }
        BackendSessionRestorer.onSessionReadyForTest = {}

        assertFalse(BackendSessionRestorer.restoreForBackground())
        assertEquals(1, callCount)
        assertFalse(SessionEventGate.isActive())
        // Proof must NOT be silently wiped in background (foreground restore must surface the real reason).
        assertNotNull(SecureLoginStore.read("09123456789"))

        // Second background attempt within backoff window skips network call.
        nowElapsed += 60_000L
        assertFalse(BackendSessionRestorer.restoreForBackground())
        assertEquals(1, callCount)
    }
}
