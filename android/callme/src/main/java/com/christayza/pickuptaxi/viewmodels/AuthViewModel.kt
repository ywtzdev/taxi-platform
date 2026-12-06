package com.christayza.pickuptaxi.viewmodels

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.christayza.pickuptaxi.core.backend.BackendSessionRestorer
import com.christayza.pickuptaxi.core.backend.DeviceIdentityStore
import com.christayza.pickuptaxi.core.backend.SecureLoginStore
import com.christayza.pickuptaxi.core.backend.V39BackendSession
import com.christayza.pickuptaxi.core.backend.V39Session
import com.christayza.pickuptaxi.repository.UserIdAllocator
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.utils.hashPasscode
import com.taxi.core.backend.V39BackendException
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.UserAccount
import com.taxi.core.repository.ActiveUserPresenceRepository
import io.appwrite.Query
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Authentication is server-owned for every role via V39BackendSession.authenticateAndInstall. */
class AuthViewModel : ViewModel() {

    @VisibleForTesting
    internal data class TestHooks(
        val prefs: () -> SharedPreferences,
        val deviceId: () -> String,
        val loadStaffAccount: suspend (session: V39Session, phone: String) -> UserAccount,
        val loadDriverProfile: suspend (account: UserAccount) -> DriverProfile? = { null },
        val onSessionReady: (String) -> Unit = {},
        val onClearSession: () -> Unit = {},
        val onPresenceStart: () -> Unit = {},
        val onSyncFcm: (String) -> Unit = {}
    )

    companion object {
        internal val HARD_LOGIN_ERROR_CODES = setOf("AUTH_FAILED", "ACCOUNT_BANNED", "DEVICE_MISMATCH")

        @VisibleForTesting
        @Volatile
        internal var testHooksForTest: TestHooks? = null
    }

    private val loginAttempt = AtomicLong()
    private val restoreMutex = Mutex()

    private val _currentUserAccount = MutableStateFlow<UserAccount?>(null)
    val currentUserAccount: StateFlow<UserAccount?> = _currentUserAccount.asStateFlow()

    private val _currentPhone = MutableStateFlow("")
    val currentPhone: StateFlow<String> = _currentPhone.asStateFlow()

    private val _currentProfile = MutableStateFlow<DriverProfile?>(null)
    val currentProfile: StateFlow<DriverProfile?> = _currentProfile.asStateFlow()

    // Non-null only when the server explicitly rejects the stored login (or no proof exists).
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

