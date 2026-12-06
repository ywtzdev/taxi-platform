package com.christayza.pickuptaxi.core.backend

import com.christayza.pickuptaxi.utils.SessionEventGate
import com.taxi.core.backend.V39BackendException

import com.christayza.pickuptaxi.utils.AppwriteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Authenticated client for the requested V39 Order-ID and Finance operations.
 *
 * Operations go through the server function with a short-lived server-issued session so
 * role checks, wallet mutations and idempotency are enforced outside the UI.
 */
object V39BusinessApi {

    const val FUNCTION_ID = "callmetaxi-v39-business-ops-v1"

    fun operationKey(prefix: String): String =
        "${prefix.trim().ifBlank { "operation" }}:${System.currentTimeMillis()}:${UUID.randomUUID()}"

    suspend fun call(
        action: String,
        payload: JSONObject = JSONObject(),
        attachSession: Boolean = true,
        expectedSessionEpoch: String? = SessionEventGate.snapshot()?.epoch
    ): JSONObject = withContext(Dispatchers.IO) {
        val requestEpoch = if (attachSession) expectedSessionEpoch else null
        if (attachSession) SessionEventGate.requireCurrent(requestEpoch)
        var refreshedSession = false
        var result: JSONObject? = null
        while (result == null) {
            if (attachSession) SessionEventGate.requireCurrent(requestEpoch)
            val body = JSONObject(payload.toString()).put("action", action)
            if (attachSession) body.put("sessionToken", V39BackendSession.requireToken())

            val response = execute(body, requestEpoch)
            if (attachSession) SessionEventGate.requireCurrent(requestEpoch)
            val code = response.optString("code")
            if (
                attachSession && !refreshedSession &&
                code in setOf("SESSION_INVALID", "SESSION_EXPIRED", "SESSION_STALE", "SESSION_ROLE_CHANGED",
                    "SESSION_CLOSED")
            ) {
                refreshedSession = true
                V39BackendSession.invalidateToken(requestEpoch)
                continue
            }
            if (!response.optBoolean("ok", false)) {
                throw V39BackendException(
                    message = response.optString("message").ifBlank { "Backend operation failed" },
                    code = code.ifBlank { "BACKEND_ERROR" }
                )
            }
            result = response.optJSONObject("result") ?: JSONObject()
        }
        checkNotNull(result)
    }

    internal suspend fun issueSession(
        phone: String,
        passcodeProof: String,
        deviceId: String,
        allowDeviceTakeover: Boolean = false
    ): V39Session = withContext(Dispatchers.IO) {
        val result = call(
            action = "ISSUE_SESSION",
            payload = JSONObject()
                .put("phone", phone)
                .put("passcodeProof", passcodeProof)
                .put("deviceId", deviceId)
                .put("allowDeviceTakeover", allowDeviceTakeover),
            attachSession = false
        )
        val token = result.optString("sessionToken")
        require(token.isNotBlank()) { "Server session token is missing" }
        V39Session(
            token = token,
            expiresAt = result.optLong("expiresAt", 0L),
            accountDocumentId = result.optJSONObject("account")?.optString("accountDocumentId").orEmpty(),
            userId = result.optJSONObject("account")?.optString("userId").orEmpty(),
            role = result.optJSONObject("account")?.optString("role").orEmpty(),
            name = result.optJSONObject("account")?.optString("name").orEmpty())
    }

    private suspend fun execute(body: JSONObject, requestEpoch: String?): JSONObject {
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            if (requestEpoch != null) SessionEventGate.requireCurrent(requestEpoch)
            try {
                val execution = V39IsolatedFunctionsExecutor.createExecution(
                    functionId = FUNCTION_ID,
                    body = body.toString(),
                    async = false
                )
                val parsed = runCatching { JSONObject(execution.responseBody) }
                    .getOrElse {
                        throw IllegalStateException(
                            execution.errors.ifBlank { "Invalid response from V39 backend" }
                        )
                    }
                val status = execution.responseStatusCode
                if (status in 200L..299L || parsed.has("ok")) return parsed
                val message = parsed.optString("message")
                    .ifBlank { execution.errors.ifBlank { "Backend HTTP $status" } }
                throw IllegalStateException(message)
            } catch (error: Throwable) {
                lastError = error
                if (attempt < 2 && isRetryable(error)) {
                    delay(700L * (attempt + 1))
                } else {
                    throw error
                }
            }
        }
        throw lastError ?: IllegalStateException("V39 backend execution failed")
    }

    private fun isRetryable(error: Throwable): Boolean {
        val message = error.message.orEmpty().lowercase()
        return message.contains("network") ||
            message.contains("timeout") ||
            message.contains("connection") ||
            message.contains("reset") ||
            message.contains("temporar") ||
            message.contains("status completed") ||
            message.contains("session closed") ||
            message.contains("session_closed") ||
            message.contains("user_session_not_found")
    }
}

