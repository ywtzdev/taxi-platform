package com.taxi.core.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Satisfies Android's startForegroundService() contract when a service cannot enter foreground
 * under its primary FGS type (for example: API 34+ location permission revoked between start and
 * onStartCommand, background FGS denial, or primary notification/promotion failure).
 *
 * Uses FOREGROUND_SERVICE_TYPE_SHORT_SERVICE on API 34+ (no permission, no Play declaration)
 * and plain Service.startForeground() below API 34 so the caller can immediately stopSelf()
 * without triggering ForegroundServiceDidNotStartInTimeException.
 */
object ForegroundStartContract {
    private const val TAG = "ForegroundStartContract"

    internal interface Platform {
        val sdkInt: Int
        fun startShortService(service: Service, notificationId: Int, notification: Notification)
        fun startPlain(service: Service, notificationId: Int, notification: Notification)
        fun logError(tag: String, message: String, error: Throwable)

        /** Current FGS type of [service]; 0 when it is not in the foreground (or unknown). */
        fun currentForegroundType(service: Service): Int =
            if (sdkInt >= Build.VERSION_CODES.Q) service.foregroundServiceType else 0
    }

    private val defaultPlatform = object : Platform {
        override val sdkInt: Int
            get() = Build.VERSION.SDK_INT

        override fun startShortService(
            service: Service,
            notificationId: Int,
            notification: Notification
        ) {
            ServiceCompat.startForeground(
                service,
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            )
        }

        override fun startPlain(
            service: Service,
            notificationId: Int,
            notification: Notification
        ) {
            service.startForeground(notificationId, notification)
        }

        override fun logError(tag: String, message: String, error: Throwable) {
            runCatching { Log.e(tag, message, error) }
        }
    }

    @Volatile
    internal var platformForTest: Platform? = null

    /**
     * Test-only hook usable from :callme / :mingalarpar JVM unit tests to observe fallback
     * invocations without Android framework mocks.
     */
    @Volatile
    var satisfyObserverForTest: ((Service, Int, Notification) -> Boolean)? = null

    @Volatile
    var minimalNotificationFactoryForTest: ((Context, String, Int) -> Notification)? = null

    fun resetForTest() {
        platformForTest = null
        satisfyObserverForTest = null
        minimalNotificationFactoryForTest = null
    }

    /**
     * Answers startForegroundService() with shortService (API 34+) or plain startForeground()
     * (below API 34). Wrapped in runCatching so it never throws.
     */
    fun satisfy(service: Service, notificationId: Int, notification: Notification): Boolean {
        // A service that is ALREADY foreground (e.g. the meter mid-trip receiving a second
        // onStartCommand) has answered its contract. Re-promoting it as shortService would
        // replace its real type and the system would stop it via onTimeout ~3 minutes later.
        val platformForCheck = platformForTest ?: defaultPlatform
        val currentType = runCatching { platformForCheck.currentForegroundType(service) }.getOrDefault(0)
        if (currentType != 0) return true
        val observer = satisfyObserverForTest
        if (observer != null) {
            return runCatching { observer(service, notificationId, notification) }.getOrDefault(false)
        }
        val platform = platformForTest ?: defaultPlatform
        return runCatching {
            if (platform.sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                platform.startShortService(service, notificationId, notification)
            } else {
                platform.startPlain(service, notificationId, notification)
            }
            true
        }.getOrElse { error ->
            platform.logError(TAG, "Unable to satisfy foreground start contract", error)
            false
        }
    }

    /**
     * Builds a minimal notification on the caller's existing persisted [channelId] when primary
     * notification construction fails, ensuring [satisfy] still receives a valid Notification.
     */
    fun minimalNotification(
        context: Context,
        channelId: String,
        smallIconRes: Int = android.R.drawable.ic_dialog_info,
        channelName: String = "Background service"
    ): Notification {
        minimalNotificationFactoryForTest?.let { return it(context, channelId, smallIconRes) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager != null && manager.getNotificationChannel(channelId) == null) {
                    manager.createNotificationChannel(
                        NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW).apply {
                            setShowBadge(false)
                        }
                    )
                }
            }
        }
        return runCatching {
            NotificationCompat.Builder(context, channelId)
                .setSmallIcon(smallIconRes)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build()
        }.getOrElse {
            NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true)
                .build()
        }
    }

    /**
     * Attempts primary foreground promotion via [promotePrimary] with a notification produced by
     * [buildNotification]. On ANY failure path — notification build exception, [canPromotePrimary]
     * returning false (e.g. missing permission on API 34+), or [promotePrimary] throwing — this
     * satisfies the startForegroundService() contract via [satisfy] first and returns false so the
     * lifecycle guard stops the service cleanly without crashing.
     *
     * When [promotePrimary] succeeds, [satisfy] is NOT called and this returns true.
     */
    fun promoteOrSatisfy(
        service: Service,
        notificationId: Int,
        channelId: String,
        smallIconRes: Int,
        channelName: String = "Background service",
        canPromotePrimary: () -> Boolean = { true },
        buildNotification: () -> Notification,
        promotePrimary: (Notification) -> Unit,
        onFailureLog: (String, Throwable?) -> Unit = { _, _ -> }
    ): Boolean {
        val notification = runCatching { buildNotification() }.getOrElse { error ->
            runCatching { onFailureLog("Unable to build foreground notification", error) }
            val fallback = runCatching {
                minimalNotification(service, channelId, smallIconRes, channelName)
            }.getOrNull()
            if (fallback != null) {
                satisfy(service, notificationId, fallback)
            }
            return false
        }
        val canPromote = runCatching { canPromotePrimary() }.getOrElse { error ->
            runCatching { onFailureLog("Foreground promotion precondition check failed", error) }
            false
        }
        if (!canPromote) {
            runCatching { onFailureLog("Primary foreground promotion preconditions not met", null) }
            satisfy(service, notificationId, notification)
            return false
        }
        return try {
            promotePrimary(notification)
            true
        } catch (error: Throwable) {
            runCatching { onFailureLog("Unable to enter foreground", error) }
            satisfy(service, notificationId, notification)
            false
        }
    }
}
