package com.taxi.core.feature.ticker

import com.taxi.core.backend.V39BackendException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Shared state for Feature F1 (admin-controlled top scrolling ticker banner / "နဖူးစည်း").
 * Visible on every screen regardless of auth/session state whenever enabled and text is non-blank.
 */
data class TickerBannerState(
    val enabled: Boolean = false,
    val text: String = "",
    val version: Long = 0L,
    val updatedBy: String = "",
    val updatedAt: String = ""
)

/**
 * Pure policy and codec for the F1 scrolling ticker banner.
 * No Android Context or brand package dependencies so it can be verified directly on the JVM.
 */
object TickerBannerPolicy {
    const val COLLECTION_ID = "TickerBannerV1"
    const val GLOBAL_DOC_ID = "global"
    const val CACHE_PREFS_KEY = "TICKER_BANNER_CACHE_V1"
    const val ACTION_GET = "TICKER_BANNER_GET"
    const val ACTION_UPDATE = "TICKER_BANNER_UPDATE"
    const val ERROR_VERSION_CONFLICT = "TICKER_VERSION_CONFLICT"
    const val CONFLICT_MESSAGE = "တခြား Admin က ပြင်ထားပါသည်၊ ပြန်စစ်ပါ"

    const val POLL_INTERVAL_MS = 60_000L
    const val SCROLL_SPEED_DP_PER_SEC = 35f
    const val MIN_SCROLL_DURATION_MS = 6_000L
    const val MAX_CODE_POINTS = 200

