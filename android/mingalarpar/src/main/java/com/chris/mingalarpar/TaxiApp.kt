package com.chris.mingalarpar

import com.taxi.core.utils.NotificationChannels
import com.taxi.core.repository.ActiveUserPresenceRepository

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.chris.mingalarpar.ui.components.media.Base64ImageSupport
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.LiveQueryManager
import com.chris.mingalarpar.utils.FcmTokenRegistrar
import com.google.firebase.FirebaseApp
import java.io.File
import kotlinx.coroutines.launch

class TaxiApp : Application(), DefaultLifecycleObserver, ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .callFactory(com.chris.mingalarpar.core.backend.BackendTransport.callFactory)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.12)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "coil_image_cache"))
                .maxSizeBytes(32L * 1024L * 1024L)
                .build()
        }
        .respectCacheHeaders(false)
        .build()

    companion object {
        @Volatile private var _isConnected = false

        fun isSocketConnected(): Boolean = _isConnected

        fun setSocketStatus(connected: Boolean) {
            _isConnected = connected
            LiveQueryManager.onConnectionStateChanged(connected)
        }

        fun forceReconnect() {
            Log.d("TaxiApp", "Manual realtime reconnect + snapshot refresh")
            AppSyncCoordinator.requestFullRefresh("MANUAL_REFRESH", reconnectRealtime = true)
        }

        fun disconnectLiveQuery() {
            Log.d("TaxiApp", "Realtime paused")
            setSocketStatus(false)
        }
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        com.taxi.core.brand.Brand.install(com.chris.mingalarpar.brand.MingalarparBrandConfig)
        com.taxi.core.brand.Brand.installPorts(com.chris.mingalarpar.brand.MingalarparCorePorts)
    }

    override fun onCreate() {
        super<Application>.onCreate()
        // Copy/hash/open the licensed regional index off the UI thread before
        // the first text edit. A data error must never crash app startup.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            runCatching { com.chris.mingalarpar.ui.screens.customer.OfflineYangonPlaces.prepare(this@TaxiApp) }
                .onFailure { Log.w("TaxiApp", "Regional search data is not ready", it) }
        }
        com.chris.mingalarpar.utils.SessionEventGate.init(this)

        com.chris.mingalarpar.utils.AppLanguageState.initialize(this)
        // Request the modern Maps renderer (avoids legacy Mali-G57 GL crashes)
        // while keeping BitmapDescriptorFactory initialized safely.
        runCatching {
            com.google.android.gms.maps.MapsInitializer.initialize(
                applicationContext,
                com.google.android.gms.maps.MapsInitializer.Renderer.LATEST
            ) { renderer ->
                Log.i("TaxiApp", "Google Maps renderer initialized: $renderer")
            }
        }.onFailure { exception ->
            Log.e("TaxiApp", "Google Maps SDK initialization failed", exception)
        }
        try {
            FirebaseApp.initializeApp(this)
        } catch (e: Exception) {
            Log.e("TaxiApp", "Firebase init failed: ${e.message}")
        }

        AppwriteClient.init(
            context = this,
            endpoint = BuildConfig.APPWRITE_ENDPOINT,
            projectId = BuildConfig.APPWRITE_PROJECT_ID
        )

        NotificationChannels.ensure(this)

        LiveQueryManager.init(this)
        AppSyncCoordinator.init(this)
        // Public no-session ticker banner; independent of SessionEventGate.
        com.chris.mingalarpar.feature.ticker.TickerBannerRepository.start(this)
        // Start once per process; it stays dormant until a V39 login is configured.
        ActiveUserPresenceRepository.ensureStarted()
        ActiveDriverPresenceManager.init(this)
        com.taxi.core.core.concurrency.AppCoroutineScopes.application.launch {
            AppSyncCoordinator.refreshVersion.collect { version ->
                if (version <= 0L) return@collect
                val request = AppSyncCoordinator.lastRequest.value
                if (request.reason == "NETWORK_AVAILABLE" &&
                    com.chris.mingalarpar.utils.SessionEventGate.isActive()
                ) {
                    syncFcmTokenIfDue(force = false)
                }
            }
        }
        syncFcmTokenIfDue(force = true)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    @Volatile private var lastFcmTokenSyncAt = 0L

    private fun savedPhoneForFcm(): String {
        val prefs = getSharedPreferences("MingalarParTaxiPrefs", MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { prefs.getString(it, "").orEmpty().trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }

    private fun syncFcmTokenIfDue(force: Boolean = false) {
        if (!com.chris.mingalarpar.utils.SessionEventGate.isActive()) return
        val phone = savedPhoneForFcm()
        if (phone.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastFcmTokenSyncAt < 15L * 60L * 1000L) return
        lastFcmTokenSyncAt = now
        FcmTokenRegistrar.sync(phone)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Base64ImageSupport.trimMemory(level)
        runCatching { coil.Coil.imageLoader(this).memoryCache?.trimMemory(level) }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Base64ImageSupport.clearAll()
        runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
    }

    override fun onStart(owner: LifecycleOwner) {
        NotificationChannels.ensure(this)
        syncFcmTokenIfDue()
        AppSyncCoordinator.setForeground(true)
        ActiveDriverPresenceManager.setAppVisible(true)
    }

    override fun onStop(owner: LifecycleOwner) {
        AppSyncCoordinator.setForeground(false)
        ActiveDriverPresenceManager.setAppVisible(false)
        setSocketStatus(false)
    }
}
