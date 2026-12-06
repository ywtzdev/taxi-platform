package com.christayza.pickuptaxi.core.backend

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import java.util.UUID

/**
 * Persistent per-install device identifier stored outside CallMeTaxiPrefs so
 * logout clears and async SharedPreferences.apply() flushes can never mutate DEVICE_ID
 * and cause false DEVICE_MISMATCH logouts on the same physical phone.
 */
object DeviceIdentityStore {
    internal const val IDENTITY_PREFS = "callme_device_identity_v1"
    internal const val LEGACY_PREFS = "CallMeTaxiPrefs"
    internal const val KEY_DEVICE_ID = "DEVICE_ID"
    internal const val KEY_CUSTOMER_DEVICE_ID = "CALLME_CUSTOMER_DEVICE_ID"

    @VisibleForTesting
    @Volatile
    internal var prefsOverrideForTest: ((String) -> SharedPreferences)? = null

    @Synchronized
    fun getOrCreate(context: Context): String {
        val override = prefsOverrideForTest
        val identityPrefs = override?.invoke(IDENTITY_PREFS)
            ?: context.applicationContext.getSharedPreferences(IDENTITY_PREFS, Context.MODE_PRIVATE)
        val legacyPrefs = override?.invoke(LEGACY_PREFS)
            ?: context.applicationContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        return resolveOrCreate(identityPrefs, legacyPrefs)
    }

    @VisibleForTesting
    @Synchronized
    internal fun getOrCreateForTest(
        identityPrefs: SharedPreferences,
        legacyPrefs: SharedPreferences,
        generator: () -> String = { UUID.randomUUID().toString() }
    ): String = resolveOrCreate(identityPrefs, legacyPrefs, generator)

    private fun resolveOrCreate(
        identityPrefs: SharedPreferences,
        legacyPrefs: SharedPreferences,
        generator: () -> String = { UUID.randomUUID().toString() }
    ): String {
        val dedicated = identityPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        val isCustomerMode = legacyPrefs.getBoolean("CALLME_CUSTOMER_MODE", false) ||
            legacyPrefs.getString("USER_ROLE", "").orEmpty().trim().equals("Customer", ignoreCase = true)
        val legacy = if (isCustomerMode) {
            legacyPrefs.getString(KEY_CUSTOMER_DEVICE_ID, "").orEmpty().trim()
                .ifBlank { legacyPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim() }
        } else {
            legacyPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
                .ifBlank { legacyPrefs.getString(KEY_CUSTOMER_DEVICE_ID, "").orEmpty().trim() }
        }

        val resolved = dedicated.ifBlank { legacy }.ifBlank { generator().trim() }

        if (identityPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim() != resolved) {
            identityPrefs.edit().putString(KEY_DEVICE_ID, resolved).commit()
        }
        if (legacyPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim() != resolved ||
            legacyPrefs.getString(KEY_CUSTOMER_DEVICE_ID, "").orEmpty().trim() != resolved
        ) {
            legacyPrefs.edit()
                .putString(KEY_DEVICE_ID, resolved)
                .putString(KEY_CUSTOMER_DEVICE_ID, resolved)
                .commit()
        }
        return resolved
    }
}
