package com.chris.mingalarpar.core.backend

import com.chris.mingalarpar.utils.SessionEventGate
import com.taxi.core.backend.V39BackendException
import kotlinx.coroutines.CancellationException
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
        // Allocate once at call entry, never inside HTTP retries or token refresh.
        val commandPayload = JSONObject(payload.toString())
        if (attachSession && !commandPayload.has("operationKey"))
            commandPayload.put("operationKey", operationKey(action.lowercase()))
        val expectedGeneration = if (attachSession) V39BackendSession.currentGeneration() else null
        var refreshedSession = false
        var result: JSONObject? = null
        while (result == null) {
            val body = JSONObject(commandPayload.toString()).put("action", action)
            val lease = if (expectedGeneration != null) V39BackendSession.requireLease(expectedGeneration) else null
            if (lease != null) body.put("sessionToken", lease.token)

            if (attachSession) SessionEventGate.requireCurrent(requestEpoch)
            val response = execute(body)
            if (attachSession) SessionEventGate.requireCurrent(requestEpoch)
            if (lease != null) V39BackendSession.ensureCurrent(lease.generation)
            val code = response.optString("code")
            if (
                attachSession && !refreshedSession &&
                code in setOf("SESSION_INVALID", "SESSION_EXPIRED", "SESSION_STALE", "SESSION_ROLE_CHANGED")
            ) {
                refreshedSession = true
                if (lease != null) V39BackendSession.invalidateToken(lease)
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

    private val financialFlight = com.taxi.core.core.concurrency.KeyedSingleFlight(
        com.taxi.core.core.concurrency.AppCoroutineScopes.io)

    /** Financial buttons retain uncertain outcomes across another tap or process restart. */
    suspend fun financial(action: String, payload: JSONObject, intent: String, expectedSessionEpoch: String? = null): JSONObject {
        val owner = SessionEventGate.snapshot() ?: error("Login ပြန်ဝင်ပါ။")
        if (expectedSessionEpoch != null) {
            check(owner.epoch == expectedSessionEpoch) { "Session changed" }
            SessionEventGate.requireCurrent(expectedSessionEpoch)
        }
        return financialFlight.run("${owner.epoch}:$intent") {
            SessionEventGate.requireCurrent(owner.epoch)
            val key = PendingCommandKeys.acquire(intent)
            val result = call(action, JSONObject(payload.toString()).put("operationKey", key.value),
                expectedSessionEpoch = owner.epoch)
            PendingCommandKeys.complete(key)
            result
        }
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
            name = result.optJSONObject("account")?.optString("name").orEmpty()
        )
    }

    private suspend fun execute(body: JSONObject): JSONObject {
        var lastError: Throwable? = null
        repeat(3) { attempt ->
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
            message.contains("status completed")
    }
}

data class V39Session(
    val token: String,
    val expiresAt: Long,
    val accountDocumentId: String,
    val userId: String,
    val role: String,
    val name: String = "",
    val localSessionEpoch: String = ""
)

/** In-memory credentials/session; the legacy auto-login issues a fresh token on each process start. */
object V39BackendSession {
    private data class Credentials(val phone: String, val passcodeProof: String, val deviceId: String)
    internal data class TokenLease(val token: String, val generation: Long)
    class LogoutRequest internal constructor(internal val token: String)

    private val mutex = Mutex() // Serialize token issuance, not UI configure/logout.
    private val stateLock = Any()
    private var generation = 0L
    private var credentials: Credentials? = null
    private var session: V39Session? = null

    fun configure(phone: String, passcodeProof: String, deviceId: String) {
        val next = Credentials(phone.trim(), passcodeProof.trim(), deviceId.trim())
        if (next.phone.isBlank() || next.passcodeProof.isBlank() || next.deviceId.isBlank()) return
        synchronized(stateLock) {
            if (credentials != next) {
                generation += 1
                credentials = next
                session = null
                BackendTransport.install("")
            }
        }
    }

    suspend fun warmUp(): Result<Unit> = try {
        requireToken()
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    internal fun currentGeneration(): Long = synchronized(stateLock) { generation }
    internal fun transportSnapshot(access: String) = synchronized(stateLock) {
        BackendTransport.CapturedAuth(generation, session?.token.orEmpty(), access)
    }
    internal fun ensureCurrent(expected: Long) = synchronized(stateLock) {
        if (generation != expected) throw V39BackendException(
            "Session changed while this request was running. Please retry.", "SESSION_CHANGED"
        )
    }

    internal suspend fun requireLease(expected: Long): TokenLease = mutex.withLock {
        val source = synchronized(stateLock) {
            ensureCurrent(expected)
            val current = session
            if (current != null && current.token.isNotBlank() &&
                current.expiresAt > System.currentTimeMillis() + 60_000L) {
                return@withLock TokenLease(current.token, expected)
            }
            credentials ?: throw V39BackendException(
                "Secure backend session မရှိပါ။ Logout/Login ပြန်လုပ်ပါ။", "SESSION_NOT_CONFIGURED"
            )
        }
        val issued = V39BusinessApi.issueSession(source.phone, source.passcodeProof, source.deviceId)
        synchronized(stateLock) {
            // Login/logout may have happened while the HTTP request was awaiting a response.
            ensureCurrent(expected)
            session = issued
            BackendTransport.install(issued.token)
            TokenLease(issued.token, expected)
        }
    }

    suspend fun requireToken(): String = requireLease(currentGeneration()).token

    fun invalidateToken() = synchronized(stateLock) { session = null; BackendTransport.install("") }
    internal fun invalidateToken(lease: TokenLease) = synchronized(stateLock) {
        ensureCurrent(lease.generation)
        if (session?.token == lease.token) { session = null; BackendTransport.install("") }
    }
    fun isConfigured(): Boolean = synchronized(stateLock) { credentials != null }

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
            synchronized(stateLock) {
                if (expectedLoginGeneration != null && SessionEventGate.generation() != expectedLoginGeneration) {
                    throw V39BackendException("Login was cancelled", "SESSION_CHANGED")
                }
                generation++
                credentials = next
                session = null
                BackendTransport.install("")
                generation
            }
        }
        val issued = try {
            V39BusinessApi.issueSession(
                phone = next.phone, passcodeProof = next.passcodeProof,
                deviceId = next.deviceId, allowDeviceTakeover = allowDeviceTakeover
            )
        } catch (error: Exception) {
            synchronized(stateLock) {
                if (generation == expectedGeneration && credentials == next) {
                    generation++
                    credentials = null
                    session = null
                    BackendTransport.install("")
                }
            }
            throw error
        }
        if (requireCustomerAccount && !issued.role.equals("Customer", ignoreCase = true)) {
            logout(LogoutRequest(issued.token))
            throw V39BackendException("Canonical account is not Customer", "CUSTOMER_REQUIRED")
        }
        // Activate and retain while still owning the authentication mutex.
        // Use gate -> backend lock order, matching fenced configure/publication paths.
        val installed = synchronized(SessionEventGate) {
            synchronized(stateLock) {
                if (generation != expectedGeneration || credentials != next) null
                else if (expectedLoginGeneration != null &&
                    !SessionEventGate.bindAuthenticated(next.phone, issued.userId, expectedLoginGeneration, issued.role, restoredStartedAt)) null
                else {
                    val retained = if (expectedLoginGeneration == null) issued else
                        issued.copy(localSessionEpoch = SessionEventGate.snapshot()?.epoch.orEmpty())
                    session = retained
                    BackendTransport.install(retained.token)
                    retained
                }
            }
        }
        if (installed == null) {
            synchronized(stateLock) {
                if (generation == expectedGeneration && credentials == next) {
                    generation++
                    credentials = null
                    session = null
                    BackendTransport.install("")
                }
            }
            logout(LogoutRequest(issued.token))
            throw V39BackendException("Session changed during authentication", "SESSION_CHANGED")
        }
        installed
    }

    fun updatePasscodeProof(passcodeProof: String) {
        val normalized = passcodeProof.trim()
        if (normalized.isBlank()) return
        synchronized(stateLock) {
            val current = credentials ?: return
            generation += 1
            credentials = current.copy(passcodeProof = normalized)
            session = null
            BackendTransport.install("")
        }
    }

    /** Capture synchronously before publishing logged-out UI or starting another login. */
    fun beginLogout(): LogoutRequest? = synchronized(stateLock) {
        val request = session?.token?.takeIf { it.isNotBlank() }?.let(::LogoutRequest)
        generation += 1
        session = null
        credentials = null
        BackendTransport.install("")
        request
    }

    suspend fun logout() = logout(beginLogout())

    /** No session provider, refresh or trailing clear: only the captured OLD token is revoked. */
    suspend fun logout(request: LogoutRequest?) {
        if (request == null) return
        try {
            V39BusinessApi.call(
                "LOGOUT_SESSION", JSONObject().put("sessionToken", request.token), attachSession = false
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Local logout is already complete. A failed remote revoke cannot clear a later login.
        }
    }

    fun clear() { beginLogout() }
}
