package com.christayza.pickuptaxi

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
import com.christayza.pickuptaxi.ui.components.media.BitmapMemoryCache
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.LiveQueryManager
import com.christayza.pickuptaxi.utils.FcmTokenRegistrar
import com.google.firebase.FirebaseApp
import java.io.File
import kotlinx.coroutines.launch

class TaxiApp : Application(), DefaultLifecycleObserver, ImageLoaderFactory {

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
        com.taxi.core.brand.Brand.install(com.christayza.pickuptaxi.brand.CallMeBrandConfig)
        com.taxi.core.brand.Brand.installPorts(com.christayza.pickuptaxi.brand.CallMeCorePorts)
    }

    override fun onCreate() {
        super<Application>.onCreate()
        // Copy/hash/open the licensed regional index off the UI thread before
        // the first text edit. A data error must never crash app startup.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            runCatching { com.christayza.pickuptaxi.ui.screens.customer.OfflineYangonPlaces.prepare(this@TaxiApp) }
                .onFailure { Log.w("TaxiApp", "Regional search data is not ready", it) }
        }
        com.christayza.pickuptaxi.utils.SessionEventGate.init(this)
        com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy.init(this)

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
        com.christayza.pickuptaxi.feature.ticker.TickerBannerRepository.start(this)
        // Start once per process; it stays dormant until a V39 login is configured.
        ActiveUserPresenceRepository.ensureStarted()
        ActiveDriverPresenceManager.init(this)
        syncFcmTokenIfDue(force = true)
        appScope.launch {
            AppSyncCoordinator.refreshVersion.collect { version ->
                if (version <= 0L) return@collect
                val req = AppSyncCoordinator.lastRequest.value
                if (req.reason == "NETWORK_AVAILABLE" && com.christayza.pickuptaxi.utils.SessionEventGate.isActive()) {
                    syncFcmTokenIfDue(force = false)
                }
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            kotlinx.coroutines.Dispatchers.IO +
            com.taxi.core.core.concurrency.AppCoroutineScopes.guard
    )

    @Volatile private var lastFcmTokenSyncAt = 0L

    private fun savedPhoneForFcm(): String {
        val prefs = getSharedPreferences("CallMeTaxiPrefs", MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { prefs.getString(it, "").orEmpty().trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
    }

    private fun syncFcmTokenIfDue(force: Boolean = false) {
        if (!com.christayza.pickuptaxi.utils.SessionEventGate.isActive()) return
        val phone = savedPhoneForFcm()
        if (phone.isBlank()) return
        val now = System.currentTimeMillis()
        val alreadySynced = FcmTokenRegistrar.hasSyncedForCurrentSession()
        if (!force && alreadySynced && now - lastFcmTokenSyncAt < 15L * 60L * 1000L) return
        lastFcmTokenSyncAt = now
        FcmTokenRegistrar.sync(phone)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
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

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BitmapMemoryCache.trimMemory(level)
        runCatching { coil.Coil.imageLoader(this).memoryCache?.trimMemory(level) }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        BitmapMemoryCache.clearAll()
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
