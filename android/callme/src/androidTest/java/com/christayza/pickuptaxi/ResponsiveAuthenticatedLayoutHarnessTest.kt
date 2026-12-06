package com.christayza.pickuptaxi
import androidx.compose.foundation.lazy.rememberLazyListState
import com.christayza.pickuptaxi.ui.screens.chat.PrivateChatScreenContent
import com.taxi.core.models.RideOrder
import com.taxi.core.models.ChatMessage

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.location.LocationServices
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.christayza.pickuptaxi.models.*
import com.christayza.pickuptaxi.navigation.IncomingOrderDialog
import com.christayza.pickuptaxi.ui.components.dialog.TripReceiptDialog
import com.christayza.pickuptaxi.ui.screens.admin.AdminHistoryOrdersScreen
import com.christayza.pickuptaxi.ui.screens.admin.AdminHubScreen
import com.christayza.pickuptaxi.ui.screens.admin.AdminManageUsersScreen
import com.christayza.pickuptaxi.ui.screens.auth.LoginScreen
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.DispatchScreen
import com.christayza.pickuptaxi.ui.screens.driver.meter.MeterDrawerContent
import com.christayza.pickuptaxi.ui.screens.driver.meter.TaxiMeterApp
import com.christayza.pickuptaxi.ui.screens.finance.CashWalletScreen
import com.christayza.pickuptaxi.ui.screens.finance.TopUpScreen
import com.christayza.pickuptaxi.ui.screens.monitor.MonitorHubScreen
import com.christayza.pickuptaxi.ui.screens.superadmin.PendingRegistrationSection
import com.christayza.pickuptaxi.ui.screens.superadmin.SuperAdminHubScreen
import com.christayza.pickuptaxi.ui.screens.superadmin.SuperAdminManageUsersScreen
import com.christayza.pickuptaxi.ui.screens.superadmin.SuperAdminPriceSettingsScreen
import com.christayza.pickuptaxi.ui.theme.CallMeTaxiTheme
import com.christayza.pickuptaxi.utils.appupdate.AppUpdateManager
import com.christayza.pickuptaxi.utils.appupdate.UpdateDialogUI
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.christayza.pickuptaxi.viewmodels.FinanceV2ViewModel
import com.christayza.pickuptaxi.viewmodels.FinanceViewModel
import com.christayza.pickuptaxi.viewmodels.OrderViewModel
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount

/**
 *
 * TEST-ONLY. This source lives under app/src/androidTest and is never packaged
 * into release builds. It renders real production Composables using fake/local
 * state while the emulator is offline. It does not click submit/accept/finance
 * mutation actions.
 */

// androidTest-only state adapter. It never exists in app/src/main.
private fun forceVisibleUpdateAvailableForLayoutTest(manager: AppUpdateManager) {
    val field = manager.javaClass.getDeclaredField("_updateState").apply {
        isAccessible = true
    }

    @Suppress("UNCHECKED_CAST")
    val flow = field.get(manager) as kotlinx.coroutines.flow.MutableStateFlow<Any?>

    val stateClass = Class.forName(
        "${manager.javaClass.packageName}.UpdateState\$UpdateAvailable"
    )
    val constructor = stateClass.declaredConstructors.firstOrNull { ctor ->
        ctor.parameterTypes.size == 2 &&
            (ctor.parameterTypes[1] == java.lang.Boolean.TYPE ||
                ctor.parameterTypes[1] == java.lang.Boolean::class.java)
    } ?: error("UpdateAvailable(settings, isHardForce) constructor not found")
    constructor.isAccessible = true

    val settingsClass = constructor.parameterTypes[0]
    val settingsConstructor = settingsClass.declaredConstructors.firstOrNull {
        it.parameterTypes.isEmpty()
    } ?: error("AppSettings no-arg/default constructor not found")
    settingsConstructor.isAccessible = true
    val settings = settingsConstructor.newInstance()

    runCatching {
        settingsClass.getDeclaredField("latestVersionName").apply {
            isAccessible = true
            set(settings, "99.99.99 Responsive Layout Test — အပ်ဒိတ်စာသား အလွန်ရှည်လျား စမ်းသပ်ချက်")
        }
    }
    runCatching {
        settingsClass.getDeclaredField("latestVersionCode").apply {
            isAccessible = true
            set(settings, Int.MAX_VALUE)
        }
    }
    runCatching {
        settingsClass.getDeclaredField("forceUpdate").apply {
            isAccessible = true
            set(settings, false)
        }
    }

    flow.value = constructor.newInstance(settings, false)
}

