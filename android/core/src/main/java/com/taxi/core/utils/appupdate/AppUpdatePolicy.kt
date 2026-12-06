package com.taxi.core.utils.appupdate

import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class PlayStoreTargets(
    val marketUri: String,
    val webUrl: String
)

data class PlayStoreLaunchAttempt(
    val uri: String,
    val targetPackage: String?
)

sealed class UpdateEvaluation {
    object UpToDate : UpdateEvaluation()
    data class Maintenance(val message: String) : UpdateEvaluation()
    data class Required(val settings: AppUpdateSettings, val isHardForce: Boolean) : UpdateEvaluation()
}

/**
 * Pure update-evaluation, JSON parsing and Play Store URL resolution rules.
 * Runs identically before login, on fresh installs and after login (no session required).
 */
object AppUpdatePolicy {
    const val GOOGLE_PLAY_STORE_PACKAGE = "com.android.vending"
    const val DEFAULT_MAINTENANCE_MESSAGE =
        "စနစ်ပြုပြင်မွမ်းမံနေပါသည်။ ခေတ္တစောင့်ဆိုင်းပေးပါ။"
    private const val PLAY_STORE_WEB_PREFIX = "https://play.google.com/store/apps/details?id="
    private const val PLAY_STORE_MARKET_PREFIX = "market://details?id="
    private val PACKAGE_ID_REGEX = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    private val QUERY_ID_REGEX = Regex("""[?&]id=([^&]+)""")
    private val ACTIVE_DRIVER_ORDER_STATUSES = setOf(
        "accepted",
        "assigned",
        "contacting",
        "arrived",
        "in_progress",
        "driving",
        "started",
        "picked_up",
        "on_trip"
    )

    fun shouldDeferBlockingPrompt(
        isMeterTracking: Boolean,
        hasOpenTripReceipt: Boolean,
        hasActiveAssignedOrder: Boolean
    ): Boolean = isMeterTracking || hasOpenTripReceipt || hasActiveAssignedOrder

    fun isActiveAssignedDriverOrder(
        status: String,
        iceOrder: Boolean,
        acceptedByPhone: String,
        acceptedById: String,
        currentPhone: String,
        currentUserId: String
    ): Boolean {
        if (iceOrder) return false
        val normalizedStatus = status.trim().lowercase()
        if (normalizedStatus !in ACTIVE_DRIVER_ORDER_STATUSES) return false
        val phoneMatch = currentPhone.isNotBlank() && acceptedByPhone.trim() == currentPhone.trim()
        val userIdMatch = currentUserId.isNotBlank() && acceptedById.trim() == currentUserId.trim()
        return phoneMatch || userIdMatch
    }

    fun evaluate(
        settings: AppUpdateSettings,
        currentVersionCode: Int
    ): UpdateEvaluation {
        if (settings.maintenanceMode) {
            return UpdateEvaluation.Maintenance(DEFAULT_MAINTENANCE_MESSAGE)
        }
        if (!settings.updatesEnabled) {
            return UpdateEvaluation.UpToDate
        }
        val needsUpdate =
            (settings.latestVersionCode > 0 && settings.latestVersionCode > currentVersionCode) ||
                (settings.minimumSupportedVersionCode > 0 && currentVersionCode < settings.minimumSupportedVersionCode)
        if (!needsUpdate) {
            return UpdateEvaluation.UpToDate
        }
        val isHardForce =
            settings.forceUpdate ||
                (settings.minimumSupportedVersionCode > 0 && currentVersionCode < settings.minimumSupportedVersionCode)
        return UpdateEvaluation.Required(settings = settings, isHardForce = isHardForce)
    }

    fun resolvePlayStoreTargets(
        configuredUrl: String,
        packageName: String
    ): PlayStoreTargets {
        val trimmed = configuredUrl.trim()
        val safePackage = packageName.trim()
        val defaultWeb = "$PLAY_STORE_WEB_PREFIX$safePackage"
        val defaultMarket = "$PLAY_STORE_MARKET_PREFIX$safePackage"

        if (trimmed.startsWith("market://", ignoreCase = true)) {
            val extractedId = extractPlayPackageId(trimmed) ?: safePackage
            return PlayStoreTargets(
                marketUri = trimmed,
                webUrl = "$PLAY_STORE_WEB_PREFIX$extractedId"
            )
        }
        if (isPlayStoreWebUrl(trimmed)) {
            val extractedId = extractPlayPackageId(trimmed) ?: safePackage
            return PlayStoreTargets(
                marketUri = "$PLAY_STORE_MARKET_PREFIX$extractedId",
                webUrl = trimmed
            )
        }
        return PlayStoreTargets(marketUri = defaultMarket, webUrl = defaultWeb)
    }

