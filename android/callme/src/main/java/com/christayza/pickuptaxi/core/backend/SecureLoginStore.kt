package com.christayza.pickuptaxi.core.backend

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import com.christayza.pickuptaxi.utils.AppwriteClient
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/**
 * Durable login-proof storage backed by a dedicated private SharedPreferences file
 * (isolated from CallMeTaxiPrefs clears and OEM AndroidKeyStore resets) plus
 * Keystore-encrypted mirror and non-destructive upgrade migration from legacy plaintext keys.
 */
object SecureLoginStore {
    data class Login(val phone: String, val proof: String, val startedAt: Long)

    private const val ALIAS = "callme.vps.credentials.v1"
    internal const val PROOF_STORE_PREFS = "callme_login_proof_v2"
    internal const val KEYSTORE_PREFS = "callme_secure_vps"
    internal const val APP_PREFS = "CallMeTaxiPrefs"

    internal const val KEY_PHONE = "phone"
    internal const val KEY_PROOF = "proof"
    internal const val KEY_STARTED_AT = "started_at"

    internal const val FALLBACK_PHONE_KEY = "CALLME_SAVED_PROOF_PHONE"
    internal const val FALLBACK_PROOF_KEY = "CALLME_SAVED_PROOF"
    internal const val FALLBACK_STARTED_AT_KEY = "CALLME_SAVED_STARTED_AT"
    internal const val LEGACY_CUSTOMER_PROOF_KEY = "CALLME_CUSTOMER_PASSCODE_PROOF"
    internal const val LEGACY_STAFF_PROOF_KEY = "CALLME_STAFF_PASSCODE_PROOF"

    @VisibleForTesting
    @Volatile
    internal var prefsOverrideForTest: ((String) -> SharedPreferences)? = null

    @VisibleForTesting
    @Volatile
    internal var clockNowMsForTest: (() -> Long)? = null

    private fun nowMs(): Long = clockNowMsForTest?.invoke() ?: System.currentTimeMillis()