// androidTest-only readiness adapter. No production source references this helper.
private fun waitForPriceFormAccessibilityEditText(timeoutMs: Long = 30_000L): Int {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val uiAutomation = instrumentation.uiAutomation
    val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
    var lastCount = 0

    fun countEditTexts(node: android.view.accessibility.AccessibilityNodeInfo?): Int {
        if (node == null) return 0
        var total = if (
            node.className?.toString()?.contains("EditText", ignoreCase = true) == true
        ) 1 else 0
        for (index in 0 until node.childCount) {
            total += countEditTexts(node.getChild(index))
        }
        return total
    }

    while (android.os.SystemClock.elapsedRealtime() < deadline) {
        lastCount = runCatching {
            countEditTexts(uiAutomation.rootInActiveWindow)
        }.getOrDefault(0)
        if (lastCount > 0) return lastCount
        Thread.sleep(250L)
    }
    return lastCount
}

@RunWith(AndroidJUnit4::class)
class ResponsiveAuthenticatedLayoutHarnessTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val args
        get() = InstrumentationRegistry.getArguments()

    @Test
    fun renderSelectedSurfaceAndHold() {
        val surface = args.getString("surface") ?: "ADMIN_HOME"
        val holdMs = args.getString("holdMs")?.toLongOrNull()?.coerceIn(1000L, 30000L) ?: 8000L

        // AndroidComposeTestRule.setContent participates in Compose-test idling.
        // Realtime screens intentionally keep asynchronous work alive, so install
        // the real production composition directly on the owned test Activity.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeRule.activity.setContent {
                CallMeTaxiTheme {
                    SurfaceUnderTest(surface)
                }
            }
        }

        // Bounded first-frame settle; external Stage-B gates prove render health.
        when (surface) {
            "SUPERADMIN_PRICE" -> {
                val visibleEditTexts = waitForPriceFormAccessibilityEditText()
                Log.i(
                    "CallMeResponsiveHarness",
                    "READINESS:SUPERADMIN_PRICE:edittexts=$visibleEditTexts"
                )
            }
            "UPDATE_DIALOG" -> Thread.sleep(2000L)
            else -> Thread.sleep(1500L)
        }
        Log.i("CallMeResponsiveHarness", "READY:$surface")
        Thread.sleep(holdMs)

        // Dispose the real composition before test teardown so Realtime collectors
        // cannot keep the instrumentation lifecycle artificially busy.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            composeRule.activity.setContent { }
        }
        Thread.sleep(250L)
        Log.i("CallMeResponsiveHarness", "DONE:$surface")
    }

    @Composable
    private fun SurfaceUnderTest(surface: String) {
        val context = LocalContext.current

        val adminAccount = UserAccount(
            phone = "09000000001",
            role = "Admin",
            userId = "TEST-ADMIN",
            driverName = "Admin Responsive Tester",
            balance = 10000
        )
        val monitorAccount = UserAccount(
            phone = "09000000002",
            role = "Monitor",
            userId = "TEST-MONITOR",
            driverName = "Monitor Responsive Tester",
            balance = 10000
        )
        val superAccount = UserAccount(
            phone = "09000000003",
            role = "SuperAdmin",
            userId = "TEST-SUPER",
            driverName = "SuperAdmin Responsive Tester",
            balance = 10000
        )
        val driverAccount = UserAccount(
            phone = "09000000004",
            role = "Driver",
            userId = "TEST-DRIVER",
            driverName = "Driver Responsive Tester",
            balance = 10000
        )
        val driverProfile = DriverProfile(
            phone = "09000000004",
            name = "Driver Responsive Tester",
            licenseNo = "TEST-LICENSE-LONG-0000000001",
            carType = "Responsive Test Vehicle",
            carNo = "TEST-1234",
            township = "Very Long Responsive Township Name"
        )
        val longText = "Very long responsive layout stress text • " +
            "ရန်ကုန်မြို့တွင်း စမ်းသပ်လိပ်စာ အလွန်ရှည်လျားသော အချက်အလက် " +
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789"
        val fakeChatMessages = remember {
            listOf(
                ChatMessage(
                    id = "TEST-CHAT-1",
                    senderId = "TEST-DRIVER",
                    senderName = "Responsive Driver — အမည်ရှည် စမ်းသပ်သူ",
                    text = longText,
                    message = longText,
                    timestamp = 1L
                ),
                ChatMessage(
                    id = "TEST-CHAT-2",
                    senderId = "TEST-CUSTOMER",
                    senderName = "Customer Responsive Tester",
                    text = "Image + long text responsive test • မြန်မာစာ ရှည်လျား စမ်းသပ်ချက်",
                    message = "Image + long text responsive test • မြန်မာစာ ရှည်လျား စမ်းသပ်ချက်",
                    imageBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZJfQAAAAASUVORK5CYII=",
                    timestamp = 2L
                ),
                ChatMessage(
                    id = "TEST-CHAT-3",
                    senderId = "TEST-ADMIN",
                    senderName = "Admin Responsive Tester",
                    text = "ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789 • " + longText,
                    message = "ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789 • " + longText,
                    timestamp = 3L
                )
            )
        }

        val fakeTrip = TripRecord(
            id = "TEST-TRIP",
            driverPhone = driverProfile.phone,
            driverName = driverProfile.name,
            driverId = driverAccount.userId,
            carNo = driverProfile.carNo,
            startPoint = longText,
            endPoint = longText,
            distance = 123.45,
            cost = 987654,
            timestamp = 1L,
            visibleOrderId = "App-M999"
        )

        when (surface) {
            "PUBLIC_KEYBOARD" -> {
                val vm: AuthViewModel = viewModel()
                LoginScreen(
                    authViewModel = vm,
                    onBack = {},
                    onRegister = {},
                    onLoginSuccess = {}
                )
            }

            "DRIVER_FORM" -> DispatchScreen(
                currentPhone = driverAccount.phone,
                currentUserAccount = driverAccount,
                onBack = {}
            )

            "DRIVER_HOME" -> {
                val fused = remember(context) { LocationServices.getFusedLocationProviderClient(context) }
                TaxiMeterApp(
                    fusedLocationClient = fused,
                    currentProfile = driverProfile,
                    currentUserAccount = driverAccount,
                    settings = AppSettings(),
                    activeCount = 123,
                    unreadChatCount = 9,
                    allOrders = emptyList(),
                    unreadPrivateCounts = emptyMap(),
                    globalBannerMsg = longText,
                    isTracking = false,
                    trackingType = "",
                    isDongOrder = false,
                    dongPrice = 0,
                    distance = 0.0,
                    fare = 0,
                    extraStops = 0,
                    minusStops = 0,
                    accumulatedWaitSeconds = 0,
                    isWaitingTimerRunning = false,
                    showWaitingWarning = false,
                    onToggleWaitTimer = {},
                    onDismissWaitWarning = {},
                    lastLocation = null,
                    currentLat = 16.8053,
                    currentLng = 96.1561,
                    currentBearing = 0f,
                    startLatLng = null,
                    tripStartTime = 0L,
                    currentRoute = emptyList(),
                    isOfflineMode = true,
                    onToggleOffline = {},
                    onLocationUpdate = { _, _, _, _ -> },
                    onStartTracking = { _, _, _, _, _ -> },
                    onStopTracking = {},
                    activeTrackedOrderId = null,
                    onAddStop = {},
                    onMinusStop = {},
                    onNavigate = {},
                    onNavigateToHistory = {},
                    onNavigateToDispatch = {},
                    onNavigateToMyOrders = {},
                    onOpenPrivateChat = {},
                    onRefresh = {},
                    onBackToAdmin = null,
                    myOrdersUnreadBadge = "99+",
                    onLogout = {}
                )
            }

            "DRIVER_DRAWER" -> MeterDrawerContent(
                currentProfile = driverProfile,
                currentUserAccount = driverAccount,
                isEnglishMode = false,
                unreadChatCount = 99,
                activeCount = 123,
                myOrdersUnreadBadge = "99+",
                onToggleLanguage = {},
                isOfflineMode = true,
                onToggleOffline = {},
                onNavigate = {},
                onNavigateToHistory = {},
                onNavigateToMyOrders = {},
                onLogout = {},
                closeDrawer = {},
                onBackToAdmin = null
            )

            "PRIVATE_CHAT" -> {
                val meter: MeterViewModel = viewModel()
                val privateListState = rememberLazyListState()
                val fakePrivateOrder = RideOrder(
                    id = "TEST-ORDER",
                    customerPhone = "09000000009",
                    pickupAddress = longText,
                    dropoffAddress = longText,
                    status = "accepted",
                    acceptedBy = driverAccount.phone,
                    acceptedByName = driverAccount.driverName,
                    createdBy = "09000000009",
                    creatorId = "TEST-CREATOR",
                    creatorName = "Responsive Creator — အမည်ရှည်",
                    acceptedById = driverAccount.userId,
                    timestamp = 1L,
                    isManualTrip = false,
                    visibleOrderId = "App-M999",
                    multiStopArmed = false,
                    multiStopCompletedStops = 0,
                    multiStopChargeUnits = 0,
                    multiStopActiveStop = 0,
                )
                val fakePrivateMessages = remember(fakeChatMessages) {
                    fakeChatMessages + ChatMessage(
                        id = "TEST-CUSTOMER-CONTACTING",
                        senderId = "SYSTEM",
                        senderName = "System",
                        text = "Customer နှင့် ချိတ်ဆက်နေပါသည်။",
                        message = "Customer နှင့် ချိတ်ဆက်နေပါသည်။",
                        timestamp = 4L,
                        type = "customer_contacting"
                    )
                }
                PrivateChatScreenContent(
                    orderId = "TEST-ORDER",
                    currentPhone = driverAccount.phone,
                    currentUserId = driverAccount.userId,
                    meterViewModel = meter,
                    onBack = {},
                    order = fakePrivateOrder,
                    messages = fakePrivateMessages,
                    listState = privateListState,
                    activeLat = 16.8053,
                    activeLng = 96.1561,
                    currentLocationState = null
                )
            }

            "TRIP_RECEIPT" -> TripReceiptDialog(fakeTrip, onDismiss = {})

            "ADMIN_HOME" -> AdminHubScreen(
                context = context,
                currentProfile = driverProfile,
                currentUserAccount = adminAccount,
                unreadChatCount = 99,
                unreadAdminChatCount = 99,
                trips = listOf(fakeTrip),
                onNavigate = {},
                onNavigateToDispatch = {},
                onRefresh = {},
                onLogout = {}
            )

            "ADMIN_USERS" -> AdminManageUsersScreen(adminAccount, onBack = {})

            "ADMIN_HISTORY" -> AdminHistoryOrdersScreen(
                orders = emptyList(),
                trips = listOf(fakeTrip),
                currentRole = "Admin",
                onBack = {},
                onRefresh = {}
            )

            "MONITOR_HOME" -> MonitorHubScreen(
                context = context,
                currentProfile = driverProfile,
                currentUserAccount = monitorAccount,
                unreadChatCount = 99,
                unreadAdminChatCount = 99,
                trips = listOf(fakeTrip),
                onNavigate = {},
                onNavigateToDispatch = {},
                onRefresh = {},
                onLogout = {}
            )

            "SUPERADMIN_HOME" -> SuperAdminHubScreen(
                context = context,
                currentProfile = driverProfile,
                currentUserAccount = superAccount,
                unreadChatCount = 99,
                unreadAdminChatCount = 99,
                trips = listOf(fakeTrip),
                onNavigate = {},
                onNavigateToDispatch = {},
                onRefresh = {},
                onLogout = {}
            )

            "SUPERADMIN_USERS" -> SuperAdminManageUsersScreen(superAccount, onBack = {})

            "SUPERADMIN_PRICE" -> SuperAdminPriceSettingsScreen(
                currentSettings = AppSettings(),
                onBack = {}
            )

            "SUPERADMIN_PENDING" -> PendingRegistrationSection(
                currentReviewer = superAccount,
                onApproved = {}
            )

            "FINANCE_TOPUP" -> {
                val auth: AuthViewModel = viewModel()
                val finance: FinanceViewModel = viewModel()
                val financeV2: FinanceV2ViewModel = viewModel()
                TopUpScreen(
                    authViewModel = auth,
                    onBack = {},
                    financeViewModel = finance,
                    financeV2ViewModel = financeV2
                )
            }

            "FINANCE_WALLET" -> {
                val auth: AuthViewModel = viewModel()
                val finance: FinanceViewModel = viewModel()
                val financeV2: FinanceV2ViewModel = viewModel()
                CashWalletScreen(
                    authViewModel = auth,
                    onBack = {},
                    onNavigateToTopUp = {},
                    financeViewModel = finance,
                    financeV2ViewModel = financeV2
                )
            }

            "INCOMING_ORDER_DIALOG" -> {
                val orderVm: OrderViewModel = viewModel()
                IncomingOrderDialog(
                    context = context,
                    currentOrderDialog = RideOrder(),
                    currentPhone = driverAccount.phone,
                    currentProfile = driverProfile,
                    displayUserAccount = driverAccount,
                    currentLat = 16.8053,
                    currentLng = 96.1561,
                    orderViewModel = orderVm,
                    ignoredOrderIds = mutableListOf(),
                    setOrderDialogData = {},
                    setAcceptedOrderData = {}
                )
            }

            "UPDATE_DIALOG" -> {
                val manager = remember(context) {
                    AppUpdateManager(context as ComponentActivity)
                }
                remember(manager) {
                    forceVisibleUpdateAvailableForLayoutTest(manager)
                    true
                }
                UpdateDialogUI(manager)
            }

            else -> error("Unknown responsive harness surface: $surface")
        }
    }
}