    /**
     * Launch Google Play Store explicitly (com.android.vending) so OEM default app stores
     * (Xiaomi GetApps, Oppo App Market, Vivo V-Appstore, Samsung Galaxy Store, etc.) cannot take it.
     *
     * - The HTTPS details URL goes first: some OEM ROMs (MIUI/HyperOS, ColorOS) redirect the
     *   market:// scheme to their own store even when the intent names com.android.vending.
     * - When Play Store is installed there is NO package-less attempt: a generic ACTION_VIEW is
     *   exactly what lets the OEM store (or its "open with" default) win.
     * - Only a phone without (or with a disabled) Play Store gets the generic web URL.
     */
    fun buildPlayStoreLaunchAttempts(
        configuredUrl: String,
        packageName: String,
        playStoreInstalled: Boolean = true
    ): List<PlayStoreLaunchAttempt> {
        val targets = resolvePlayStoreTargets(configuredUrl, packageName)
        if (!playStoreInstalled) {
            return listOf(PlayStoreLaunchAttempt(uri = targets.webUrl, targetPackage = null))
        }
        return listOf(
            PlayStoreLaunchAttempt(
                uri = targets.webUrl,
                targetPackage = GOOGLE_PLAY_STORE_PACKAGE
            ),
            PlayStoreLaunchAttempt(
                uri = targets.marketUri,
                targetPackage = GOOGLE_PLAY_STORE_PACKAGE
            )
        )
    }

    fun isPlayStoreWebUrl(rawUrl: String): Boolean {
        val value = rawUrl.trim()
        if (!value.startsWith("https://", ignoreCase = true)) return false
        val afterScheme = value.substring(8)
        val host = afterScheme.substringBefore('/').substringBefore('?').lowercase()
        return host == "play.google.com"
    }

    private fun extractPlayPackageId(url: String): String? {
        val candidate = QUERY_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return candidate.takeIf { PACKAGE_ID_REGEX.matches(it) }
    }

    fun parseSettingsFromDocumentsJson(
        rawJson: String,
        targetChannel: String = "stable"
    ): AppUpdateSettings? = runCatching {
        val root = JsonParser.parseString(rawJson).takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val docs = root.get("documents")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (docs.size() == 0) return null

        var matched: JsonObject? = null
        var firstValid: JsonObject? = null
        for (element in docs) {
            if (!element.isJsonObject) continue
            val doc = element.asJsonObject
            if (firstValid == null) firstValid = doc
            val channel = optCleanString(doc, "updateChannel")
            if (channel.equals(targetChannel, ignoreCase = true)) {
                matched = doc
                break
            }
        }
        val selected = matched ?: firstValid ?: return null
        AppUpdateSettings(
            latestVersionCode = optInt(selected, "latestVersionCode", 0),
            latestVersionName = optCleanString(selected, "latestVersionName"),
            minimumSupportedVersionCode = optInt(selected, "minimumSupportedVersionCode", 0),
            apkUrl = optCleanString(selected, "apkUrl"),
            forceUpdate = optBoolean(selected, "forceUpdate", false),
            releaseNotes = optCleanString(selected, "releaseNotes"),
            apkFileSize = optCleanString(selected, "apkFileSize"),
            apkChecksum = optCleanString(selected, "apkChecksum"),
            updatesEnabled = optBoolean(selected, "updatesEnabled", true),
            maintenanceMode = optBoolean(selected, "maintenanceMode", false),
            updateChannel = optCleanString(selected, "updateChannel").ifBlank { targetChannel }
        )
    }.getOrNull()

    private fun optCleanString(obj: JsonObject, key: String): String {
        val el = obj.get(key) ?: return ""
        if (el.isJsonNull || !el.isJsonPrimitive) return ""
        return el.asString.trim()
    }

    private fun optInt(obj: JsonObject, key: String, default: Int): Int {
        val el = obj.get(key) ?: return default
        if (el.isJsonNull || !el.isJsonPrimitive) return default
        return runCatching { el.asInt }.getOrDefault(default)
    }

    private fun optBoolean(obj: JsonObject, key: String, default: Boolean): Boolean {
        val el = obj.get(key) ?: return default
        if (el.isJsonNull || !el.isJsonPrimitive) return default
        return runCatching { el.asBoolean }.getOrDefault(default)
    }
}
