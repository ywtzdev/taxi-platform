package com.christayza.pickuptaxi.services

import android.content.SharedPreferences
import com.christayza.pickuptaxi.core.backend.BackendSessionRestorer
import com.christayza.pickuptaxi.core.backend.SecureLoginStore
import com.christayza.pickuptaxi.core.backend.V39BackendSession
import com.christayza.pickuptaxi.core.backend.V39IsolatedFunctionsExecutor
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.taxi.core.notifications.FcmPushPipeline
import io.appwrite.models.Execution
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * H3 (Call Me): verifies killed-state FcmService ingress pipeline order
 * (init -> restoreForBackground -> strict acceptsPush -> order notification/sound + overlay dispatch)
 * and bounded timeout behaviour within FCM's ~10 s budget.
 */
class CallMeFcmKilledStateH3Test {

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
        id = "exec-h3-callme",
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
        userId: String = "0856",
        role: String = "Driver",
        name: String = "Call Me Driver"
    ): JSONObject = JSONObject()
        .put("ok", true)
        .put(
            "result",
            JSONObject()
                .put("sessionToken", "callme-h3-tok-$userId")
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
        val appPrefs = prefs("CallMeTaxiPrefs")
        appPrefs.edit()
            .putString("LOGGED_IN_PHONE", "09123456789")
            .putString("USER_ROLE", "Driver")
            .putString("DEVICE_ID", "dev-h3-callme")
            .putString("CALLME_STAFF_PASSCODE_PROOF", "proof-hash-h3-callme")
            .commit()
        BackendSessionRestorer.prefsProviderForTest = { appPrefs }
        BackendSessionRestorer.deviceIdProviderForTest = { "dev-h3-callme" }
        BackendSessionRestorer.elapsedRealtimeProviderForTest = { 10_000L }
        BackendSessionRestorer.onSessionReadyForTest = {}
    }

    @Before
    fun setUp() {
        stores.clear()
        SessionEventGate.resetForTest { name -> prefs(name) }
        SecureLoginStore.resetForTest(
            prefsOverride = { name -> prefs(name) },
            clockNowMs = { 1_700_000_000_000L }
        )
        BackendSessionRestorer.resetForTest()
        V39BackendSession.clear()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        seedKilledStateDriver()
    }

    @After
    fun tearDown() {
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        V39BackendSession.clear()
        BackendSessionRestorer.resetForTest()
        SecureLoginStore.resetForTest(null, null)
        SessionEventGate.resetForTest(null)
        stores.clear()
    }

    @Test
    fun killedStateOrderPushRunsInitRestoreStrictAcceptsAndDispatchInOrder() {
        assertFalse("Killed process must start with closed SessionEventGate", SessionEventGate.isActive())
        val steps = CopyOnWriteArrayList<String>()

        V39IsolatedFunctionsExecutor.executionOverrideForTest = { _, body ->
            val action = JSONObject(body).optString("action")
            assertEquals("ISSUE_SESSION", action)
            steps += "backend_issue_session"
            fakeExecution(200L, issueSessionOk(userId = "0856", role = "Driver"))
        }

        val orderPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-001",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0856",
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
        assertEquals("0856", SessionEventGate.snapshot()?.userId)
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
            fakeExecution(200L, issueSessionOk(userId = "0856", role = "Driver"))
        }
        var delivered = false

        val wrongRecipientPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-wrong",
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
            fakeExecution(200L, issueSessionOk(userId = "0856", role = "Driver"))
        }

        val orderPayload = mapOf(
            "action" to "SYNC_ORDER",
            "orderId" to "ord-h3-timeout",
            "recipientPhone" to "09123456789",
            "recipientUserId" to "0856"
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
