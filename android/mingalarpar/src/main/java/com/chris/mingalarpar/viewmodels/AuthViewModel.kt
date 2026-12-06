package com.chris.mingalarpar.viewmodels

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chris.mingalarpar.core.backend.BackendSessionRestorer
import com.chris.mingalarpar.core.backend.DeviceIdentityStore
import com.chris.mingalarpar.core.backend.SecureLoginStore
import com.taxi.core.backend.V39BackendException
import com.chris.mingalarpar.core.backend.V39BackendSession
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.core.backend.V39Session
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.taxi.core.repository.ActiveUserPresenceRepository
import com.chris.mingalarpar.repository.UserIdAllocator
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.utils.hashPasscode
import io.appwrite.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Authentication is server-owned for every role. Account documents never contain login proofs. */
class AuthViewModel : ViewModel() {

    @VisibleForTesting
    internal data class TestHooks(
        val prefs: () -> SharedPreferences,
        val deviceId: () -> String,
        val loadAccount: suspend (session: V39Session, phone: String) -> UserAccount,
        val loadProfile: suspend (account: UserAccount) -> DriverProfile? = { null },
        val onSessionReady: (String) -> Unit = {},
        val onClearSession: () -> Unit = {},
        val onPresenceStart: () -> Unit = {},
        val onSyncFcm: (String) -> Unit = {}
    )

    companion object {
        @VisibleForTesting
        @Volatile
        internal var testHooksForTest: TestHooks? = null
    }

    private val loginAttempt = java.util.concurrent.atomic.AtomicLong()
    private val restoreMutex = Mutex()
    private val _currentUserAccount = MutableStateFlow<UserAccount?>(null)
    val currentUserAccount = _currentUserAccount.asStateFlow()
    private val _currentPhone = MutableStateFlow("")
    val currentPhone = _currentPhone.asStateFlow()
    private val _currentProfile = MutableStateFlow<DriverProfile?>(null)
    val currentProfile = _currentProfile.asStateFlow()
    private val _signInRequired = MutableStateFlow<String?>(null)
    val signInRequired: StateFlow<String?> = _signInRequired.asStateFlow()
    fun consumeSignInRequired() { _signInRequired.value = null }

    // Non-blocking offline/reconnecting banner while stored session restore failed transiently.
    private val _reconnectingBanner = MutableStateFlow(false)
    val reconnectingBanner: StateFlow<Boolean> = _reconnectingBanner.asStateFlow()

    // Persisted across forced hard-reject logout so LOGIN displays the clear reason banner.
    private val _loginBannerReason = MutableStateFlow<String?>(null)
    val loginBannerReason: StateFlow<String?> = _loginBannerReason.asStateFlow()
    fun setLoginBannerReason(reason: String?) {
        _loginBannerReason.value = reason?.trim()?.takeIf { it.isNotBlank() }
    }
    fun clearLoginBannerReason() { _loginBannerReason.value = null }

