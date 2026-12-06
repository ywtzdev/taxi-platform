package com.taxi.core.brand

import androidx.annotation.RawRes
import androidx.annotation.VisibleForTesting
import com.taxi.core.backend.AppwritePort
import com.taxi.core.backend.BackendPort
import com.taxi.core.session.SessionPort
import com.taxi.core.sync.SyncPort

/**
 * Brand-specific user-facing texts whose exact wording differs between apps.
 */
data class BrandStrings(
    val insufficientWithdrawalBalance: String,
    val invalidWithdrawalPhoneNumber: String,
)

/**
 * App-supplied runtime ports installed once alongside [BrandConfig] in `TaxiApp.attachBaseContext()`.
 */
data class CorePorts(
    val session: SessionPort,
    val backend: BackendPort,
    val sync: SyncPort,
    val appwrite: AppwritePort,
)

/**
 * Brand-specific constants and business rules supplied by each application module.
 *
 * Installed once at process start in `TaxiApp.attachBaseContext()` via [Brand.install].
 * Every member has no default so each brand sets all values explicitly.
 */
interface BrandConfig {
    val brandId: String
    val displayName: String
    val notificationPublicTitle: String
    val prefsFile: String
    val syncPrefsFile: String
    val commissionWalletAttribute: String
    val cashWalletCreditPresets: List<Int>
    val appwriteEndpoint: String
    val appwriteProjectId: String
    val appwriteDatabaseId: String
    val appVersionName: String
    val appVersionCode: Int

    // Domain & routing rules
    val defaultRequestedVehicleClass: String
    val frozenIsDistinctStatus: Boolean
    val superAdminActsAsAdmin: Boolean
    val acceptRoleSuffixAliases: Boolean
    val customerHomeInRoleRouting: Boolean
    val walletScreenRoute: String
    val routesCustomerAccountCreated: Boolean

    // Notification channel display name, raw sounds, and action mapping
    val generalChannelName: String
    @get:RawRes val orderSoundRes: Int
    @get:RawRes val messageSoundRes: Int
    @get:RawRes val walletSoundRes: Int
    val registrationChannelForCustomerCreated: Boolean

    // UI & customer tracking presentation
    val rootSafeDrawingPadding: Boolean
    val customerCarMarkerRotationOffsetDeg: Float
    val customerCanCancelAfterAccept: Boolean

    // User-facing strings
    val strings: BrandStrings
}

/**
 * Process-wide holder for the active app's [BrandConfig] and [CorePorts].
 */
object Brand {
    @Volatile
    private var installed: BrandConfig? = null

    @Volatile
    private var installedPorts: CorePorts? = null

    /**
     * Installs [config] once for the process. Calling again with the exact same instance is a no-op;
     * calling again with a different object fails fast with [IllegalStateException].
     */
    fun install(config: BrandConfig) {
        synchronized(this) {
            val existing = installed
            if (existing != null) {
                check(existing === config) {
                    "Brand.install() already called with '${existing.brandId}'; cannot reinstall with a different BrandConfig ('${config.brandId}')."
                }
                return
            }
            installed = config
        }
    }

    /**
     * Installs [ports] once for the process. Calling again with the exact same instance is a no-op;
     * calling again with a different object fails fast with [IllegalStateException].
     */
    fun installPorts(ports: CorePorts) {
        synchronized(this) {
            val existing = installedPorts
            if (existing != null) {
                check(existing === ports) {
                    "Brand.installPorts() already called; cannot reinstall with a different CorePorts instance."
                }
                return
            }
            installedPorts = ports
        }
    }

    /** Returns the installed [BrandConfig] or throws a clear [IllegalStateException] if read before [install]. */
    val config: BrandConfig
        get() = installed ?: error(
            "Brand.config read before Brand.install(config) was called in TaxiApp.attachBaseContext()."
        )

    /** Returns the installed [CorePorts] or throws a clear [IllegalStateException] if read before [installPorts]. */
    val ports: CorePorts
        get() = installedPorts ?: error(
            "Brand.ports read before Brand.installPorts(ports) was called in TaxiApp.attachBaseContext()."
        )

    /** Clears the installed config and ports for JVM unit tests only. */
    @VisibleForTesting
    fun resetForTest() {
        synchronized(this) {
            installed = null
            installedPorts = null
        }
    }
}
