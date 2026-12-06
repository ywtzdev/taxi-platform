package com.christayza.pickuptaxi.brand

import com.christayza.pickuptaxi.core.backend.V39BackendSession
import com.christayza.pickuptaxi.core.backend.V39IsolatedFunctionsExecutor
import com.christayza.pickuptaxi.models.RegistrationInput
import com.christayza.pickuptaxi.repository.RegistrationRepository
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.taxi.core.backend.Backend
import com.taxi.core.brand.Brand
import com.taxi.core.feature.content.GuideTermsRepository
import io.appwrite.models.Execution
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * H6: verifies Call Me enforces session-epoch fencing by default on authenticated calls
 * while keeping attachSession=false and public guide/registration calls working cleanly.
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
        Brand.install(CallMeBrandConfig)
        Brand.installPorts(CallMeCorePorts)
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
    fun omittingExpectedSessionEpochStillEnforcesCallMeSessionEpochFence() = runBlocking {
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
            fail("Expected IllegalStateException(SESSION_CLOSED) when Call Me session is closed")
        } catch (e: IllegalStateException) {
            assertTrue(
                "Expected SESSION_CLOSED from Call Me default epoch fence, got: ${e.message}",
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
        assertTrue(SessionEventGate.activate("09123456789", "0101", gen, "Driver"))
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
            assertTrue(e.message.orEmpty().contains("SESSION_CLOSED"))
            assertEquals(0, networkCalls)
        }
    }

    @Test
    fun attachSessionFalseSucceedsEvenWithActiveSessionFromDifferentEpoch() = runBlocking {
        val gen = SessionEventGate.generation()
        assertTrue(SessionEventGate.activate("09123456789", "0101", gen, "Driver"))
        val recordedActions = mutableListOf<String>()
        V39IsolatedFunctionsExecutor.executionOverrideForTest = { id, body ->
            val json = JSONObject(body)
            recordedActions.add(json.getString("action"))
            fakeExecution(id, JSONObject().put("ok", true).put("result", JSONObject().put("pong", true)).toString())
        }

        val result = Backend.call(
            action = "PUBLIC_GUIDE_TERMS_GET",
            payload = JSONObject(),
            attachSession = false,
            expectedSessionEpoch = "different-stale-epoch",
        )
        assertTrue(result.optBoolean("pong"))
        assertEquals(listOf("PUBLIC_GUIDE_TERMS_GET"), recordedActions)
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
                "PUBLIC_CUSTOMER_REGISTER" -> JSONObject().put("registered", true)
                else -> JSONObject()
            }
            fakeExecution(id, JSONObject().put("ok", true).put("result", result).toString())
        }

        val guide = GuideTermsRepository.loadPublished().getOrThrow()
        assertEquals("Usage", guide.usage.content)
        assertEquals("Terms", guide.terms.content)

        val usage = GuideTermsRepository.loadUsagePage().getOrThrow()
        assertTrue(usage.sections.isEmpty())

        val regResult = RegistrationRepository().submitRegistration(
            RegistrationInput(
                name = "Test Customer",
                phone = "09123456789",
                passcode = "123456",
                licenseNo = "",
                carType = "",
                carNo = "",
                township = "",
                hasCng = false,
                requestedRole = "Customer",
            )
        )
        assertTrue(regResult.isSuccess)
        assertEquals(
            listOf("PUBLIC_GUIDE_TERMS_GET", "PUBLIC_GUIDE_USAGE_LIST", "PUBLIC_CUSTOMER_REGISTER"),
            recordedActions
        )
    }
}
