package com.chris.mingalarpar.core.backend

import android.content.Context
import java.util.UUID

/**
 * Persistent per-install device identifier stored outside MingalarParTaxiPrefs so
 * logout clears and async SharedPreferences.apply() flushes can never mutate DEVICE_ID
 * and cause false DEVICE_MISMATCH logouts on the same physical phone.
 */
object DeviceIdentityStore {
    private const val IDENTITY_PREFS = "mingalarpar_device_identity_v1"
    private const val LEGACY_PREFS = "MingalarParTaxiPrefs"
    private const val KEY_DEVICE_ID = "DEVICE_ID"
    private const val KEY_CUSTOMER_DEVICE_ID = "CALLME_CUSTOMER_DEVICE_ID"

    @Synchronized
    fun getOrCreate(context: Context): String {
        val app = context.applicationContext
        val identityPrefs = app.getSharedPreferences(IDENTITY_PREFS, Context.MODE_PRIVATE)
        val legacyPrefs = app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)

        val existing = identityPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
            .ifBlank { legacyPrefs.getString(KEY_DEVICE_ID, "").orEmpty().trim() }
            .ifBlank { legacyPrefs.getString(KEY_CUSTOMER_DEVICE_ID, "").orEmpty().trim() }

        val resolved = existing.ifBlank { UUID.randomUUID().toString() }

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
