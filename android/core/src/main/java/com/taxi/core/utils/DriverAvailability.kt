package com.taxi.core.utils

import android.content.Context

/** Single source of truth for the Driver Mode offline switch. */
object DriverAvailability {
    private val prefsName: String
        get() = com.taxi.core.brand.Brand.config.prefsFile
    const val OFFLINE_KEY = "OFFLINE_MODE"
    private const val LEGACY_OWNER_KEY = "OFFLINE_MODE_OWNER_V1"
    private const val SCOPED_PREFIX = "OFFLINE_MODE_ACCOUNT_V1_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private fun normalizedOwner(owner: String): String = owner.trim()
    private fun scopedKey(owner: String): String = SCOPED_PREFIX + normalizedOwner(owner)

    /** Legacy/global compatibility read for old callers. */
    fun isOffline(context: Context): Boolean = prefs(context).getBoolean(OFFLINE_KEY, false)

    /** Legacy/global compatibility write for old callers. */
    fun setOffline(context: Context, offline: Boolean) {
        prefs(context).edit().putBoolean(OFFLINE_KEY, offline).apply()
    }

    /**
     * Account-isolated Driver Mode. A pre-upgrade global value is migrated to exactly
     * the first resolved account only; it can no longer bleed into a later login.
     */
    @Synchronized
    fun isOfflineFor(context: Context, owner: String): Boolean {
        val id = normalizedOwner(owner)
        if (id.isBlank()) return isOffline(context)
        val p = prefs(context)
        val key = scopedKey(id)
        if (p.contains(key)) return p.getBoolean(key, false)

        val legacyOwner = p.getString(LEGACY_OWNER_KEY, "").orEmpty()
        if (legacyOwner.isBlank()) {
            val legacy = p.getBoolean(OFFLINE_KEY, false)
            p.edit().putString(LEGACY_OWNER_KEY, id).putBoolean(key, legacy).apply()
            return legacy
        }
        return false
    }

    fun setOfflineFor(context: Context, owner: String, offline: Boolean) {
        val id = normalizedOwner(owner)
        if (id.isBlank()) {
            setOffline(context, offline)
            return
        }
        val p = prefs(context)
        p.edit()
            .putString(LEGACY_OWNER_KEY, p.getString(LEGACY_OWNER_KEY, "").orEmpty().ifBlank { id })
            .putBoolean(scopedKey(id), offline)
            .putBoolean(OFFLINE_KEY, offline) // compatibility mirror; scoped read remains authoritative
            .apply()
    }
}
