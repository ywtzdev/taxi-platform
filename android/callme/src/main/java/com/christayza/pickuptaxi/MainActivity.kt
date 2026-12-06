package com.christayza.pickuptaxi

import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.christayza.pickuptaxi.viewmodels.meter.MeterRuntime
import com.christayza.pickuptaxi.utils.SessionEventGate
import androidx.compose.runtime.LaunchedEffect
import com.christayza.pickuptaxi.utils.appupdate.AppUpdateRuntime
import com.christayza.pickuptaxi.utils.appupdate.UpdateDialogUI
import com.christayza.pickuptaxi.navigation.AppNavigator
import com.christayza.pickuptaxi.ui.theme.CallMeTaxiTheme
import com.christayza.pickuptaxi.viewmodels.*
import com.taxi.core.repository.AppVersionRepository
import com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager
import com.taxi.core.utils.CallMeResponsiveRoot
import com.taxi.core.models.SharedTrackingData
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var mandatoryUpdateHasResumedOnce = false

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private val authViewModel: AuthViewModel by viewModels()
    private val orderViewModel: OrderViewModel by viewModels()
    private val chatViewModel: ChatViewModel by viewModels()
    private val appVersionRepository = AppVersionRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoredFromSystem = savedInstanceState != null
        com.christayza.pickuptaxi.navigation.NotificationTapRouteStore.capture(intent)
        // Configure true transparent edge-to-edge before Compose content so Android 7-16
        // match the enforced Android 15/16 behavior without deprecated opaque bar colors.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        com.christayza.pickuptaxi.utils.AppAudioRegistry.init(applicationContext)
        ActiveDriverPresenceManager.init(applicationContext)

        FirebaseApp.initializeApp(this)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        setContent {
            val meterEpoch by SessionEventGate.sessionEpoch.collectAsState()
            val meterViewModel = remember(meterEpoch) { MeterRuntime.get(applicationContext) }
            val isMeterTracking by meterViewModel.isTracking.collectAsState()
            val openTripReceipt by meterViewModel.tripReceiptData.collectAsState()
            val allOrders by orderViewModel.allOrders.collectAsState()
            val currentUser by authViewModel.currentUserAccount.collectAsState()
            val hasActiveAssignedOrder = remember(allOrders, currentUser?.phone, currentUser?.userId) {
                val phone = currentUser?.phone.orEmpty()
                val userId = currentUser?.userId.orEmpty()
                if (phone.isBlank() && userId.isBlank()) false
                else allOrders.any { order ->
                    com.taxi.core.utils.appupdate.AppUpdatePolicy.isActiveAssignedDriverOrder(
                        status = order.status,
                        iceOrder = order.iceOrder,
                        acceptedByPhone = order.acceptedBy,
                        acceptedById = order.acceptedById,
                        currentPhone = phone,
                        currentUserId = userId
                    )
                }
            }
            val deferUpdatePrompt = com.taxi.core.utils.appupdate.AppUpdatePolicy.shouldDeferBlockingPrompt(
                isMeterTracking = isMeterTracking || SharedTrackingData.isTracking,
                hasOpenTripReceipt = openTripReceipt != null,
                hasActiveAssignedOrder = hasActiveAssignedOrder
            )
            val updateManager = remember {
                com.christayza.pickuptaxi.utils.appupdate.AppUpdateRuntime
                    .get(applicationContext)
            }
            val context = LocalContext.current
            CallMeResponsiveRoot {
                CallMeTaxiTheme {
                    AppNavigator(
                        fusedLocationClient = fusedLocationClient,
                        authViewModel = authViewModel,
                        orderViewModel = orderViewModel,
                        chatViewModel = chatViewModel,
                        meterViewModel = meterViewModel,
                        restoredFromSystem = restoredFromSystem
                    )
                    UpdateDialogUI(
                        updateManager = updateManager,
                        deferUpdatePrompt = deferUpdatePrompt
                    )
                }
            }

            LaunchedEffect(Unit) {
                trackAppVersion(context)
                // One lightweight server check per cold process start.
                updateManager.checkForUpdates(isManual = true) /* CALLMETAXI_MANDATORY_UPDATE_COLD_START_V1 */
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Recover registration promptly after returning from location permission/settings.
        if (SharedTrackingData.isTracking) {
            com.christayza.pickuptaxi.utils.startAppRunningServiceSafely(applicationContext)
        }
        if (mandatoryUpdateHasResumedOnce) {
            com.christayza.pickuptaxi.utils.appupdate.AppUpdateRuntime
                .get(applicationContext)
                .checkForUpdates(isManual = true)
        } else {
            mandatoryUpdateHasResumedOnce = true
        }
    }

    override fun onNewIntent(intent: Intent) {

        super.onNewIntent(intent)

        setIntent(intent)

        com.christayza.pickuptaxi.navigation.NotificationTapRouteStore.capture(intent)

    }

    override fun onStart() {
        super.onStart()
        ActiveDriverPresenceManager.setAppVisible(true)
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isFinishing) {
            com.christayza.pickuptaxi.navigation.AppResumeStatePolicy.markBackgrounded(applicationContext)
        }
        ActiveDriverPresenceManager.setAppVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        val realExit = isFinishing && !isChangingConfigurations
        if (realExit) {
            com.christayza.pickuptaxi.navigation.AppResumeStatePolicy.clearTransientResumeState(applicationContext)
            com.christayza.pickuptaxi.utils.AppAudioRegistry.stopAllAppAudio()
        } else {
            com.christayza.pickuptaxi.utils.AppAudioRegistry.stopShortAudio()
        }
        if (realExit && !SharedTrackingData.isTracking) {
            ActiveDriverPresenceManager.removeForAppClose()
        }
        super.onDestroy()
    }

    private fun trackAppVersion(context: android.content.Context) {
        lifecycleScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            appVersionRepository.trackCurrentVersion(context.applicationContext)
        }
    }
}