data class V39Session(
    val token: String,
    val expiresAt: Long,
    val accountDocumentId: String,
    val userId: String,
    val role: String,
    val name: String = "",
    val localSessionEpoch: String = "")

/** In-memory credentials/session; the legacy auto-login issues a fresh token on each process start. */
object V39BackendSession {
    private data class Credentials(
        val phone: String,
        val passcodeProof: String,
        val deviceId: String
    )

    private val mutex = Mutex()
    @Volatile private var generation = 0L

    @Volatile
    private var credentials: Credentials? = null

    @Volatile
    private var session: V39Session? = null

    @Synchronized fun configure(phone: String, passcodeProof: String, deviceId: String) {
        val next = Credentials(phone.trim(), passcodeProof.trim(), deviceId.trim())
        if (next.phone.isBlank() || next.passcodeProof.isBlank() || next.deviceId.isBlank()) return
        if (credentials != next) {
            generation++
            credentials = next
            session = null
        }
    }

    suspend fun warmUp(): Result<Unit> = runCatching {
        requireToken()
        Unit
    }

    /**
     * Non-blocking fast path for OkHttp interceptors: the cached token while it is valid for at least another
     * minute, else null (callers then fall back to [requireToken]). Avoids parking every request thread on the
     * issuance mutex while a token is already available.
     */
    fun cachedTokenOrNull(): String? {
        val current = session ?: return null
        return current.token.takeIf { it.isNotBlank() && current.expiresAt > System.currentTimeMillis() + 60_000L }
    }

    suspend fun requireToken(): String = mutex.withLock {
        val expectedGeneration = generation
        val current = session
        if (current != null && current.token.isNotBlank() && current.expiresAt > System.currentTimeMillis() + 60_000L) {
            return current.token
        }
        val source = credentials
            ?: throw V39BackendException(
                "Secure backend session မရှိပါ။ Logout/Login ပြန်လုပ်ပါ။",
                "SESSION_NOT_CONFIGURED"
            )
        val issued = V39BusinessApi.issueSession(
            phone = source.phone,
            passcodeProof = source.passcodeProof,
            deviceId = source.deviceId
        )
        val retained = synchronized(this) {
            if (generation == expectedGeneration && credentials == source) {
                session = issued
                true
            } else false
        }
        if (!retained) {
            // An ISSUE_SESSION request may finish after logout. Revoke that orphan too.
            revokeDetached(issued.token)
            throw V39BackendException("Session changed while this request was running. Please retry.", "SESSION_CHANGED")
        }
        issued.token
    }

    @Synchronized fun invalidateToken(expectedEpoch: String? = SessionEventGate.snapshot()?.epoch) {
        if (SessionEventGate.isCurrent(expectedEpoch)) session = null
    }

    /** CALLMETAXI_ACTIVE_USERS_V43: true only after login/auto-login configured V39 credentials. */
    fun isConfigured(): Boolean = credentials != null

