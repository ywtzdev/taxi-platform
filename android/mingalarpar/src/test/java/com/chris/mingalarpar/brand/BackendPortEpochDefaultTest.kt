package com.chris.mingalarpar.brand

import com.chris.mingalarpar.core.backend.V39BackendSession
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.V39IsolatedFunctionsExecutor
import com.chris.mingalarpar.repository.RegistrationRepository
import com.chris.mingalarpar.utils.SessionEventGate
import com.taxi.core.backend.Backend
import com.taxi.core.brand.Brand
import com.taxi.core.feature.content.GuideTermsRepository
import io.appwrite.models.Execution
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * H6: verifies Mingalarpar now defaults V39BusinessApi.call/Backend.call expectedSessionEpoch
 * to SessionEventGate.snapshot()?.epoch (rejecting logged-out/stale session calls with SESSION_CLOSED),
 * keeps attachSession=false and public guide/registration calls working, and preserves per-call
 * operationKey idempotency across retries.
 */
class BackendPortEpochDefaultTest {
    private fun fakeExecution(functionId: String, responseBody: String) = Execution(
        id = "exec-test",
        createdAt = "",
        updatedAt = "",
        permissions = emptyList(),
        functionId = functionId,
        trigger = "http",
        status = "completed",
        requestMethod = "POST",
        requestPath = "/",
        requestHeaders = emptyList(),
        responseStatusCode = 200L,
        responseBody = responseBody,
        responseHeaders = emptyList(),
        logs = "",
        errors = "",
        duration = 0.01
    )

    @Before
    fun setUp() {
        Brand.resetForTest()
        Brand.install(MingalarparBrandConfig)
        Brand.installPorts(MingalarparCorePorts)
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        SessionEventGate.resetForTest(null)
        V39BackendSession.clear()
    }

    @After
    fun tearDown() {
        V39IsolatedFunctionsExecutor.executionOverrideForTest = null
        SessionEventGate.resetForTest(null)
        V39BackendSession.clear()
        Brand.resetForTest()
    }

