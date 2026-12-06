package com.chris.mingalarpar.utils

import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Local session cleanup only; orders, wallets and durable meter recovery stay intact. */
object SessionLogoutCleanup {
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun run() {
        val context = SessionEventGate.appContext() ?: return
        val logoutGeneration = SessionEventGate.generation()
        AppSyncCoordinator.clearSessionIdentity()
        FcmTokenSync.reset()
        FcmTokenRegistrar.reset()
        com.chris.mingalarpar.repository.AccountManagementRepository.clearSensitiveState()
        com.chris.mingalarpar.repository.ManageUsersSearchRepository.invalidateMemoryCache()
        com.chris.mingalarpar.repository.PersonalReportRepository.clearSessionCache()
        com.chris.mingalarpar.repository.TripDetailLoader.clearSessionCache()
        com.chris.mingalarpar.repository.ManualActiveTripCoordinator.clearSessionCache()
        GlobalChatListener.stopListening()
        GlobalChatListener.currentBannerMessage.value = null
        GlobalChatListener.currentUserPhoneGlobal = ""
        GlobalChatListener.currentUserRoleGlobal = ""
        AppNotificationCenter.stop(clearItems = true)
        com.chris.mingalarpar.feature.announcement.runtime.AnnouncementRuntime.stop(context)
        AppRealtimeHub.closeForLogout()
        AppAudioRegistry.stopAllAppAudio()
        com.chris.mingalarpar.ui.components.media.Base64ImageSupport.clearAll()
        runCatching { coil.Coil.imageLoader(context).memoryCache?.clear() }
        com.taxi.core.core.concurrency.AppCoroutineScopes.application.launch(Dispatchers.IO) {
            if (SessionEventGate.generation() == logoutGeneration && !SessionEventGate.isActive()) {
                runCatching { com.chris.mingalarpar.core.backend.BackendMedia.purge(context) }
                runCatching { coil.Coil.imageLoader(context).diskCache?.clear() }
            }
        }
        stopAlarmSound()
        ActiveDriverPresenceManager.clearSession()
        runCatching { com.chris.mingalarpar.services.IncomingOrderOverlayService.dismissAll(context) }
        runCatching { com.chris.mingalarpar.services.FloatingWidgetService.stop(context) }
        runCatching { com.chris.mingalarpar.services.DriverPresenceLocationService.stop(context) }
        runCatching { com.chris.mingalarpar.services.AppRunningService.requestStop(context) }
        runCatching { NotificationManagerCompat.from(context).cancelAll() }
        context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE).edit()
            .remove("LOGGED_IN_PHONE")
            .remove("LOGGED_IN_USER_ID")
            .remove("USER_PHONE")
            .remove("phone")
            .remove("USER_ROLE")
            .remove("LAST_SCREEN")
            .remove("CALLME_CUSTOMER_MODE")
            .remove("CALLME_CUSTOMER_NAME")
            .remove("MINGALARPAR_SAVED_PROOF_PHONE")
            .remove("MINGALARPAR_SAVED_PROOF")
            .remove("MINGALARPAR_SAVED_STARTED_AT")
            .remove("CALLME_CUSTOMER_PASSCODE_PROOF")
            .remove("CALLME_STAFF_PASSCODE_PROOF")
            .remove(com.chris.mingalarpar.navigation.AppResumeStatePolicy.KEY_LAST_BACKGROUND_AT_MS)
            .remove(com.chris.mingalarpar.navigation.AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE)
            .remove(com.chris.mingalarpar.navigation.AppResumeStatePolicy.KEY_LAST_RESUME_ROUTE_AT_MS)
            .commit()
        context.getSharedPreferences("MingalarParTaxiSync", Context.MODE_PRIVATE).edit().clear().commit()
    }
}
