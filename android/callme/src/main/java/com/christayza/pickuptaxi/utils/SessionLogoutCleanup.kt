package com.christayza.pickuptaxi.utils

import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.taxi.core.utils.DriverAvailability

/** Local only: never deletes RideOrder, TripRecord, wallet data or durable meter recovery. */
object SessionLogoutCleanup {
    fun run() {
        val context = SessionEventGate.appContext() ?: return
        AppSyncCoordinator.clearSessionIdentity()
        AppRealtimeHub.closeForLogout()
        GlobalChatListener.stopListening()
        GlobalChatListener.clearBanners()
        GlobalChatListener.currentUserPhoneGlobal = ""
        GlobalChatListener.currentUserRoleGlobal = ""
        AppNotificationCenter.stop(clearItems = true)
        com.christayza.pickuptaxi.feature.announcement.runtime.AnnouncementRuntime.stop()
        FcmTokenRegistrar.reset()
        FcmTokenSync.reset()
        IncomingOrderIntroPlayer.cancelAll()
        OrderAutoAudioPolicy.stopAll()
        AppAudioRegistry.stopAllAppAudio()
        ScheduledReminderAudio.stopAll()
        stopAlarmSound()
        ActiveDriverPresenceManager.clearSession()
        // Never call Context.stopService() while a startForegroundService() launch may be in flight;
        // every FGS routes stop through ForegroundServiceLifecycleGuard (stop-after-promote).
        runCatching { com.christayza.pickuptaxi.services.IncomingOrderOverlayService.dismissAll(context) }
        runCatching { com.christayza.pickuptaxi.services.TestOrderOverlayService.stopSafely(context) }
        runCatching { com.christayza.pickuptaxi.services.FloatingWidgetService.stop(context) }
        runCatching { com.christayza.pickuptaxi.services.DriverPresenceLocationService.stop(context) }
        runCatching { com.christayza.pickuptaxi.services.AppRunningService.requestStop(context) }
        runCatching { com.christayza.pickuptaxi.feature.announcement.service.AnnouncementPlaybackService.stopSafely(context) }
        runCatching { com.christayza.pickuptaxi.feature.ridelocation.CustomerPickupLocationService.stop(context) }
        runCatching { com.christayza.pickuptaxi.feature.ridelocation.DriverSnapshotService.stopSafely(context) }
        runCatching { NotificationManagerCompat.from(context).cancelAll() }
        context.getSharedPreferences("CallMeTaxiPrefs", Context.MODE_PRIVATE).edit()
            .remove("LOGGED_IN_PHONE")
            .remove("LOGGED_IN_USER_ID")
            .remove("USER_PHONE")
            .remove("phone")
            .remove("USER_ROLE")
            .remove("LAST_SCREEN")
            .remove(DriverAvailability.OFFLINE_KEY)
            .remove("CALLME_CUSTOMER_MODE")
            .remove("CALLME_CUSTOMER_NAME")
            .remove("CALLME_SAVED_PROOF_PHONE")
            .remove("CALLME_SAVED_PROOF")
            .remove("CALLME_SAVED_STARTED_AT")
            .remove("CALLME_CUSTOMER_PASSCODE_PROOF")
            .remove("CALLME_STAFF_PASSCODE_PROOF")
            .remove(com.christayza.pickuptaxi.navigation.AppResumeStatePolicy.KEY_LAST_BACKGROUND_AT_MS)
            .remove(com.christayza.pickuptaxi.navigation.AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE)
            .remove(com.christayza.pickuptaxi.navigation.AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE_AT_MS)
            .commit()
        context.getSharedPreferences("CallMeTaxiSync", Context.MODE_PRIVATE).edit().clear().commit()
    }
}
