package com.christayza.pickuptaxi.feature.ticker

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.christayza.pickuptaxi.BuildConfig
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.taxi.core.backend.V39BackendException
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.feature.ticker.TickerBannerController
import com.taxi.core.feature.ticker.TickerBannerPolicy
import com.taxi.core.feature.ticker.TickerBannerPublicHttp
import com.taxi.core.feature.ticker.TickerBannerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Call Me repository for Feature F1 (admin scrolling ticker banner / "နဖူးစည်း").
 *
 * - Works without any session (never gated on SessionEventGate or AppSyncCoordinator.publish).
 * - Public no-session `TICKER_BANNER_GET` on app start, foreground, `networkAvailableVersion`,
 *   and every 60 s while in foreground (stops polling in background).
 * - Subscribes to `databases.callmetaxi.collections.TickerBannerV1.documents` via `AppRealtimeHub`
 *   so signed-in foreground users get instant updates.
 * - Caches last state in dedicated prefs under key `TICKER_BANNER_CACHE_V1` (survives logout).
 */
object TickerBannerRepository {
    private const val PREFS_NAME = "CallMeTickerBannerPrefs"
    private const val DEBUG_FAKE_PREFS_NAME = "ticker_debug_fake_v1"

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + AppCoroutineScopes.guard)
    private val _state = MutableStateFlow(TickerBannerState())
    val state: StateFlow<TickerBannerState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var controller: TickerBannerController? = null
    private var forwardJob: kotlinx.coroutines.Job? = null
    private var realtimeSub: AppRealtimeHub.Subscription? = null

    @VisibleForTesting
    @Volatile
    internal var fetchOverrideForTest: (suspend () -> TickerBannerState)? = null

    @VisibleForTesting
    @Volatile
    internal var saveOverrideForTest: (suspend (Boolean, String, Long) -> TickerBannerState)? = null

    @VisibleForTesting
    @Volatile
    internal var prefsOverrideForTest: SharedPreferences? = null

    @VisibleForTesting
    @Volatile
    internal var pollIntervalMsForTest: Long = TickerBannerPolicy.POLL_INTERVAL_MS

    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            if (controller != null) return
            val activeController = TickerBannerController(
                scope = scope,
                readCache = { resolvePrefs(app).getString(TickerBannerPolicy.CACHE_PREFS_KEY, null) },
                writeCache = { json ->
                    resolvePrefs(app).edit().putString(TickerBannerPolicy.CACHE_PREFS_KEY, json).apply()
                },
                fetchRemote = { fetchRemoteInternal(app) },
                isForegroundFlow = AppSyncCoordinator.isForeground,
                networkAvailableVersionFlow = AppSyncCoordinator.networkAvailableVersion,
                pollIntervalMs = pollIntervalMsForTest
            )
            controller = activeController
            activeController.hydrateFromCache()
            _state.value = activeController.state.value
            forwardJob = scope.launch {
                activeController.state.collect { next -> _state.value = next }
            }
            activeController.start()
            val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${TickerBannerPolicy.COLLECTION_ID}.documents"
            runCatching {
                realtimeSub = AppRealtimeHub.subscribe(channel) { event ->
                    activeController.onRealtimePayload(event.payload)
                }
            }
        }
    }

    suspend fun refreshNow(): TickerBannerState {
        val active = controller ?: return _state.value
        val updated = active.refreshNow()
        _state.value = updated
        return updated
    }

    suspend fun refreshFromServerOrThrow(): TickerBannerState {
        val active = controller
        if (active != null) {
            val updated = active.refreshOrThrow()
            _state.value = updated
            return updated
        }
        val app = appContext
        val fetched = fetchRemoteInternal(app)
        _state.value = fetched
        return fetched
    }

    suspend fun save(
        enabled: Boolean,
        text: String,
        expectedVersion: Long
    ): TickerBannerState = withContext(Dispatchers.IO) {
        val updated = saveOverrideForTest?.invoke(enabled, text, expectedVersion)
            ?: saveViaDebugFakeIfActive(appContext, enabled, text, expectedVersion)
            ?: run {
                val result = V39BusinessApi.call(
                    action = TickerBannerPolicy.ACTION_UPDATE,
                    payload = JSONObject()
                        .put("enabled", enabled)
                        .put("text", text)
                        .put("expectedVersion", expectedVersion),
                    attachSession = true
                )
                TickerBannerPolicy.parseJsonObject(result)
            }
        val active = controller
        if (active != null) {
            active.applyServerState(updated)
            _state.value = active.state.value
        } else {
            _state.value = updated
        }
        updated
    }

    internal fun onRealtimeEventForTest(payload: Any?): Boolean {
        val applied = controller?.onRealtimePayload(payload) ?: false
        controller?.let { _state.value = it.state.value }
        return applied
    }

    internal fun isPollingActiveForTest(): Boolean = controller?.isPollingActive() == true

    @VisibleForTesting
    internal fun resetForTest() {
        synchronized(lock) {
            runCatching { realtimeSub?.close() }
            realtimeSub = null
            forwardJob?.cancel()
            forwardJob = null
            controller?.stop()
            controller = null
            appContext = null
            fetchOverrideForTest = null
            saveOverrideForTest = null
            prefsOverrideForTest = null
            pollIntervalMsForTest = TickerBannerPolicy.POLL_INTERVAL_MS
            _state.value = TickerBannerState()
        }
    }

    private fun resolvePrefs(context: Context): SharedPreferences =
        prefsOverrideForTest ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private suspend fun fetchRemoteInternal(context: Context?): TickerBannerState {
        fetchOverrideForTest?.let { return it() }
        readDebugFakeIfActive(context)?.let { return it }
        return withContext(Dispatchers.IO) {
            val endpoint = AppwriteClient.ENDPOINT.ifBlank { BuildConfig.APPWRITE_ENDPOINT }
            val projectId = AppwriteClient.PROJECT_ID.ifBlank { BuildConfig.APPWRITE_PROJECT_ID }
            TickerBannerPublicHttp.fetch(endpoint = endpoint, projectId = projectId)
        }
    }

    /**
     * Debug-only local fake repository for emulator QA/screenshots without touching production servers.
     * Stripped completely from release builds (`BuildConfig.DEBUG == false`).
     */
    private fun readDebugFakeIfActive(context: Context?): TickerBannerState? {
        if (!BuildConfig.DEBUG || context == null) return null
        val fakePrefs = context.getSharedPreferences(DEBUG_FAKE_PREFS_NAME, Context.MODE_PRIVATE)
        if (!fakePrefs.getBoolean("fake_active", false)) return null
        return TickerBannerState(
            enabled = fakePrefs.getBoolean("enabled", false),
            text = fakePrefs.getString("text", "").orEmpty(),
            version = fakePrefs.getLong("version", 1L),
            updatedBy = fakePrefs.getString("updatedBy", "0000").orEmpty(),
            updatedAt = fakePrefs.getString("updatedAt", "2026-12-03T12:00:00.000Z").orEmpty()
        )
    }

    private fun saveViaDebugFakeIfActive(
        context: Context?,
        enabled: Boolean,
        text: String,
        expectedVersion: Long
    ): TickerBannerState? {
        if (!BuildConfig.DEBUG || context == null) return null
        val fakePrefs = context.getSharedPreferences(DEBUG_FAKE_PREFS_NAME, Context.MODE_PRIVATE)
        if (!fakePrefs.getBoolean("fake_active", false)) return null
        val currentVersion = fakePrefs.getLong("version", 1L)
        if (currentVersion != expectedVersion) {
            throw V39BackendException(
                message = "Ticker banner was updated by another admin",
                code = TickerBannerPolicy.ERROR_VERSION_CONFLICT
            )
        }
        val prevText = fakePrefs.getString("text", "").orEmpty()
        val nextText = if (enabled) text else if (text.isNotBlank()) text else prevText
        val nextVersion = currentVersion + 1L
        val nowIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val actorId = context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE)
            .getString("USER_ID", "0000").orEmpty().ifBlank { "0000" }
        fakePrefs.edit()
            .putBoolean("enabled", enabled)
            .putString("text", nextText)
            .putLong("version", nextVersion)
            .putString("updatedBy", actorId)
            .putString("updatedAt", nowIso)
            .commit()
        return TickerBannerState(
            enabled = enabled,
            text = nextText,
            version = nextVersion,
            updatedBy = actorId,
            updatedAt = nowIso
        )
    }
}
