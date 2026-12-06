package com.chris.mingalarpar

import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.platform.LocalContext
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import com.chris.mingalarpar.utils.appupdate.AppUpdateRuntime
import com.chris.mingalarpar.utils.appupdate.UpdateDialogUI
import com.chris.mingalarpar.navigation.AppNavigator
import com.chris.mingalarpar.ui.theme.MingalarParTaxiTheme
import com.chris.mingalarpar.viewmodels.*
import com.chris.mingalarpar.viewmodels.meter.MeterViewModel
import com.taxi.core.repository.AppVersionRepository
import com.chris.mingalarpar.utils.ActiveDriverPresenceManager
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
    private val meterViewModel: MeterViewModel get() = com.chris.mingalarpar.viewmodels.meter.MeterRuntime.get(applicationContext)
    private val appVersionRepository = AppVersionRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoredFromSystem = savedInstanceState != null
        // Configure true transparent edge-to-edge before Compose content so Android 7-16
        // match the enforced Android 15/16 behavior without deprecated opaque bar colors.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        com.chris.mingalarpar.navigation.NotificationTapRouteStore.capture(intent)
        com.chris.mingalarpar.utils.AppAudioRegistry.init(applicationContext)

        FirebaseApp.initializeApp(this)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        setContent {
            val meterEpoch = com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collectAsState().value
            val activeMeter = remember(meterEpoch) { meterViewModel }
            val isMeterTracking = activeMeter.isTracking.collectAsState().value
            val openTripReceipt = activeMeter.tripReceiptData.collectAsState().value
            val allOrders = orderViewModel.allOrders.collectAsState().value
            val currentUser = authViewModel.currentUserAccount.collectAsState().value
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
                AppUpdateRuntime.get(applicationContext)
            }
            val context = LocalContext.current
            // Keep the separate-window update dialog behind the branded intro.
            // Update checks still run in parallel and become visible immediately
            // after the intro completes or is skipped.
            val initialSkipIntro = remember(restoredFromSystem) {
                com.chris.mingalarpar.navigation.AppResumeStatePolicy.shouldSkipStartupIntro(
                    prefs = context.getSharedPreferences("MingalarParTaxiPrefs", android.content.Context.MODE_PRIVATE),
                    restoredFromSystem = restoredFromSystem
                )
            }
            val startupIntroVisible = remember { mutableStateOf(!initialSkipIntro) }
            CallMeResponsiveRoot {
                MingalarParTaxiTheme {
                    AppNavigator(
                        fusedLocationClient = fusedLocationClient,
                        authViewModel = authViewModel,
                        orderViewModel = orderViewModel,
                        chatViewModel = chatViewModel,
                        meterViewModel = activeMeter,
                        restoredFromSystem = restoredFromSystem,
                        onStartupIntroVisibilityChanged = { startupIntroVisible.value = it }
                    )
                    if (!startupIntroVisible.value) {
                        UpdateDialogUI(
                            updateManager = updateManager,
                            deferUpdatePrompt = deferUpdatePrompt
                        )
                    }
                }
            }

            LaunchedEffect(activeMeter) {
                activeMeter.initPersistentTracking(context)
                trackAppVersion(context)
            }
            LaunchedEffect(Unit) {
                // One lightweight server check per cold process start.
                updateManager.checkForUpdates(isManual = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Recover registration promptly after returning from location permission/settings.
        if (SharedTrackingData.isTracking) {
            com.chris.mingalarpar.utils.startAppRunningServiceSafely(applicationContext)
        }
        if (mandatoryUpdateHasResumedOnce) {
            AppUpdateRuntime.get(applicationContext).checkForUpdates(isManual = true)
        } else {
            mandatoryUpdateHasResumedOnce = true
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.chris.mingalarpar.navigation.NotificationTapRouteStore.capture(intent)
    }

    override fun onStart() {
        super.onStart()
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isFinishing) {
            com.chris.mingalarpar.navigation.AppResumeStatePolicy.markBackgrounded(applicationContext)
        }
        super.onStop()
    }

    override fun onDestroy() {
        val realExit = isFinishing && !isChangingConfigurations
        if (realExit) {
            com.chris.mingalarpar.navigation.AppResumeStatePolicy.clearTransientResumeState(applicationContext)
            com.chris.mingalarpar.utils.AppAudioRegistry.stopAllAppAudio()
        } else {
            com.chris.mingalarpar.utils.AppAudioRegistry.stopShortAudio()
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
