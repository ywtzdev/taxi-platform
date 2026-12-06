package com.chris.mingalarpar.services

import android.content.SharedPreferences
import com.chris.mingalarpar.core.backend.BackendSessionRestorer
import com.chris.mingalarpar.core.backend.SecureLoginStore
import com.chris.mingalarpar.core.backend.V39BackendSession
import com.chris.mingalarpar.core.backend.V39IsolatedFunctionsExecutor
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.SessionEventGate
import com.taxi.core.notifications.FcmPushPipeline
import io.appwrite.models.Execution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * H3 (Mingalarpar):
 * 1. Verifies AppSyncCoordinator.markSessionReady waits for V39BackendSession.requireToken()
 *    before calling AppRealtimeHub.ensureAuthenticatedConnection() (realtime-after-login fix).
 * 2. Verifies killed-state FcmService ingress pipeline order
 *    (init -> restoreForBackground -> strict acceptsPush -> order notification/sound + overlay)
 *    and bounded timeout behaviour within FCM's ~10 s budget.
 */
class MingalarparRealtimeAndFcmH3Test {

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

    private val stores = LinkedHashMap<String, InMemorySharedPreferences>()
    private fun prefs(name: String): InMemorySharedPreferences =
        stores.getOrPut(name) { InMemorySharedPreferences() }

    private fun fakeExecution(status: Long, body: JSONObject): Execution = Execution(
        id = "exec-h3-ming",
        createdAt = "",
        updatedAt = "",
        permissions = emptyList(),
        functionId = "callmetaxi-v39-business-ops-v1",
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
        duration = 0.02
    )

    private fun issueSessionOk(
        userId: String = "0420",
        role: String = "Driver",
        name: String = "Mingalarpar Driver"
    ): JSONObject = JSONObject()
        .put("ok", true)
        .put(
            "result",
            JSONObject()
                .put("sessionToken", "ming-h3-tok-$userId")
                .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                .put(
                    "account",
                    JSONObject()
                        .put("accountDocumentId", "doc-$userId")
                        .put("userId", userId)
                        .put("role", role)
                        .put("name", name)
                )
        )

    private fun seedKilledStateDriver() {
        val appPrefs = prefs("MingalarParTaxiPrefs")
        appPrefs.edit()
            .putString("LOGGED_IN_PHONE", "09123456789")
            .putString("USER_ROLE", "Driver")
            .putString("DEVICE_ID", "dev-h3-ming")
            .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-hash-h3-ming")
            .commit()
        BackendSessionRestorer.prefsProviderForTest = { appPrefs }
        BackendSessionRestorer.deviceIdProviderForTest = { "dev-h3-ming" }
        BackendSessionRestorer.elapsedRealtimeProviderForTest = { 10_000L }
        BackendSessionRestorer.onSessionReadyForTest = {}
    }

    @Before
    fun setUp() {
        stores.clear()
        val gatePrefs = prefs("mingalarpar_session_fence_v1")
        SessionEventGate.resetForTest { gatePrefs }
        SecureLoginStore.resetForTest { name -> prefs(name) }
        BackendSessionRestorer.resetForTest()
        AppSyncCoordinator.realtimeAfterLoginHooksForTest = null
        AppSyncCoordinator.clearSessionIdentity()
        V39BackendSession.beginLogout()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        seedKilledStateDriver()
    }

    @After
    fun tearDown() {
        AppSyncCoordinator.realtimeAfterLoginHooksForTest = null
        AppSyncCoordinator.clearSessionIdentity()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        V39BackendSession.beginLogout()
        BackendSessionRestorer.resetForTest()
        SecureLoginStore.resetForTest(null)
        SessionEventGate.resetForTest(null)
        stores.clear()
    }

    @Test
    fun markSessionReadyWaitsForRequireTokenBeforeEnsuringAuthenticatedRealtime() = runBlocking {
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0420", gen, role = "Driver"))

        val tokenGate = CompletableDeferred<String>()
        val tokenRequested = CompletableDeferred<Unit>()
        val realtimeConnected = CompletableDeferred<Unit>()
        val events = CopyOnWriteArrayList<String>()

        AppSyncCoordinator.realtimeAfterLoginHooksForTest = AppSyncCoordinator.RealtimeAfterLoginHooks(
            requireToken = {
                events += "requireToken_start"
                tokenRequested.complete(Unit)
                val token = tokenGate.await()
                events += "requireToken_done"
                token
            },
            ensureAuthenticatedConnection = {
                events += "ensureAuthenticatedConnection"
                realtimeConnected.complete(Unit)
            }
        )

        assertTrue(AppSyncCoordinator.markSessionReady("0420"))
        withTimeout(2_000L) { tokenRequested.await() }
        // While requireToken() is still pending, realtime must NOT reconnect prematurely.
        delay(80L)
        assertFalse(
            "ensureAuthenticatedConnection must wait until requireToken() resolves",
            realtimeConnected.isCompleted
        )

        tokenGate.complete("valid-session-token")
        withTimeout(2_000L) { realtimeConnected.await() }
        assertEquals(
            listOf("requireToken_start", "requireToken_done", "ensureAuthenticatedConnection"),
            events
        )
    }