    @Test
    fun omittingExpectedSessionEpochEnforcesSessionFenceWhenLoggedOut() = runBlocking {
        var networkCalls = 0
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, _ ->
            networkCalls++
            fakeExecution(id, JSONObject().put("ok", true).put("result", JSONObject()).toString())
        }
        try {
            Backend.call(
                action = "EPOCH_DEFAULT_PROBE",
                payload = JSONObject(),
                attachSession = true,
            )
            fail("Expected IllegalStateException(SESSION_CLOSED) when Mingalarpar session is closed")
        } catch (e: IllegalStateException) {
            assertTrue(
                "Expected SESSION_CLOSED from Mingalarpar H6 default epoch fence, got: ${e.message}",
                e.message.orEmpty().contains("SESSION_CLOSED")
            )
            assertEquals(0, networkCalls)
        }
    }

    @Test
    fun logoutThenCallWithOldEpochThrowsSessionClosed() = runBlocking {
        var networkCalls = 0
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, _ ->
            networkCalls++
            fakeExecution(id, JSONObject().put("ok", true).put("result", JSONObject()).toString())
        }
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0202", gen, role = "Driver"))
        val oldEpoch = SessionEventGate.snapshot()!!.epoch
        SessionEventGate.close()

        try {
            Backend.call(
                action = "EPOCH_EXPLICIT_PROBE",
                payload = JSONObject(),
                attachSession = true,
                expectedSessionEpoch = oldEpoch,
            )
            fail("Expected IllegalStateException(SESSION_CLOSED) for old epoch after logout")
        } catch (e: IllegalStateException) {
            assertTrue(
                "Expected SESSION_CLOSED for old epoch after logout, got: ${e.message}",
                e.message.orEmpty().contains("SESSION_CLOSED")
            )
            assertEquals(0, networkCalls)
        }
    }

    @Test
    fun attachSessionFalseSucceedsEvenWithActiveSessionFromDifferentEpoch() = runBlocking {
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0202", gen, role = "Driver"))
        val recordedActions = mutableListOf<String>()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, body ->
            val json = JSONObject(body)
            val action = json.getString("action")
            recordedActions.add(action)
            if (action == "LOGOUT_SESSION") {
                assertEquals("old-token", json.optString("sessionToken"))
            } else {
                assertFalse(json.has("sessionToken"))
            }
            fakeExecution(id, JSONObject().put("ok", true).put("result", JSONObject().put("pong", true)).toString())
        }

        val result = Backend.call(
            action = "PUBLIC_GUIDE_TERMS_GET",
            payload = JSONObject(),
            attachSession = false,
            expectedSessionEpoch = "different-stale-epoch",
        )
        assertTrue(result.optBoolean("pong"))

        val logoutResult = V39BusinessApi.call(
            action = "LOGOUT_SESSION",
            payload = JSONObject().put("sessionToken", "old-token"),
            attachSession = false,
        )
        assertTrue(logoutResult.optBoolean("pong"))
        assertEquals(listOf("PUBLIC_GUIDE_TERMS_GET", "LOGOUT_SESSION"), recordedActions)
    }

    @Test
    fun publicGuideAndRegistrationCallsWorkWithNoSession() = runBlocking {
        val recordedActions = mutableListOf<String>()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, body ->
            val req = JSONObject(body)
            val action = req.getString("action")
            recordedActions.add(action)
            val result = when (action) {
                "PUBLIC_GUIDE_TERMS_GET" -> JSONObject()
                    .put("schemaVersion", 1)
                    .put("usage", JSONObject().put("section", "usage").put("content", "Usage").put("version", 1))
                    .put("terms", JSONObject().put("section", "terms").put("content", "Terms").put("version", 1))
                "PUBLIC_GUIDE_USAGE_LIST" -> JSONObject()
                    .put("schemaVersion", 2)
                    .put("sections", JSONArray())
                    .put("hasMore", false)
                "PUBLIC_REGISTRATION_STATUS" -> JSONObject().put("status", "pending")
                else -> JSONObject()
            }
            fakeExecution(id, JSONObject().put("ok", true).put("result", result).toString())
        }

        val guide = GuideTermsRepository.loadPublished().getOrThrow()
        assertEquals("Usage", guide.usage.content)
        assertEquals("Terms", guide.terms.content)

        val usage = GuideTermsRepository.loadUsagePage().getOrThrow()
        assertTrue(usage.sections.isEmpty())

        val status = RegistrationRepository().getRegistrationStatus("09123456789", "123456")
        assertEquals("pending", status)
        assertEquals(
            listOf("PUBLIC_GUIDE_TERMS_GET", "PUBLIC_GUIDE_USAGE_LIST", "PUBLIC_REGISTRATION_STATUS"),
            recordedActions
        )
    }

    @Test
    fun operationKeyAddedOncePerCallAndPreservedAcrossTransientRetry() = runBlocking {
        val observedKeys = mutableListOf<String>()
        var activeUsersAttempts = 0
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, body ->
            val req = JSONObject(body)
            when (req.getString("action")) {
                "ISSUE_SESSION" -> {
                    val account = JSONObject()
                        .put("accountDocumentId", "doc-1")
                        .put("userId", "0202")
                        .put("role", "Driver")
                        .put("name", "Ko Driver")
                    val res = JSONObject()
                        .put("sessionToken", "tok-live-1")
                        .put("expiresAt", System.currentTimeMillis() + 3_600_000L)
                        .put("account", account)
                    fakeExecution(id, JSONObject().put("ok", true).put("result", res).toString())
                }
                "ACTIVE_USERS" -> {
                    activeUsersAttempts++
                    observedKeys.add(req.optString("operationKey"))
                    assertEquals("tok-live-1", req.optString("sessionToken"))
                    if (activeUsersAttempts == 1) throw IOException("transient network glitch")
                    fakeExecution(
                        id,
                        JSONObject().put("ok", true).put("result", JSONObject().put("activeUsers", 42)).toString()
                    )
                }
                else -> error("Unexpected action: ${req.getString("action")}")
            }
        }

        val gen = SessionEventGate.generation()
        V39BackendSession.authenticateAndInstall(
            phone = "09123456789",
            passcodeProof = "proof-hash",
            deviceId = "dev-1",
            expectedLoginGeneration = gen,
        )

        val res = Backend.call("ACTIVE_USERS", JSONObject().put("probe", 1))
        assertEquals(42, res.getInt("activeUsers"))
        assertEquals(2, observedKeys.size)
        assertTrue(observedKeys[0].startsWith("active_users:"))
        assertEquals(observedKeys[0], observedKeys[1])
    }
}