    private val prefs: SharedPreferences
        get() = testHooksForTest?.prefs?.invoke()
            ?: AppwriteClient.appContext.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)

    private fun resolveDeviceId(): String =
        testHooksForTest?.deviceId?.invoke()
            ?: DeviceIdentityStore.getOrCreate(AppwriteClient.appContext)

    /** Startup must await this result before selecting a privileged route. Never trust cached role. */
    suspend fun restoreUser(phone: String, deviceId: String): UserAccount? = withContext(Dispatchers.IO) {
        restoreMutex.withLock {
            val cleanPhone = phone.trim()
            val resolvedDeviceId = deviceId.trim().ifBlank { resolveDeviceId() }
            val alreadyLoaded = _currentUserAccount.value
            if (alreadyLoaded != null &&
                alreadyLoaded.phone == cleanPhone &&
                SessionEventGate.isActive()
            ) {
                _reconnectingBanner.value = false
                return@withLock alreadyLoaded
            }

            loginAttempt.incrementAndGet()
            val (login, generation) = synchronized(SessionEventGate) {
                val saved = SecureLoginStore.read(cleanPhone)?.takeIf { it.phone == cleanPhone } ?: run {
                    if (!SessionEventGate.isActive()) {
                        _reconnectingBanner.value = false
                        _signInRequired.value = "လုံခြုံရေးအတွက် တစ်ကြိမ် ပြန်လည် Login ဝင်ပေးပါ။"
                    }
                    return@withLock null
                }
                saved to SessionEventGate.generation()
            }
            try {
                authenticate(cleanPhone, login.proof, resolvedDeviceId, generation, false, login.startedAt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                synchronized(SessionEventGate) {
                    if (SessionEventGate.generation() == generation &&
                        error is V39BackendException && error.code in setOf("AUTH_FAILED", "ACCOUNT_BANNED", "DEVICE_MISMATCH")
                    ) {
                        SecureLoginStore.clear()
                        _reconnectingBanner.value = false
                        _signInRequired.value = when (error.code) {
                            "AUTH_FAILED" -> "Passcode ပြောင်းထားပါသဖြင့် ပြန်လည် Login ဝင်ပေးပါ။"
                            "ACCOUNT_BANNED" -> error.message?.takeIf { it.isNotBlank() }
                                ?: "သင့်အကောင့်ကို ပိတ်ထားပါသဖြင့် ပြန်လည် Login ဝင်ပေးပါ။"
                            else -> "အခြား ဖုန်းတစ်လုံးမှ သင့်အကောင့်ကို ဝင်ရောက်သွားပါသဖြင့် ပြန်လည် Login ဝင်ပေးပါ။"
                        }
                    } else if (!SessionEventGate.isActive()) {
                        _reconnectingBanner.value = true
                    }
                }
                // Transient network/offline errors leave SecureLoginStore intact and signInRequired == null
                // so process-death restoration does not kick the user out to LOGIN.
                null
            }
        }
    }

    /** Kept for profile-save callers; never does phone-only authentication. */
    fun loginUser(phone: String, deviceId: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) { restoreUser(phone, deviceId) }
    }

    fun loginUser(phone: String, pass: String, deviceId: String, onResult: (Boolean, UserAccount?, String?) -> Unit) {
        val attempt = loginAttempt.incrementAndGet()
        val generation = SessionEventGate.generation()
        viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                val account = authenticate(phone, hashPasscode(pass.trim()), deviceId, generation, true)
                val epoch = SessionEventGate.snapshot()?.epoch ?: return@launch
                withContext(Dispatchers.Main) {
                    if (loginAttempt.get() == attempt) SessionEventGate.runIfCurrent(epoch) { onResult(true, account, null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    if (loginAttempt.get() == attempt && !SessionEventGate.isActive())
                        onResult(false, null, error.message ?: "Login မအောင်မြင်ပါ။")
                }
            }
        }
    }

    private suspend fun authenticate(phone: String, proof: String, deviceId: String,
        expectedGeneration: String, takeover: Boolean, restoredStartedAt: Long? = null): UserAccount {
        val session = V39BackendSession.authenticateAndInstall(
            phone = phone.trim(), passcodeProof = proof, deviceId = deviceId,
            allowDeviceTakeover = takeover, expectedLoginGeneration = expectedGeneration,
            restoredStartedAt = restoredStartedAt
        )
        val epoch = session.localSessionEpoch
        try {
            SessionEventGate.requireCurrent(epoch)
            val hooks = testHooksForTest
            val account = if (hooks != null) {
                hooks.loadAccount(session, phone.trim())
            } else {
                val document = AppwriteClient.databases.getDocument(
                    AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS, session.accountDocumentId
                )
                accountFrom(document.id, document.data)
            }
            SessionEventGate.requireCurrent(epoch)
            check(account.phone == phone.trim() && account.userId == session.userId &&
                account.role.equals(session.role, true)) { "Authenticated identity changed. Login ပြန်ဝင်ပါ။" }
            val profile = if (account.role.equals("Customer", true)) null else if (hooks != null) {
                hooks.loadProfile(account)
            } else {
                val profiles = AppwriteClient.databases.listDocuments(
                    AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS,
                    listOf(Query.equal("phone", account.phone), Query.limit(1))
                )
                SessionEventGate.requireCurrent(epoch)
                profiles.documents.firstOrNull()?.data?.let { data ->
                    DriverProfile(
                        phone = account.phone, name = data["name"]?.toString().orEmpty(),
                        licenseNo = data["licenseNo"]?.toString().orEmpty(), carType = data["carType"]?.toString().orEmpty(),
                        carNo = data["carNo"]?.toString().orEmpty(), township = data["township"]?.toString().orEmpty(),
                        hasCng = data["hasCng"] == true,
                        profilePicBase64 = data["profileImageUrl"]?.toString().orEmpty().ifBlank {
                            data["profilePicBase64"]?.toString().orEmpty()
                        }, vehicleClass = data["vehicleClass"]?.toString().orEmpty()
                    )
                } ?: if (isStaffRole(account.role)) DriverProfile(phone = account.phone, name = account.driverName) else null
            }
            check(SessionEventGate.runIfCurrent(epoch) {
                BackendSessionRestorer.clearBackoff()
                SecureLoginStore.save(account.phone, proof, SessionEventGate.snapshot()?.startedAt)
                persistIdentity(account, deviceId)
                _signInRequired.value = null
                _reconnectingBanner.value = false
                _loginBannerReason.value = null
                _currentUserAccount.value = account
                _currentPhone.value = account.phone
                _currentProfile.value = profile
                val sessionIdentity = account.userId.ifBlank { account.phone }
                if (hooks != null) hooks.onSessionReady(sessionIdentity)
                else AppSyncCoordinator.markSessionReady(sessionIdentity)
            }) { "Login was cancelled" }
            if (!account.role.equals("Customer", true)) {
                if (hooks != null) {
                    hooks.onPresenceStart()
                } else {
                    ActiveUserPresenceRepository.ensureStarted()
                    ActiveUserPresenceRepository.refreshNow()
                }
            }
            if (hooks != null) hooks.onSyncFcm(account.phone) else updateFcmToken(account.phone)
            return account
        } catch (error: Exception) {
            // Revoke only this failed installation, never a newer account's session.
            val hooks = testHooksForTest
            val detached = synchronized(SessionEventGate) {
                if (SessionEventGate.isCurrent(epoch)) {
                    SessionEventGate.close()
                    _currentUserAccount.value = null
                    _currentPhone.value = ""
                    _currentProfile.value = null
                    if (hooks != null) hooks.onClearSession() else AppSyncCoordinator.clearSessionIdentity()
                    V39BackendSession.beginLogout()
                } else null
            }
            if (hooks == null) {
                AppCoroutineScopes.application.launch(Dispatchers.IO) { V39BackendSession.logout(detached) }
            }
            throw error
        }
    }

    private fun accountFrom(id: String, data: Map<String, Any>): UserAccount = UserAccount(
        objectId = id, phone = data["phone"]?.toString().orEmpty(), role = data["role"]?.toString().orEmpty(),
        // Do not put passcode/proof in public StateFlow or UI models.
        passcode = "", firstLogin = data["firstLogin"] as? Boolean ?: false,
        userId = data["userId"]?.toString().orEmpty(),
        balance = (data["balance"] as? Number)?.toInt() ?: 0,
        cashWallet = (data["balance"] as? Number)?.toInt() ?: 0,
        driverName = data["driverName"]?.toString().orEmpty().ifBlank { data["name"]?.toString().orEmpty() },
        bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0,
        coinBalance = (data["coinBalance"] as? Number)?.toInt() ?: 0,
        customerTripBalance = (data["customerTripBalance"] as? Number)?.toInt() ?: 0,
        vehicleClass = data["vehicleClass"]?.toString().orEmpty()
    )

    private fun persistIdentity(account: UserAccount, deviceId: String = "") {
        val resolvedDeviceId = deviceId.trim().ifBlank { resolveDeviceId() }
        prefs.edit()
            .putString("LOGGED_IN_PHONE", account.phone)
            .putString("LOGGED_IN_USER_ID", account.userId)
            .putString("USER_ROLE", account.role)
            .putBoolean("CALLME_CUSTOMER_MODE", account.role.equals("Customer", true))
            .putString("CALLME_CUSTOMER_NAME", account.driverName)
            .remove("CALLME_CUSTOMER_PASSCODE_PROOF")
            .putString("DEVICE_ID", resolvedDeviceId)
            .putString("CALLME_CUSTOMER_DEVICE_ID", resolvedDeviceId)
            .commit()
    }

    fun updateCustomerProfileDisplay(userId: String, name: String) {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val account = _currentUserAccount.value ?: return
        if (!account.role.equals("Customer", true) || account.userId != userId) return
        SessionEventGate.runIfCurrent(epoch) {
            _currentUserAccount.value = account.copy(driverName = name)
            persistIdentity(account.copy(driverName = name))
        }
    }

    fun changePassword(phone: String, newPassword: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return onError("Login ပြန်ဝင်ပါ။")
        val operationKey = V39BusinessApi.operationKey("passcode-change")
        viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                val saved = SecureLoginStore.read(phone.trim())?.takeIf { it.phone == phone.trim() } ?: error("Login ပြန်ဝင်ပါ။")
                require(newPassword.trim().length in 6..64) { "Passcode သည် အနည်းဆုံး ဂဏန်း ၆ လုံး ဖြစ်ရပါမည်။" }
                val newProof = hashPasscode(newPassword.trim())
                V39BusinessApi.call("ACCOUNT_PASSCODE_CHANGE", JSONObject()
                    .put("oldPasscodeProof", saved.proof).put("newPasscodeProof", newProof)
                    .put("operationKey", operationKey), expectedSessionEpoch = epoch)
                SessionEventGate.requireCurrent(epoch)
                SecureLoginStore.save(phone.trim(), newProof)
                V39BackendSession.updatePasscodeProof(newProof)
                V39BackendSession.requireToken()
                SessionEventGate.requireCurrent(epoch)
                _currentUserAccount.value = _currentUserAccount.value?.copy(firstLogin = false)
                withContext(Dispatchers.Main) { SessionEventGate.runIfCurrent(epoch) { onSuccess() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    SessionEventGate.runIfCurrent(epoch) { onError(error.message ?: "Passcode မပြောင်းနိုင်ပါ။") }
                }
            }
        }
    }

    fun refreshCurrentAccount(onComplete: (() -> Unit)? = null) {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val account = _currentUserAccount.value ?: return
        viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                val document = AppwriteClient.databases.getDocument(
                    AppwriteClient.DATABASE_ID, AppwriteClient.COL_USERS, account.objectId)
                SessionEventGate.runIfCurrent(epoch) { _currentUserAccount.value = accountFrom(document.id, document.data) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Preserve last known display on a transient failure, never synthesize an identity.
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    SessionEventGate.runIfCurrent(epoch) { onComplete?.invoke() }
                }
            }
        }
    }

    private fun updateFcmToken(phone: String) {
        com.chris.mingalarpar.utils.FcmTokenSync.sync(AppwriteClient.appContext, phone)
    }

    fun logoutUser(preserveLoginBannerReason: Boolean = false, onComplete: () -> Unit) {
        loginAttempt.incrementAndGet()
        val detached = synchronized(SessionEventGate) {
            SessionEventGate.close()
            val old = V39BackendSession.beginLogout()
            BackendSessionRestorer.clearBackoff()
            runCatching { SecureLoginStore.clear() }
            old
        }
        val hooks = testHooksForTest
        if (hooks != null) {
            hooks.onClearSession()
        } else {
            com.chris.mingalarpar.utils.SessionLogoutCleanup.run()
            ActiveUserPresenceRepository.clearLocal()
            AppCoroutineScopes.application.launch(Dispatchers.IO) {
                V39BackendSession.logout(detached)
            }
            AppSyncCoordinator.clearSessionIdentity()
        }
        _signInRequired.value = null
        _reconnectingBanner.value = false
        if (!preserveLoginBannerReason) {
            _loginBannerReason.value = null
        }
        _currentUserAccount.value = null
        _currentPhone.value = ""
        _currentProfile.value = null
        onComplete()
    }

    suspend fun generateNextUserId(): String = withContext(Dispatchers.IO) { UserIdAllocator.nextUserId() }
    private fun isStaffRole(role: String) = role.replace(" ", "").replace("_", "").lowercase() in
        setOf("superadmin", "admin", "monitor")
}