    suspend fun authenticateAndInstall(
        phone: String,
        passcodeProof: String,
        deviceId: String,
        allowDeviceTakeover: Boolean = false,
        expectedLoginGeneration: String? = null,
        requireCustomerAccount: Boolean = false,
        restoredStartedAt: Long? = null
    ): V39Session = mutex.withLock {
        // Check after acquiring the mutex: queued attempts must not replace a later login.
        if (expectedLoginGeneration != null && SessionEventGate.generation() != expectedLoginGeneration) {
            throw V39BackendException("Login was cancelled", "SESSION_CHANGED")
        }
        val next = Credentials(phone.trim(), passcodeProof.trim(), deviceId.trim())
        if (next.phone.isBlank() || next.passcodeProof.isBlank() || next.deviceId.isBlank()) {
            throw V39BackendException(
                "Login information is incomplete",
                "SESSION_NOT_CONFIGURED"
            )
        }
        val expectedGeneration = synchronized(SessionEventGate) {
            synchronized(this) {
                if (expectedLoginGeneration != null && SessionEventGate.generation() != expectedLoginGeneration) {
                    throw V39BackendException("Login was cancelled", "SESSION_CHANGED")
                }
                generation++
                credentials = next
                session = null
                generation
            }
        }
        val issued = try {
            V39BusinessApi.issueSession(
                phone = next.phone,
                passcodeProof = next.passcodeProof,
                deviceId = next.deviceId,
                allowDeviceTakeover = allowDeviceTakeover
            )
        } catch (error: Exception) {
            synchronized(this) {
                if (generation == expectedGeneration && credentials == next) {
                    generation++
                    credentials = null
                    session = null
                }
            }
            throw error
        }
        if (requireCustomerAccount && !issued.role.equals("Customer", ignoreCase = true)) {
            synchronized(this) {
                if (generation == expectedGeneration && credentials == next) {
                    generation++
                    credentials = null
                    session = null
                }
            }
            revokeDetached(issued.token)
            throw V39BackendException("Canonical account is not Customer", "CUSTOMER_REQUIRED")
        }
        // Activate and retain while still owning the authentication mutex.
        // Use gate -> backend lock order, matching fenced configure/publication paths.
        val installed = synchronized(SessionEventGate) {
            synchronized(this) {
                if (generation != expectedGeneration || credentials != next) null
                else if (expectedLoginGeneration != null &&
                    !SessionEventGate.bindAuthenticated(
                        phone = next.phone,
                        userId = issued.userId,
                        expected = expectedLoginGeneration,
                        role = issued.role,
                        restoredStartedAt = restoredStartedAt
                    )
                ) null
                else {
                    val retained = if (expectedLoginGeneration == null) issued else
                        issued.copy(localSessionEpoch = SessionEventGate.snapshot()?.epoch.orEmpty())
                    session = retained
                    retained
                }
            }
        }
        if (installed == null) {
            synchronized(this) {
                if (generation == expectedGeneration && credentials == next) {
                    generation++
                    credentials = null
                    session = null
                }
            }
            revokeDetached(issued.token)
            throw V39BackendException("Session changed during authentication", "SESSION_CHANGED")
        }
        installed
    }

    fun updatePasscodeProof(passcodeProof: String) {
        val normalized = passcodeProof.trim()
        if (normalized.isBlank()) return
        val activePhone = synchronized(this) { credentials?.phone.orEmpty() }
            .ifBlank { SessionEventGate.snapshot()?.phone.orEmpty() }
        if (activePhone.isNotBlank()) {
            runCatching { SecureLoginStore.save(activePhone, normalized) }
        }
        // Keep existing legacy staff proof in sync when present (rollback safety).
        runCatching {
            val prefs = AppwriteClient.appContext.getSharedPreferences("CallMeTaxiPrefs", android.content.Context.MODE_PRIVATE)
            if (prefs.getString("CALLME_STAFF_PASSCODE_PROOF", "").orEmpty().isNotBlank()) {
                prefs.edit().putString("CALLME_STAFF_PASSCODE_PROOF", normalized).apply()
            }
        }
        synchronized(this) {
            val current = credentials ?: return
            generation++
            credentials = current.copy(passcodeProof = normalized)
            session = null
        }
    }

    /** Detach synchronously, before navigation/cleanup or any network await. */
    @Synchronized fun detachForLogout(): String? {
        val token = session?.token
        generation++
        session = null
        credentials = null
        return token
    }

    /** Revoke this captured token only. Never issue a replacement or clear a later login. */
    suspend fun revokeDetached(token: String?) {
        if (token.isNullOrBlank()) return
        runCatching { V39BusinessApi.call("LOGOUT_SESSION",
            JSONObject().put("sessionToken", token), attachSession = false) }
    }
    suspend fun logout() { revokeDetached(detachForLogout()) }
    fun clear() { detachForLogout() }
}