    @Test
    fun markSessionReadySkipsRealtimeReconnectWhenRequireTokenFailsOrReturnsBlank() = runBlocking {
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0420", gen, role = "Driver"))

        val realtimeCalls = AtomicInteger(0)
        val failedAttemptDone = CompletableDeferred<Unit>()

        AppSyncCoordinator.realtimeAfterLoginHooksForTest = AppSyncCoordinator.RealtimeAfterLoginHooks(
            requireToken = {
                failedAttemptDone.complete(Unit)
                throw IllegalStateException("SESSION_NOT_CONFIGURED")
            },
            ensureAuthenticatedConnection = {
                realtimeCalls.incrementAndGet()
            }
        )

        assertTrue(AppSyncCoordinator.markSessionReady("0420"))
        withTimeout(2_000L) { failedAttemptDone.await() }
        delay(80L)
        assertEquals(0, realtimeCalls.get())

        // Blank token also must not trigger an anonymous realtime reconnect.
        AppSyncCoordinator.clearSessionIdentity()
        val blankAttemptDone = CompletableDeferred<Unit>()
        AppSyncCoordinator.realtimeAfterLoginHooksForTest = AppSyncCoordinator.RealtimeAfterLoginHooks(
            requireToken = {
                blankAttemptDone.complete(Unit)
                "   "
            },
            ensureAuthenticatedConnection = {
                realtimeCalls.incrementAndGet()
            }
        )

        assertTrue(AppSyncCoordinator.markSessionReady("0420"))
        withTimeout(2_000L) { blankAttemptDone.await() }
        delay(80L)
        assertEquals(0, realtimeCalls.get())
    }

    @Test
    fun killedStateOrderPushRunsInitRestoreStrictAcceptsAndDispatchInOrder() {
        assertFalse("Killed process must start with closed SessionEventGate", SessionEventGate.isActive())
        val steps = CopyOnWriteArrayList<String>()

        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, body ->
            val action = JSONObject(body).optString("action")
            assertEquals("ISSUE_SESSION", action)
            steps += "backend_issue_session"
            fakeExecution(200L, issueSessionOk(userId = "0420", role = "Driver"))
        }

        val orderPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-ming-001",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0420",
            "orderSnapshot" to "1"
        )

        val result = FcmService.executeIncomingPush(
            data = orderPayload,
            sentTime = System.currentTimeMillis(),
            initGate = { steps += "init" },
            restoreSession = {
                steps += "restore_start"
                val ok = BackendSessionRestorer.restoreForBackground()
                steps += "restore_done:$ok"
                ok
            },
            onDeliver = { epoch ->
                steps += "deliver_overlay_and_sound:$epoch"
            }
        )

        assertEquals(FcmPushPipeline.RestoreOutcome.RESTORED, result.restoreOutcome)
        assertTrue(result.accepted)
        assertTrue(result.dispatched)
        assertTrue(result.withinBudget)
        assertTrue(SessionEventGate.isActive())
        assertEquals("0420", SessionEventGate.snapshot()?.userId)
        assertEquals("Driver", SessionEventGate.snapshot()?.role)
        assertEquals(
            listOf(
                "init",
                "restore_start",
                "backend_issue_session",
                "restore_done:true",
                "deliver_overlay_and_sound:${SessionEventGate.snapshot()?.epoch}"
            ),
            steps
        )
    }

    @Test
    fun killedStateOrderPushRejectsOtherAccountAfterRestore() {
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            fakeExecution(200L, issueSessionOk(userId = "0420", role = "Driver"))
        }
        var delivered = false

        val wrongRecipientPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-ming-wrong",
            "recipientPhone" to "09988776655",
            "recipientUserId" to "0999"
        )

        val result = FcmService.executeIncomingPush(
            data = wrongRecipientPayload,
            sentTime = System.currentTimeMillis(),
            initGate = {},
            onDeliver = { delivered = true }
        )

        assertEquals(FcmPushPipeline.RestoreOutcome.RESTORED, result.restoreOutcome)
        assertFalse("Strict acceptsPush must reject another driver's order", result.accepted)
        assertFalse(result.dispatched)
        assertFalse(delivered)
    }

    @Test
    fun killedStateOrderPushTimeoutPathDropsWithoutDispatchWithinFcmBudget() {
        assertFalse(SessionEventGate.isActive())
        val steps = CopyOnWriteArrayList<String>()
        var delivered = false

        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, _ ->
            steps += "backend_stalled"
            delay(5_000L)
            fakeExecution(200L, issueSessionOk(userId = "0420", role = "Driver"))
        }

        val orderPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-ming-timeout",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0420"
        )

        val result = FcmService.executeIncomingPush(
            data = orderPayload,
            sentTime = System.currentTimeMillis(),
            initGate = { steps += "init" },
            restoreTimeoutMs = 150L,
            budgetMs = 2_000L,
            onDeliver = { delivered = true }
        )

        assertEquals(listOf("init", "backend_stalled"), steps)
        assertEquals(FcmPushPipeline.RestoreOutcome.TIMEOUT, result.restoreOutcome)
        assertFalse("Gate must remain closed on restore timeout", SessionEventGate.isActive())
        assertFalse(result.accepted)
        assertFalse(result.dispatched)
        assertFalse(delivered)
        assertTrue("Timeout must complete inside FCM budget (was ${result.totalMs}ms)", result.withinBudget)
    }
}