    private val CONTROL_CHAR_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F]")
    private val WHITESPACE_LINEBREAK_REGEX = Regex("[\\r\\n\\t]+")
    private val MULTI_SPACE_REGEX = Regex(" {2,}")

    /**
     * Visibility rule: strictly enabled && non-blank text.
     * Deliberately has NO route, role, or login/session condition — shown everywhere.
     */
    fun isVisible(state: TickerBannerState): Boolean =
        state.enabled && state.text.isNotBlank()

    /**
     * Travel duration in ms for text starting just off the right edge (+containerPx)
     * and moving continuously until fully off the left edge (-textPx).
     * Speed = 35 dp/s, minimum duration = 6,000 ms (short text always scrolls smoothly too).
     */
    fun scrollDurationMs(containerPx: Float, textPx: Float, density: Float): Long {
        if (!containerPx.isFinite() || !textPx.isFinite() || !density.isFinite()) {
            return MIN_SCROLL_DURATION_MS
        }
        if (containerPx <= 0f || textPx <= 0f || density <= 0f) {
            return MIN_SCROLL_DURATION_MS
        }
        val totalDistanceDp = (containerPx + textPx).toDouble() / density.toDouble()
        val rawMs = ((totalDistanceDp / SCROLL_SPEED_DP_PER_SEC.toDouble()) * 1000.0).toLong()
        return rawMs.coerceAtLeast(MIN_SCROLL_DURATION_MS)
    }

    /** Counts Unicode code points (matching server `Array.from(str).length`). */
    fun codePointLength(value: String): Int = value.codePointCount(0, value.length)

    /**
     * Sanitizes live single-line typing in the Admin editor:
     * converts CR/LF/tabs to spaces, removes other control chars, and enforces the 200 code-point cap
     * without splitting surrogate pairs.
     */
    fun sanitizeSingleLineInput(raw: String): String {
        val noNewlines = WHITESPACE_LINEBREAK_REGEX.replace(raw, " ")
        val clean = CONTROL_CHAR_REGEX.replace(noNewlines, "")
        if (codePointLength(clean) <= MAX_CODE_POINTS) return clean
        val endOffset = clean.offsetByCodePoints(0, MAX_CODE_POINTS)
        return clean.substring(0, endOffset)
    }

    /** Matches backend `normalizeTickerText`: replace CR/LF/tab -> space, collapse spaces, trim. */
    fun normalizeForSubmit(raw: String): String {
        val withSpaces = WHITESPACE_LINEBREAK_REGEX.replace(raw, " ")
        return MULTI_SPACE_REGEX.replace(withSpaces, " ").trim()
    }

    /** Returns a user-facing Burmese error message if invalid, or null when ready to save. */
    fun validateForSave(enabled: Boolean, rawText: String): String? {
        val withSpaces = WHITESPACE_LINEBREAK_REGEX.replace(rawText, " ")
        if (CONTROL_CHAR_REGEX.containsMatchIn(withSpaces)) {
            return "မသင့်တော်သော Control စာလုံးများ ပါဝင်နေပါသည်။"
        }
        val normalized = MULTI_SPACE_REGEX.replace(withSpaces, " ").trim()
        if (codePointLength(normalized) > MAX_CODE_POINTS) {
            return "စာသားသည် အများဆုံး $MAX_CODE_POINTS လုံးသာ ထည့်နိုင်ပါသည်။"
        }
        if (enabled && normalized.isBlank()) {
            return "Ticker စာတန်း ဖွင့်ထားပါက စာသား ထည့်ပေးပါ။"
        }
        return null
    }

    /** Strictly Admin and SuperAdmin only. Drivers, Monitor, Moderator, Customers, and signed-out cannot edit. */
    fun canEditTicker(role: String?): Boolean {
        val normalized = role.orEmpty()
            .trim()
            .replace(" ", "")
            .replace("_", "")
            .replace("-", "")
            .lowercase(Locale.US)
        return normalized in setOf("admin", "superadmin", "adminrole", "superadminrole")
    }

    /**
     * Monotonic version ordering:
     * - Never apply an incoming payload with a lower version than the current/cached state.
     * - Always apply strictly newer versions.
     * - Same version is applied only when metadata/content differs (e.g. initial cold-start hydration at v0).
     */
    fun shouldApplyIncoming(current: TickerBannerState, incoming: TickerBannerState): Boolean {
        if (incoming.version < 0L) return false
        if (incoming.version < current.version) return false
        if (incoming.version > current.version) return true
        return incoming != current
    }

    fun isVersionConflict(error: Throwable): Boolean {
        if (error is V39BackendException && error.code.equals(ERROR_VERSION_CONFLICT, ignoreCase = true)) {
            return true
        }
        return error.message?.contains(ERROR_VERSION_CONFLICT, ignoreCase = true) == true
    }

    fun toCacheJson(state: TickerBannerState): String = JSONObject()
        .put("enabled", state.enabled)
        .put("text", state.text)
        .put("version", state.version)
        .put("updatedBy", state.updatedBy)
        .put("updatedAt", state.updatedAt)
        .toString()

    fun fromCacheJson(raw: String?): TickerBannerState? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { parseJsonObject(JSONObject(trimmed)) }.getOrNull()
    }

    /**
     * Parses both native-function envelope `{ ok: true, result: { ... } }`
     * and direct document JSON `{ enabled, text, version, updatedBy, updatedAt }`.
     */
    fun parseServerResponse(rawBody: String): TickerBannerState? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        if (root.has("ok")) {
            if (!root.optBoolean("ok", false)) return null
            val result = root.optJSONObject("result") ?: return null
            return parseJsonObject(result)
        }
        if (!root.has("enabled") && !root.has("version")) return null
        return parseJsonObject(root)
    }

    fun parseJsonObject(json: JSONObject): TickerBannerState {
        val versionValue = when (val raw = json.opt("version")) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull() ?: 0L
            else -> 0L
        }.coerceAtLeast(0L)
        val enabledValue = when (val raw = json.opt("enabled")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
        val textValue = if (json.isNull("text")) "" else json.optString("text", "")
        val updatedByValue = if (json.isNull("updatedBy")) "" else json.optString("updatedBy", "")
        val updatedAtValue = when {
            !json.isNull("updatedAt") && json.optString("updatedAt", "").isNotBlank() ->
                json.optString("updatedAt", "")
            !json.isNull("\$updatedAt") -> json.optString("\$updatedAt", "")
            else -> ""
        }
        return TickerBannerState(
            enabled = enabledValue,
            text = textValue,
            version = versionValue,
            updatedBy = updatedByValue.trim(),
            updatedAt = updatedAtValue.trim()
        )
    }

    fun parseRealtimePayload(payload: Any?): TickerBannerState? {
        return when (payload) {
            is JSONObject -> {
                val docId = payload.optString("\$id", "").trim()
                if (docId.isNotEmpty() && docId != GLOBAL_DOC_ID) return null
                if (!payload.has("version") && !payload.has("enabled")) return null
                parseJsonObject(payload)
            }
            is Map<*, *> -> {
                val docId = payload["\$id"]?.toString()?.trim().orEmpty()
                if (docId.isNotEmpty() && docId != GLOBAL_DOC_ID) return null
                val rawVersion = payload["version"] ?: return null
                val version = when (rawVersion) {
                    is Number -> rawVersion.toLong()
                    is String -> rawVersion.trim().toLongOrNull() ?: return null
                    else -> return null
                }
                if (version < 0L) return null
                val enabled = when (val rawEnabled = payload["enabled"]) {
                    is Boolean -> rawEnabled
                    is String -> rawEnabled.equals("true", ignoreCase = true)
                    else -> false
                }
                val text = payload["text"]?.toString().orEmpty()
                val updatedBy = payload["updatedBy"]?.toString()?.trim().orEmpty()
                val updatedAt = payload["updatedAt"]?.toString()?.trim().orEmpty()
                    .ifBlank { payload["\$updatedAt"]?.toString()?.trim().orEmpty() }
                TickerBannerState(
                    enabled = enabled,
                    text = text,
                    version = version,
                    updatedBy = updatedBy,
                    updatedAt = updatedAt
                )
            }
            else -> null
        }
    }

    fun formatUpdatedAtDisplay(isoTimestamp: String, displayTimeZone: TimeZone = TimeZone.getDefault()): String {
        val raw = isoTimestamp.trim()
        if (raw.isEmpty()) return "-"
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        var parsed: Date? = null
        for (pattern in patterns) {
            parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(raw)
            }.getOrNull()
            if (parsed != null) break
        }
        val date = parsed ?: return raw
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = displayTimeZone
        }.format(date)
    }
}