    private fun prefs(): SharedPreferences =
        testHooksForTest?.prefs?.invoke()
            ?: AppwriteClient.appContext.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)

    private fun resolveDeviceId(): String =
        testHooksForTest?.deviceId?.invoke()
            ?: DeviceIdentityStore.getOrCreate(AppwriteClient.appContext)

    /** Restores an existing stored login against the server without trusting cached role/prefs. */
    suspend fun restoreUser(phone: String, deviceId: String): UserAccount? = withContext(Dispatchers.IO) {
        restoreMutex.withLock {
            val cleanPhone = phone.trim()
            if (cleanPhone.isBlank()) return@withLock null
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
                authenticate(cleanPhone, login.proof, resolvedDeviceId, generation, takeover = false, restoredStartedAt = login.startedAt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                synchronized(SessionEventGate) {
                    if (SessionEventGate.generation() == generation &&
                        error is V39BackendException && error.code in HARD_LOGIN_ERROR_CODES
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
                // Transient network/5xx errors leave SecureLoginStore intact and signInRequired == null
                // so process-death restoration or brief outages do not kick the user out to LOGIN.
                null
            }
        }
    }

    /** Kept for profile-save and UI callers; never does phone-only authentication. */
    fun loginUser(phone: String, deviceId: String) {
        viewModelScope.launch(AppCoroutineScopes.guard) { restoreUser(phone, deviceId) }
    }

    fun loginUser(phone: String, pass: String, deviceId: String, onResult: (Boolean, UserAccount?, String?) -> Unit) {
        val attempt = loginAttempt.incrementAndGet()
        val generation = SessionEventGate.generation()
        val cleanPhone = phone.trim()
        val cleanPass = pass.trim()
        viewModelScope.launch(Dispatchers.IO + AppCoroutineScopes.guard) {
            try {
                // Older Call Me staff accounts may still hold an unhashed passcode on the server;
                // try the standard hashed proof first, then fall back to raw passcode only on AUTH_FAILED.
                val candidateProofs = listOf(hashPasscode(cleanPass), cleanPass)
                    .filter { it.isNotBlank() }
                    .distinct()
                var authenticated: UserAccount? = null
                var lastAuthFailed = false
                for (proof in candidateProofs) {
                    try {
                        authenticated = authenticate(
                            phone = cleanPhone,
                            proof = proof,
                            deviceId = deviceId,
                            expectedGeneration = generation,
                            takeover = true
                        )
                        break
                    } catch (error: V39BackendException) {
                        if (error.code == "AUTH_FAILED") {
                            lastAuthFailed = true
                            continue
                        }
                        throw error
                    }
                }
                val account = authenticated
                if (account == null && lastAuthFailed) {
                    withContext(Dispatchers.Main) {
                        if (loginAttempt.get() == attempt && !SessionEventGate.isActive()) {
                            onResult(false, null, "ဖုန်းနံပါတ် သို့မဟုတ် Passcode မမှန်ပါ။")
                        }
                    }
                    return@launch
                }
                val epoch = SessionEventGate.snapshot()?.epoch ?: return@launch
                withContext(Dispatchers.Main) {
                    if (loginAttempt.get() == attempt && account != null) {
                        SessionEventGate.runIfCurrent(epoch) { onResult(true, account, null) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    if (loginAttempt.get() == attempt && !SessionEventGate.isActive()) {
                        onResult(false, null, error.message ?: "Login မအောင်မြင်ပါ။")
                    }
                }
            }
        }
    }

    private suspend fun authenticate(
        phone: String,
        proof: String,
        deviceId: String,
        expectedGeneration: String,
        takeover: Boolean,
        restoredStartedAt: Long? = null
    ): UserAccount {
        val cleanPhone = phone.trim()
        val session = V39BackendSession.authenticateAndInstall(
            phone = cleanPhone,
            passcodeProof = proof,
            deviceId = deviceId,
            allowDeviceTakeover = takeover,
            expectedLoginGeneration = expectedGeneration,
            restoredStartedAt = restoredStartedAt
        )
        val epoch = session.localSessionEpoch
        try {
            SessionEventGate.requireCurrent(epoch)
            val hooks = testHooksForTest
            val account: UserAccount
            val profile: DriverProfile?
            if (session.role.equals("Customer", ignoreCase = true)) {
                // Canonical Call Me Customers live in the Customer collection, not UserAccount.
                account = UserAccount(
                    objectId = session.accountDocumentId,
                    phone = cleanPhone,
                    passcode = "",
                    role = "Customer",
                    firstLogin = false,
                    userId = session.userId.ifBlank { cleanPhone },
                    balance = 0,
                    cashWallet = 0,
                    driverName = session.name.ifBlank { "Customer" },
                    bannedUntil = 0L
                )
                profile = null
            } else {
                account = if (hooks != null) {
                    hooks.loadStaffAccount(session, cleanPhone)
                } else {
                    val document = AppwriteClient.databases.getDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_USERS,
                        documentId = session.accountDocumentId
                    )
                    accountFrom(document.id, document.data, cleanPhone)
                }
                SessionEventGate.requireCurrent(epoch)
                check(
                    account.phone == cleanPhone &&
                        account.userId == session.userId &&
                        account.role.equals(session.role, ignoreCase = true)
                ) { "Authenticated identity changed. Login ပြန်ဝင်ပါ။" }
                profile = if (hooks != null) {
                    hooks.loadDriverProfile(account)
                } else {
                    fetchDriverProfile(account)
                }
                SessionEventGate.requireCurrent(epoch)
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
                if (hooks != null) {
                    hooks.onSessionReady(sessionIdentity)
                } else {
                    AppSyncCoordinator.markSessionReady(sessionIdentity)
                }
            }) { "Login was cancelled" }

            if (!account.role.equals("Customer", ignoreCase = true)) {
                if (hooks != null) {
                    hooks.onPresenceStart()
                } else {
                    ActiveUserPresenceRepository.ensureStarted()
                    ActiveUserPresenceRepository.refreshNow()
                }
            }
            if (hooks != null) {
                hooks.onSyncFcm(account.phone)
            } else {
                updateFcmToken(account.objectId, "")
            }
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
                    if (hooks != null) {
                        hooks.onClearSession()
                    } else {
                        AppSyncCoordinator.clearSessionIdentity()
                    }
                    V39BackendSession.detachForLogout()
                } else null
            }
            if (!detached.isNullOrBlank()) {
                AppCoroutineScopes.application.launch(Dispatchers.IO) {
                    V39BackendSession.revokeDetached(detached)
                }
            }
            throw error
        }
    }

    private suspend fun fetchDriverProfile(account: UserAccount): DriverProfile? {
        val pQuery = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_DRIVERS,
            queries = listOf(Query.equal("phone", account.phone), Query.limit(1))
        )
        return pQuery.documents.firstOrNull()?.data?.let { data ->
            var base64Str = data["profilePicBase64"] as? String ?: ""
            if (base64Str.isEmpty()) {
                base64Str = data["profileImageUrl"] as? String ?: ""
            }
            DriverProfile(
                phone = data["phone"] as? String ?: "",
                name = data["name"] as? String ?: "",
                licenseNo = data["licenseNo"] as? String ?: "",
                carType = data["carType"] as? String ?: "",
                carNo = data["carNo"] as? String ?: "",
                township = data["township"] as? String ?: "",
                hasCng = data["hasCng"] as? Boolean ?: false,
                profilePicBase64 = base64Str
            )
        } ?: if (isStaffRole(account.role)) {
            DriverProfile(
                phone = account.phone,
                name = account.driverName.ifBlank { account.role }
            )
        } else {
            null
        }
    }

    private fun accountFrom(id: String, data: Map<String, Any>, fallbackPhone: String): UserAccount {
        val normalizedPhone = (data["phone"] as? String)?.trim().orEmpty().ifBlank { fallbackPhone }
        return UserAccount(
            objectId = id,
            phone = normalizedPhone,
            // Do not put passcode/proof in public StateFlow or UI models.
            passcode = "",
            role = data["role"]?.toString()?.trim().orEmpty().ifBlank { "Driver" },
            firstLogin = data["firstLogin"] as? Boolean ?: false,
            userId = data["userId"]?.toString()?.trim().orEmpty().ifBlank { normalizedPhone },
            balance = (data["balance"] as? Number)?.toInt() ?: 0,
            bannedUntil = (data["bannedUntil"] as? Number)?.toLong() ?: 0L,
            cashWallet = (data["cashWallet"] as? Number)?.toInt() ?: 0,
            driverName = data["driverName"]?.toString().orEmpty()
                .ifBlank { data["name"]?.toString().orEmpty() }
        )
    }

    private fun persistIdentity(account: UserAccount, deviceId: String = "") {
        val resolvedDeviceId = deviceId.trim().ifBlank { resolveDeviceId() }
        val isCustomer = account.role.equals("Customer", ignoreCase = true)
        // Do not remove legacy plaintext proof keys here (rollback safety in H1b).
        prefs().edit()
            .putString("LOGGED_IN_PHONE", account.phone)
            .putString("LOGGED_IN_USER_ID", account.userId)
            .putString("USER_ROLE", account.role)
            .putBoolean("CALLME_CUSTOMER_MODE", isCustomer)
            .putString("CALLME_CUSTOMER_NAME", if (isCustomer) account.driverName.ifBlank { "Customer" } else account.driverName)
            .putString("DEVICE_ID", resolvedDeviceId)
            .putString("CALLME_CUSTOMER_DEVICE_ID", resolvedDeviceId)
            .commit()
    }

    fun updateCustomerProfileDisplay(userId: String, name: String) {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val current = _currentUserAccount.value ?: return
        if (!current.role.equals("Customer", true) || current.userId != userId) return
        SessionEventGate.runIfCurrent(epoch) {
            val updated = current.copy(driverName = name)
            _currentUserAccount.value = updated
            persistIdentity(updated)
        }
    }

    fun changePassword(phone: String, newPassword: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO + AppCoroutineScopes.guard) {
            try {
                val cleanPhone = phone.trim()
                val query = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(Query.equal("phone", cleanPhone), Query.limit(1))
                )
                if (query.documents.isNotEmpty()) {
                    val obj = query.documents.first()
                    val hashedNewPass = hashPasscode(newPassword.trim())

                    AppwriteClient.databases.updateDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_USERS,
                        documentId = obj.id,
                        data = mapOf(
                            "passcode" to hashedNewPass,
                            "firstLogin" to false
                        )
                    )

                    _currentUserAccount.value = _currentUserAccount.value?.copy(firstLogin = false)
                    SecureLoginStore.save(cleanPhone, hashedNewPass)
                    V39BackendSession.updatePasscodeProof(hashedNewPass)
                    withContext(Dispatchers.Main) { onSuccess() }
                } else {
                    withContext(Dispatchers.Main) { onError("အကောင့် ရှာမတွေ့ပါ။") }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: "Error changing password") }
            }
        }
    }

    fun refreshCurrentAccount(onComplete: (() -> Unit)? = null) {
        if (_currentUserAccount.value?.role.equals("Customer", ignoreCase = true)) {
            onComplete?.invoke()
            return
        }

        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val phone = _currentPhone.value.trim()
        if (phone.isBlank()) {
            onComplete?.invoke()
            return
        }
        viewModelScope.launch(Dispatchers.IO + AppCoroutineScopes.guard) {
            runCatching {
                val query = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(Query.equal("phone", phone), Query.limit(1))
                )
                val document = query.documents.firstOrNull() ?: return@runCatching
                if (!SessionEventGate.isCurrent(epoch)) return@runCatching
                val current = _currentUserAccount.value ?: return@runCatching
                if (current.phone != phone) return@runCatching
                _currentUserAccount.value = current.copy(
                    objectId = document.id,
                    balance = (document.data["balance"] as? Number)?.toInt() ?: current.balance,
                    cashWallet = (document.data["cashWallet"] as? Number)?.toInt() ?: current.cashWallet,
                    role = document.data["role"]?.toString()?.ifBlank { current.role } ?: current.role,
                    driverName = document.data["driverName"]?.toString()?.ifBlank { current.driverName } ?: current.driverName
                )
            }
            withContext(Dispatchers.Main) { onComplete?.invoke() }
        }
    }

    private fun updateFcmToken(
        accountDocumentId: String,
        @Suppress("UNUSED_PARAMETER") currentServerToken: String
    ) {
        if (accountDocumentId.isBlank()) return
        val phone = SessionEventGate.snapshot()?.phone
            ?: _currentPhone.value.trim()
        if (phone.isNotBlank()) {
            com.christayza.pickuptaxi.utils.FcmTokenSync.sync(AppwriteClient.appContext, phone)
        }
    }

    fun logoutUser(preserveLoginBannerReason: Boolean = false, onComplete: () -> Unit) {
        loginAttempt.incrementAndGet()
        // Local closure never waits for network.
        val detachedToken = synchronized(SessionEventGate) {
            SessionEventGate.close()
            val old = V39BackendSession.detachForLogout()
            BackendSessionRestorer.clearBackoff()
            runCatching { SecureLoginStore.clear() }
            old
        }
        val hooks = testHooksForTest
        if (hooks != null) {
            hooks.onClearSession()
        } else {
            com.christayza.pickuptaxi.utils.SessionLogoutCleanup.run()
            ActiveUserPresenceRepository.clearLocal()
            AppCoroutineScopes.application.launch(Dispatchers.IO) {
                V39BackendSession.revokeDetached(detachedToken)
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

    suspend fun generateNextUserId(): String = withContext(Dispatchers.IO) {
        UserIdAllocator.nextUserId()
    }

    private fun isStaffRole(role: String): Boolean =
        role.replace(" ", "").replace("_", "").lowercase() in
            setOf("superadmin", "admin", "monitor")
}