    private fun openPrefs(name: String): SharedPreferences =
        prefsOverrideForTest?.invoke(name)
            ?: AppwriteClient.appContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    private val proofPrefs get() = openPrefs(PROOF_STORE_PREFS)
    private val prefs get() = openPrefs(KEYSTORE_PREFS)
    private val appPrefs get() = openPrefs(APP_PREFS)

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
        }.generateKey()
    }

    @Synchronized
    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
            updateAAD(aad(name))
        }
        val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString(name, encoded).commit()) { "Unable to protect login credentials" }
    }

    @Synchronized
    fun get(name: String): String? = runCatching {
        val encoded = prefs.getString(name, null) ?: return null
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        require(data.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            updateAAD(aad(name))
        }
        String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
    }.getOrNull()

    private fun aad(name: String) =
        "${AppwriteClient.appContext.packageName}|${AppwriteClient.ENDPOINT}|$name".toByteArray(Charsets.UTF_8)

    @Synchronized
    fun save(phone: String, proof: String, startedAt: Long? = null) {
        val cleanPhone = phone.trim()
        val cleanProof = proof.trim()
        if (cleanPhone.isBlank() || cleanProof.isBlank()) return
        val previous = read(cleanPhone)?.takeIf { it.phone == cleanPhone }
        val timestamp = startedAt ?: previous?.startedAt ?: nowMs()

        // 1. Primary durable store (dedicated private prefs, committed synchronously, immune to Keystore resets).
        proofPrefs.edit()
            .putString(KEY_PHONE, cleanPhone)
            .putString(KEY_PROOF, cleanProof)
            .putLong(KEY_STARTED_AT, timestamp)
            .commit()

        // 2. Mirror in app prefs. Keep legacy plaintext keys untouched in this release for rollback safety.
        appPrefs.edit()
            .putString(FALLBACK_PHONE_KEY, cleanPhone)
            .putString(FALLBACK_PROOF_KEY, cleanProof)
            .putLong(FALLBACK_STARTED_AT_KEY, timestamp)
            .commit()

        // 3. Best-effort Keystore-encrypted mirror (never fails login if OEM Keystore glitches).
        runCatching {
            put("login", JSONObject().put("phone", cleanPhone).put("proof", cleanProof).put("startedAt", timestamp).toString())
        }
    }

    @Synchronized
    fun read(expectedPhone: String? = null): Login? {
        val targetPhone = expectedPhone?.trim().orEmpty().ifBlank {
            appPrefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
        }

        // 1. Check dedicated durable store first (fast, zero Keystore risk).
        val dedicatedPhone = proofPrefs.getString(KEY_PHONE, "").orEmpty().trim()
        val dedicatedProof = proofPrefs.getString(KEY_PROOF, "").orEmpty().trim()
        if (dedicatedPhone.isNotBlank() && dedicatedProof.isNotBlank() &&
            (targetPhone.isBlank() || dedicatedPhone == targetPhone)
        ) {
            val startedAt = proofPrefs.getLong(KEY_STARTED_AT, nowMs())
            return Login(dedicatedPhone, dedicatedProof, startedAt)
        }

        // 2. Migrate seamlessly from AndroidKeyStore mirror if present.
        val keystoreLogin = runCatching {
            val value = JSONObject(get("login") ?: return@runCatching null)
            Login(
                value.getString("phone").trim(),
                value.getString("proof").trim(),
                value.optLong("startedAt", nowMs())
            ).takeIf { it.phone.isNotBlank() && it.proof.isNotBlank() }
        }.getOrNull()
        if (keystoreLogin != null && (targetPhone.isBlank() || keystoreLogin.phone == targetPhone)) {
            persistDedicated(keystoreLogin)
            return keystoreLogin
        }

        // 3. Migrate seamlessly from CallMeTaxiPrefs fallback mirror.
        val fallbackPhone = appPrefs.getString(FALLBACK_PHONE_KEY, "").orEmpty().trim()
        val fallbackProof = appPrefs.getString(FALLBACK_PROOF_KEY, "").orEmpty().trim()
        if (fallbackPhone.isNotBlank() && fallbackProof.isNotBlank() &&
            (targetPhone.isBlank() || fallbackPhone == targetPhone)
        ) {
            val startedAt = appPrefs.getLong(FALLBACK_STARTED_AT_KEY, nowMs())
            val recovered = Login(fallbackPhone, fallbackProof, startedAt)
            persistDedicated(recovered)
            return recovered
        }

        // 4. Non-destructive upgrade migration from H1a / pre-H1b plaintext keys (copy only, never delete).
        if (targetPhone.isNotBlank()) {
            val isCustomerMode = appPrefs.getBoolean("CALLME_CUSTOMER_MODE", false) ||
                appPrefs.getString("USER_ROLE", "").orEmpty().trim().equals("Customer", ignoreCase = true)
            val legacyProof = if (isCustomerMode) {
                appPrefs.getString(LEGACY_CUSTOMER_PROOF_KEY, "").orEmpty().trim()
                    .ifBlank { appPrefs.getString(LEGACY_STAFF_PROOF_KEY, "").orEmpty().trim() }
            } else {
                appPrefs.getString(LEGACY_STAFF_PROOF_KEY, "").orEmpty().trim()
                    .ifBlank { appPrefs.getString(LEGACY_CUSTOMER_PROOF_KEY, "").orEmpty().trim() }
            }
            if (legacyProof.isNotBlank()) {
                val migrated = Login(targetPhone, legacyProof, nowMs())
                persistDedicated(migrated)
                return migrated
            }
        }

        return if (dedicatedPhone.isNotBlank() && dedicatedProof.isNotBlank() && expectedPhone.isNullOrBlank()) {
            Login(dedicatedPhone, dedicatedProof, proofPrefs.getLong(KEY_STARTED_AT, nowMs()))
        } else {
            keystoreLogin?.takeIf { expectedPhone.isNullOrBlank() }
        }
    }

    private fun persistDedicated(login: Login) {
        proofPrefs.edit()
            .putString(KEY_PHONE, login.phone)
            .putString(KEY_PROOF, login.proof)
            .putLong(KEY_STARTED_AT, login.startedAt)
            .commit()
    }

    @Synchronized
    fun clear() {
        proofPrefs.edit().clear().commit()
        prefs.edit().remove("login").commit()
        appPrefs.edit()
            .remove(FALLBACK_PHONE_KEY)
            .remove(FALLBACK_PROOF_KEY)
            .remove(FALLBACK_STARTED_AT_KEY)
            .remove(LEGACY_CUSTOMER_PROOF_KEY)
            .remove(LEGACY_STAFF_PROOF_KEY)
            .commit()
    }

    @VisibleForTesting
    @Synchronized
    internal fun resetForTest(
        prefsOverride: ((String) -> SharedPreferences)? = null,
        clockNowMs: (() -> Long)? = null
    ) {
        prefsOverrideForTest = prefsOverride
        clockNowMsForTest = clockNowMs
    }
}
