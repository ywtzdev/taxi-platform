package com.chris.mingalarpar.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.chris.mingalarpar.models.*
import com.chris.mingalarpar.ui.screens.auth.*
import com.chris.mingalarpar.ui.screens.admin.*
import com.chris.mingalarpar.ui.screens.superadmin.*
import com.chris.mingalarpar.ui.screens.monitor.*
import com.chris.mingalarpar.ui.screens.chat.*
import com.chris.mingalarpar.ui.screens.finance.*
import com.chris.mingalarpar.ui.screens.reports.*
import com.chris.mingalarpar.ui.screens.driver.dispatch.DispatchScreen
import com.chris.mingalarpar.ui.screens.customer.CustomerHomeScreen
import com.chris.mingalarpar.ui.screens.customer.CustomerWalletScreen
import com.chris.mingalarpar.ui.screens.customer.CoinRedeemScreen
import com.chris.mingalarpar.ui.screens.driver.meter.TaxiMeterApp
import com.chris.mingalarpar.ui.screens.sharedscreen.*
import com.chris.mingalarpar.viewmodels.AuthViewModel
import com.chris.mingalarpar.viewmodels.OrderViewModel
import com.chris.mingalarpar.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.FusedLocationProviderClient
import com.taxi.core.core.domain.AccountRole
import com.chris.mingalarpar.ui.screens.staff.StaffHubScreen
import com.chris.mingalarpar.ui.screens.staff.StaffHubRoleConfig
import com.chris.mingalarpar.ui.screens.staff.StaffReportAccessPolicy
import com.chris.mingalarpar.ui.screens.settings.GuideTermsScreen
import com.taxi.core.navigation.homeRouteForRole
import com.taxi.core.navigation.safeBack
import com.taxi.core.models.AppSettings
import com.taxi.core.models.ChatMessage
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount

fun NavGraphBuilder.authRoutes(
    navController: NavHostController,
    authViewModel: AuthViewModel,
    context: Context,
    prefs: SharedPreferences,
    currentPhone: String,
    currentProfile: DriverProfile?,
    displayUserAccount: UserAccount?
) {
    // Kept separate from MingalarParTaxiPrefs because logout/change-password clears auth prefs.
    val onboardingPrefs = context.getSharedPreferences(
        "MingalarParIntroPrefs",
        Context.MODE_PRIVATE
    )

    composable("SPLASH") {
        SplashScreen()
    }

    composable("PERMISSION_INTRO") {
        PermissionIntroScreen(
            onAccept = {
                val savedPhone = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
                if (savedPhone.isNotEmpty()) {
                    val deviceId = com.chris.mingalarpar.core.backend.DeviceIdentityStore.getOrCreate(context)
                    authViewModel.loginUser(savedPhone, deviceId)
                }
                val nextRoute = AppResumeStatePolicy.resolvePostPermissionDestination(prefs)
                navController.navigate(nextRoute) {
                    popUpTo(navController.graph.id) {
                        inclusive = true
                    }
                    launchSingleTop = true
                }
            },
            onDecline = { }
        )
    }

    composable("ACCOUNT_TYPE") {
        com.chris.mingalarpar.ui.screens.auth.AccountTypeScreen(
            onCustomer = {
                navController.navigate("CUSTOMER_REGISTER") { launchSingleTop = true }
            },
            onDriver = {
                navController.navigate("REGISTRATION_TERMS") { launchSingleTop = true }
            },
            onBack = { navController.popBackStack() }
        )
    }

    composable("CUSTOMER_REGISTER") {
        RegisterScreen(
            onBack = {
                navController.navigate("ACCOUNT_TYPE") {
                    popUpTo("CUSTOMER_REGISTER") { inclusive = true }
                }
            },
            onGoToLogin = {
                navController.navigate("LOGIN") {
                    popUpTo("CUSTOMER_REGISTER") { inclusive = true }
                }
            },
            initialRole = "Customer",
            roleLocked = true
        )
    }

    composable("DRIVER_REGISTER") {
        RegisterScreen(
            onBack = {
                navController.navigate("REGISTRATION_TERMS") {
                    popUpTo("DRIVER_REGISTER") { inclusive = true }
                }
            },
            onGoToLogin = {
                navController.navigate("LOGIN") {
                    popUpTo("DRIVER_REGISTER") { inclusive = true }
                }
            },
            initialRole = "Driver",
            roleLocked = true
        )
    }

    composable("WELCOME") {
        WelcomeScreen(
            onLogin = {
                onboardingPrefs.edit().putBoolean("onboarding_complete_v1", true).apply()
                navController.navigate("LOGIN")
            },
            onRegister = {
                navController.navigate("ACCOUNT_TYPE")
            }
        )
    }

    composable("GET_STARTED") {
        GetStartedScreen(
            onBack = {
                if (!navController.popBackStack()) {
                    navController.navigate("WELCOME") {
                        popUpTo(0)
                    }
                }
            },
            onCreateAccount = {
                navController.navigate("ACCOUNT_TYPE")
            },
            onLogin = {
                onboardingPrefs.edit().putBoolean("onboarding_complete_v1", true).apply()
                navController.navigate("LOGIN")
            }
        )
    }

    composable("REGISTRATION_TERMS") {
        val returnHome: () -> Unit = {
            navController.navigate("WELCOME") {
                popUpTo(0)
                launchSingleTop = true
            }
        }
        SoftwareTermsScreen(
            requireAcceptance = true,
            onAccept = {
                onboardingPrefs.edit().putBoolean("onboarding_complete_v1", true).apply()
                navController.navigate("DRIVER_REGISTER") {
                    popUpTo("REGISTRATION_TERMS") {
                        inclusive = true
                    }
                    launchSingleTop = true
                }
            },
            onDecline = returnHome,
            onBack = returnHome
        )
    }

    composable("SOFTWARE_TERMS") {
        SoftwareTermsScreen(
            requireAcceptance = false,
            onBack = {
                if (!navController.popBackStack()) {
                    navController.navigate("DRIVER_DASHBOARD") {
                        popUpTo(0)
                        launchSingleTop = true
                    }
                }
            }
        )
    }

    composable("REGISTER") {
        RegisterScreen(
            onBack = {
                if (!navController.popBackStack()) {
                    navController.navigate("WELCOME") {
                        popUpTo(0)
                    }
                }
            },
            onGoToLogin = {
                navController.navigate("LOGIN") {
                    popUpTo("REGISTER") {
                        inclusive = true
                    }
                }
            },
            initialRole = "Driver",
            roleLocked = true
        )
    }

    composable("LOGIN") {
        LoginScreen(
            authViewModel = authViewModel,
            onBack = {
                if (!navController.popBackStack()) {
                    navController.navigate("WELCOME") {
                        popUpTo(0)
                    }
                }
            },
            onRegister = {
                navController.navigate("ACCOUNT_TYPE")
            },
            onLoginSuccess = { account ->
                if (account.firstLogin) {
                    navController.navigate("CHANGE_PASSWORD") {
                        popUpTo(0)
                    }
                } else {
                    // Local account.vehicleClass may be stale; AppNavigatorEffects verifies the canonical server lock.
                    val nextScreen = when (account.role) {
                            "SuperAdmin", "Super Admin" -> "ADMIN_HUB"
                            "Admin" -> "ADMIN_HUB"
                            "Monitor" -> "MONITOR_HUB"
                            "Customer", "Passenger" -> "CUSTOMER_HOME"
                            else -> if (authViewModel.currentProfile.value != null) "DRIVER_DASHBOARD" else "PROFILE_SETUP"
                        }
navController.navigate(nextScreen) {
                        popUpTo(0)
                        launchSingleTop = true
                    }
                }
            }
        )
    }

    composable("CHANGE_PASSWORD") {
        ChangePasswordScreen(phone = currentPhone, authViewModel = authViewModel, onPasswordChanged = {
            val updatedAccount = authViewModel.currentUserAccount.value
            if (updatedAccount != null) {
                val nextScreen = when (updatedAccount.role) {
                    "SuperAdmin", "Super Admin", "Admin" -> "ADMIN_HUB"
                    "Monitor" -> "MONITOR_HUB"
                    "Customer", "Passenger" -> "CUSTOMER_HOME"
                    else -> if (authViewModel.currentProfile.value != null) "DRIVER_DASHBOARD" else "PROFILE_SETUP"
                }
                navController.navigate(nextScreen) {
                    popUpTo(0)
                    launchSingleTop = true
                }
            } else {
                authViewModel.logoutUser {
                    navController.navigate("LOGIN") { popUpTo(0) }
                }
            }
        })
    }
    composable("VEHICLE_CLASS_REQUIRED") {
        VehicleClassRequiredScreen(
            onCompleted = {
                val nextScreen =
                    if (com.taxi.core.core.domain.AccountRole.fromWire(displayUserAccount?.role) ==
                        com.taxi.core.core.domain.AccountRole.DRIVER && currentProfile == null
                    ) {
                        "PROFILE_SETUP"
                    } else {
                        homeRouteForRole(displayUserAccount?.role)
                    }
                navController.navigate(nextScreen) {
                    popUpTo("VEHICLE_CLASS_REQUIRED") { inclusive = true }
                    launchSingleTop = true
                }
            }
        )
    }

    composable("PROFILE_SETUP_SCREEN") {
        ProfileSetupScreen(
            phone = currentPhone,
            currentProfile = currentProfile,
            currentVehicleClass = displayUserAccount?.vehicleClass.orEmpty(),
            vehicleClassRequired =
                com.taxi.core.core.domain.AccountRole.fromWire(displayUserAccount?.role) ==
                    com.taxi.core.core.domain.AccountRole.DRIVER,
            onSave = { updatedProfile ->
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        )
    }
    composable("PROFILE_SETUP") {
        ProfileSetupScreen(
            phone = currentPhone,
            currentProfile = currentProfile,
            currentVehicleClass = displayUserAccount?.vehicleClass.orEmpty(),
            vehicleClassRequired =
                com.taxi.core.core.domain.AccountRole.fromWire(displayUserAccount?.role) ==
                    com.taxi.core.core.domain.AccountRole.DRIVER,
            onSave = {
                // ProfileSetupScreen already awaits the atomic server save.
                authViewModel.refreshCurrentAccount()
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        )
    }
}

fun NavGraphBuilder.adminRoutes(
    navController: NavHostController,
    context: Context,
    prefs: SharedPreferences,
    authViewModel: AuthViewModel,
    displayUserAccount: UserAccount?,
    currentProfile: DriverProfile?,
    allTrips: List<TripRecord>,
    allOrders: List<RideOrder>,
    adminHistoryOrders: List<RideOrder>,
    unreadChatCount: Int,
    unreadAdminChatCount: Int,
    safeNavigate: (String) -> Unit,
    handleRefresh: () -> Unit
) {
    val logoutAction: () -> Unit = { authViewModel.logoutUser { prefs.edit().clear().commit(); navController.navigate("LOGIN") { popUpTo(0) } } }

    composable("ANNOUNCEMENT_ADMIN") {
        if (AccountRole.fromWire(displayUserAccount?.role) in setOf(AccountRole.ADMIN, AccountRole.SUPER_ADMIN, AccountRole.MONITOR)) {
            com.chris.mingalarpar.feature.announcement.ui.AnnouncementAdminScreen(displayUserAccount) {
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        }
    }
    composable("APP_SETTINGS") {
        com.chris.mingalarpar.ui.screens.staff.StaffSettingsScreen(
            currentUserAccount = displayUserAccount,
            isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value,
            onBack = { navController.popBackStack() },
            onNavigate = safeNavigate
        )
    }
    composable("TICKER_BANNER_SETTINGS") {
        com.chris.mingalarpar.ui.screens.settings.TickerBannerSettingsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    composable("CUSTOMER_MANAGEMENT_SCREEN") {
        if (AccountRole.fromWire(displayUserAccount?.role) in setOf(AccountRole.ADMIN, AccountRole.SUPER_ADMIN, AccountRole.MONITOR)) {
            com.chris.mingalarpar.ui.screens.customer.CustomerManagementScreen(
                currentUserAccount = displayUserAccount, onBack = { navController.popBackStack() })
        }
    }
    composable("SUPER_ADMIN_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        AdminHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("ADMIN_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        AdminHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("MONITOR_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        MonitorHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("SUPER_ADMIN_MANAGE_USERS") { AdminManageUsersScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("SUPER_ADMIN_SETTINGS") { SuperAdminPriceSettingsScreen(currentSettings = AppSettings(), onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("ORDER_SETTINGS") {
        com.chris.mingalarpar.ui.screens.staff.OrderSettingsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    // TRANSFER_COMMISSION_V1
    composable("TRANSFER_RECORDS") {
        com.chris.mingalarpar.ui.screens.staff.TransferRecordsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    // MINGALARPAR_AUTO_FREEZE_SETTINGS_UI_V1
    composable("AUTO_FREEZE_SETTINGS") {
        com.chris.mingalarpar.ui.screens.staff.AutoFreezeSettingsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    composable("SUPER_ADMIN_REPORTS") {
        if (StaffReportAccessPolicy.canAccess(displayUserAccount?.userId)) {
            ComprehensiveReportsScreen(allOrders = allOrders, allTrips = allTrips, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, currentUserRole = displayUserAccount?.role)
        } else {
            LaunchedEffect(Unit) {
                Toast.makeText(context, "ဤအကောင့်တွင် Report ကြည့်ရှုခွင့်မရှိပါ။", Toast.LENGTH_SHORT).show()
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        }
    }
    composable("ADMIN_MANAGE_USERS") { AdminManageUsersScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("ADMIN_HISTORY_ORDERS") {
        AdminHistoryOrdersScreen(
            orders = adminHistoryOrders,
            trips = allTrips,
            currentRole = displayUserAccount?.role.orEmpty(),
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            onRefresh = handleRefresh
        )
    }
    composable("ADMIN_REPORTS") {
        if (StaffReportAccessPolicy.canAccess(displayUserAccount?.userId)) {
            ComprehensiveReportsScreen(allOrders = allOrders, allTrips = allTrips, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, currentUserRole = displayUserAccount?.role)
        } else {
            LaunchedEffect(Unit) {
                Toast.makeText(context, "ဤအကောင့်တွင် Report ကြည့်ရှုခွင့်မရှိပါ။", Toast.LENGTH_SHORT).show()
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        }
    }
    composable("STAFF_PORTAL_LIVE_MAP") {
        val portalRole = AccountRole.fromWire(displayUserAccount?.role)
        val portalConfig = when (portalRole) {
            AccountRole.SUPER_ADMIN -> StaffHubRoleConfig.SuperAdmin
            AccountRole.ADMIN -> StaffHubRoleConfig.Admin
            AccountRole.MONITOR -> StaffHubRoleConfig.Monitor
            else -> null
        }

        if (portalConfig != null) {
            StaffHubScreen(
                config = portalConfig,
                context = context,
                currentProfile = currentProfile,
                currentUserAccount = displayUserAccount,
                unreadChatCount = if (portalRole == AccountRole.SUPER_ADMIN) 0 else unreadChatCount,
                unreadAdminChatCount = if (portalRole == AccountRole.SUPER_ADMIN) 0 else unreadAdminChatCount,
                trips = allTrips,
                onNavigate = safeNavigate,
                onNavigateToDispatch = {
                    navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true }
                },
                onRefresh = handleRefresh,
                onLogout = logoutAction,
                initialShowLiveMap = true,
                onExitLiveMap = {
                    if (!navController.popBackStack()) {
                        navController.navigate("DRIVER_DASHBOARD") { launchSingleTop = true }
                    }
                }
            )
        } else {
            LaunchedEffect(Unit) {
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        }
    }

    composable("SAVED_LOCATIONS_SCREEN") {
        com.chris.mingalarpar.feature.locations.SavedLocationsScreen(
            currentRole = displayUserAccount?.role,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
}

fun NavGraphBuilder.driverRoutes(
    navController: NavHostController,
    context: Context,
    prefs: SharedPreferences,
    authViewModel: AuthViewModel,
    orderViewModel: OrderViewModel,
    meterViewModel: MeterViewModel,
    fusedLocationClient: FusedLocationProviderClient,
    currentPhone: String,
    displayUserAccount: UserAccount?,
    currentProfile: DriverProfile?,
    allOrders: List<RideOrder>,
    allTrips: List<TripRecord>,
    activeOrders: List<RideOrder>,
    iceOrders: List<RideOrder>,
    allPrivateMessages: Map<String, List<ChatMessage>>,
    privateUnreadCounts: Map<String, Int>,
    myOrdersUnreadCount: Int,
    unreadChatCount: Int,
    isOfflineMode: Boolean,
    onToggleOffline: () -> Unit,
    handleRefresh: () -> Unit,
    setOrderDialogData: (RideOrder?) -> Unit,
    setPrivateChatOrderId: (String) -> Unit,
    globalBannerMsg: String?,
    activeTrackedOrderId: String,
    currentLat: Double,
    currentLng: Double,
    currentBearing: Float,
    safeNavigate: (String) -> Unit
) {
    composable("NOTIFICATION_CENTER") {
        NotificationCenterScreen(
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            onOpenNotification = { notification ->
                val target = notification.route.ifBlank {
                    homeRouteForRole(displayUserAccount?.role)
                }
                if (target.startsWith("PRIVATE_CHAT_SCREEN_WITH_ID/")) {
                    val orderId = android.net.Uri.decode(target.substringAfterLast("/"))
                    setPrivateChatOrderId(orderId)
                    navController.navigate(target) { launchSingleTop = true }
                } else {
                    navController.navigate(target) { launchSingleTop = true }
                }
            }
        )
    }

    composable("WALLET_SCREEN") {
        TopUpScreen(
            authViewModel = authViewModel,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    // Compatibility aliases: old notifications/deep links still open the one Wallet surface.
    composable("TOP_UP_SCREEN") {
        TopUpScreen(
            authViewModel = authViewModel,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            initialTab = 0
        )
    }
    composable("CASH_WALLET_SCREEN") {
        TopUpScreen(
            authViewModel = authViewModel,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            initialTab = 1
        )
    }
    composable("CASH_CREDIT_SCREEN") { AdminCashCreditScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("MONITOR_CASH_CREDIT_SCREEN") { MonitorCashCreditScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("CUSTOMER_PROFILE_SCREEN") {
        com.chris.mingalarpar.ui.screens.customer.CustomerProfileScreen(
            account = displayUserAccount,
            onBack = { navController.popBackStack() },
            onSaved = { cid, name -> authViewModel.updateCustomerProfileDisplay(cid, name); navController.popBackStack() },
            onRelogin = { authViewModel.logoutUser {
                Toast.makeText(context, "ဖုန်းနံပါတ်အသစ်နှင့် ပြန်ဝင်ပါ", Toast.LENGTH_LONG).show()
                prefs.edit().clear().commit(); navController.navigate("LOGIN") { popUpTo(0) }
            } }
        )
    }
    composable("CUSTOMER_HISTORY_SCREEN") {
        com.chris.mingalarpar.ui.screens.customer.CustomerOrdersUxScreen(
            history = true, account = displayUserAccount, allOrders = allOrders,
            onBack = { navController.safeBack("CUSTOMER_HOME") },
            onTracking = { navController.navigate("CUSTOMER_HOME") { launchSingleTop = true } },
            onChat = { id -> navController.navigate("PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(id)}") { launchSingleTop = true } }
        )
    }
    composable("CUSTOMER_WALLET_SCREEN") {
        com.chris.mingalarpar.ui.screens.customer.CustomerWalletScreen(
            onBack = { navController.popBackStack() },
            onTopUp = { navController.navigate("TOP_UP_SCREEN") { launchSingleTop = true } } // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — CUSTOMER_TOPUP_ROUTE
        )
    }

    composable("CUSTOMER_HOME") {
        MoveTaskToBackOnRootBack(navController, context)
        com.chris.mingalarpar.ui.screens.customer.CustomerHomeScreen(
            currentUserAccount = displayUserAccount,
            allOrders = allOrders,
            onMyOrders = { navController.navigate("CUSTOMER_ORDERS_SCREEN") { launchSingleTop = true } },
            onOpenPrivateChat = { orderId ->
                if (orderId.isNotBlank()) navController.navigate(
                    "PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(orderId)}"
                ) { launchSingleTop = true }
            },
            onOpenSupportChat = { navController.navigate("CHAT_SCREEN") { launchSingleTop = true } },
            onHistory = { navController.navigate("CUSTOMER_HISTORY_SCREEN") { launchSingleTop = true } },
            onProfile = { navController.navigate("CUSTOMER_PROFILE_SCREEN") { launchSingleTop = true } },
            onWallet = { navController.navigate("CUSTOMER_WALLET_SCREEN") { launchSingleTop = true } },
            onNotifications = { navController.navigate("NOTIFICATION_CENTER") { launchSingleTop = true } },
            onLogout = { authViewModel.logoutUser { prefs.edit().clear().commit(); navController.navigate("LOGIN") { popUpTo(0) } } }
        )
    }

    composable("CUSTOMER_WALLET") {
        com.chris.mingalarpar.ui.screens.customer.CustomerWalletLegacyScreen(onBack = { navController.safeBack("CUSTOMER_HOME") },
            currentUserId = displayUserAccount?.userId.orEmpty(), currentPhone = currentPhone)
    }
    composable("CUSTOMER_TRIPS") {
        com.chris.mingalarpar.ui.screens.customer.CustomerTripsScreen(
            currentUserId = displayUserAccount?.userId.orEmpty(), currentPhone = currentPhone,
            onBack = { navController.safeBack("CUSTOMER_HOME") },
            onWallet = { safeNavigate("CUSTOMER_WALLET") },
            onOpenChat = { orderId ->
                setPrivateChatOrderId(orderId)
                navController.navigate("PRIVATE_CHAT_SCREEN") { launchSingleTop = true }
            }
        )
    }
    composable("COIN_REDEEM") {
        CoinRedeemScreen(onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("DISPATCH_SCREEN") { DispatchScreen(currentPhone = currentPhone, currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("ACTIVE_ORDERS") { OrderListScreen(title = com.chris.mingalarpar.utils.AppText.t("Active Orders", "လက်ရှိ Order များ"), orders = activeOrders, currentPhone = currentPhone, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onOrderSelected = { setOrderDialogData(it) }, onRefresh = handleRefresh) }
    composable("ICE_ORDERS") { OrderListScreen(title = "ရေခဲ Order များ", orders = iceOrders, currentPhone = currentPhone, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onOrderSelected = { setOrderDialogData(it) }, onRefresh = handleRefresh) }

    composable("CUSTOMER_ORDERS_SCREEN") {
        if (displayUserAccount?.role.equals("Customer", ignoreCase = true)) {
            com.chris.mingalarpar.ui.screens.customer.CustomerOrdersUxScreen(
                history = false, account = displayUserAccount, allOrders = allOrders,
                onBack = { navController.safeBack("CUSTOMER_HOME") },
                onTracking = { navController.navigate("CUSTOMER_HOME") { launchSingleTop = true } },
                onChat = { id -> navController.navigate("PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(id)}") { launchSingleTop = true } }
            )
        } else CustomerOrdersScreen(
            myPhone = currentPhone, allOrders = allOrders, privateMessages = allPrivateMessages, currentUserId = displayUserAccount?.userId ?: "", onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            onOrderSelected = { setOrderDialogData(it) }, onOpenChat = { orderId -> setPrivateChatOrderId(orderId); navController.navigate("PRIVATE_CHAT_SCREEN") { launchSingleTop = true } },
            allTrips = allTrips,
            onCancelOrder = { orderToCancel ->
                orderViewModel.cancelOrder(
                    order = orderToCancel,
                    cancelerName = currentProfile?.name ?: "Customer",
                    cancelerRole = "Order Creator",
                    cancelerPhone = currentPhone,
                    onResult = { success ->
                        if (success) {
                            Toast.makeText(
                                context,
                                "Order ကို ဖျက်သိမ်းလိုက်ပါပြီ",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        )
    }

    composable("HISTORY") { TripHistoryScreen(phone = currentPhone, allTrips = allTrips, allOrders = allOrders, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onRefresh = handleRefresh, onViewChat = { orderId -> setPrivateChatOrderId(orderId); navController.navigate("HISTORY_CHAT_VIEWER") { launchSingleTop = true } }) }

    composable("PERSONAL_REPORT") {
        com.chris.mingalarpar.ui.screens.reports.PersonalReportScreen(
            phone = currentPhone.ifBlank { displayUserAccount?.phone.orEmpty() },
            userId = displayUserAccount?.userId.orEmpty(),
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }

    composable("DRIVER_DASHBOARD") {
        MoveTaskToBackOnRootBack(navController, context)
        val currentLoc by com.chris.mingalarpar.utils.LocationTracker.currentLocation.collectAsState()
        val liveLat = currentLoc?.latitude ?: currentLat
        val liveLng = currentLoc?.longitude ?: currentLng
        val liveBearing = currentLoc?.takeIf { it.hasBearing() }?.bearing ?: currentBearing
        val globalSettings by meterViewModel.globalSettings.collectAsState()
        val isTracking by meterViewModel.isTracking.collectAsState()
        val trackingType by meterViewModel.trackingType.collectAsState()
        val isDongOrder by meterViewModel.isDongOrder.collectAsState()
        val dongPrice by meterViewModel.dongPrice.collectAsState()
        val distance by meterViewModel.trackingDistance.collectAsState()
        val fare by meterViewModel.trackingFare.collectAsState()
        val extraStops by meterViewModel.extraStops.collectAsState()
        val minusStops by meterViewModel.minusStops.collectAsState()
        val accWait by meterViewModel.accumulatedWaitSeconds.collectAsState()
        val isWaitRun by meterViewModel.isWaitingTimerRunning.collectAsState()
        val showWaitWarn by meterViewModel.showWaitingWarning.collectAsState()
        val startLatLng by meterViewModel.startLatLng.collectAsState()
        val tripStart by meterViewModel.tripStartTime.collectAsState()
        val routePath by meterViewModel.currentRoutePath.collectAsState()
        val routeSegments by meterViewModel.currentRouteSegments.collectAsState()

        val customerTrackedOrder = allOrders.firstOrNull { it.id == activeTrackedOrderId && it.customerPortalOrder }
        val presentedFare = if (customerTrackedOrder != null) com.chris.mingalarpar.utils.LiveFareDisplayPolicy.displayTotal(
            fareSubtotal = fare, distanceKm = distance, isTracking = isTracking,
            creatorCommission = com.chris.mingalarpar.utils.LiveFareDisplayPolicy.creatorCommission(
                trackingType, customerTrackedOrder, globalSettings, displayUserAccount?.userId.orEmpty())) else fare

        TaxiMeterApp(
            fusedLocationClient = fusedLocationClient, currentProfile = currentProfile, currentUserAccount = displayUserAccount,
            settings = globalSettings, activeCount = activeOrders.size, unreadChatCount = unreadChatCount,
            allOrders = allOrders, unreadPrivateCounts = privateUnreadCounts, globalBannerMsg = globalBannerMsg,
            allTrips = allTrips,
            isTracking = isTracking, trackingType = trackingType, isDongOrder = isDongOrder, dongPrice = dongPrice,
            distance = distance, fare = presentedFare, extraStops = extraStops, minusStops = minusStops,
            accumulatedWaitSeconds = accWait, isWaitingTimerRunning = isWaitRun, showWaitingWarning = showWaitWarn,
            onToggleWaitTimer = { meterViewModel.toggleWaitingTimer() }, onDismissWaitWarning = { meterViewModel.dismissWaitingWarning() },
            lastLocation = null, currentLat = liveLat, currentLng = liveLng, currentBearing = liveBearing,
            startLatLng = startLatLng, tripStartTime = tripStart, currentRoute = routePath, currentRouteSegments = routeSegments,
            isOfflineMode = isOfflineMode, onToggleOffline = onToggleOffline,
            // UI map callback is presentation-only.
            // The active trip service -> FIFO -> MeterViewModel path owns distance exactly once.
            onLocationUpdate = { _, _, _, _ -> Unit },
            onStartTracking = { type, orderId, isDong, price, serviceFee -> meterViewModel.startTracking(currentProfile?.phone ?: "", type, orderId, isDong, price, false, serviceFee) },
            onStopTracking = {
                val completedOrder = allOrders.find { it.id == activeTrackedOrderId }
                    ?: com.chris.mingalarpar.repository.ManualActiveTripCoordinator.cached(activeTrackedOrderId)
                meterViewModel.stopTracking(context, currentProfile, displayUserAccount, completedOrder)
            },
            activeTrackedOrderId = activeTrackedOrderId,
            onAddStop = { meterViewModel.addStop() }, onMinusStop = { meterViewModel.minusStop() },
            onNavigate = safeNavigate, onNavigateToHistory = { navController.navigate("HISTORY") { launchSingleTop = true } },
            onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } },
            onNavigateToMyOrders = { navController.navigate("CUSTOMER_ORDERS_SCREEN") { launchSingleTop = true } },
            onOpenPrivateChat = { oid -> setPrivateChatOrderId(oid); navController.navigate("PRIVATE_CHAT_SCREEN") { launchSingleTop = true } },
            onRefresh = handleRefresh,
            onBackToAdmin = if (displayUserAccount?.role in listOf("Admin", "SuperAdmin", "Super Admin", "Monitor")) {
                { val dest = if (displayUserAccount?.role == "Monitor") "MONITOR_HUB" else "ADMIN_HUB"; navController.navigate(dest) { popUpTo("DRIVER_DASHBOARD") { inclusive = true }; launchSingleTop = true } }
            } else null,
            myOrdersUnreadBadge = if (myOrdersUnreadCount > 0) "$myOrdersUnreadCount" else "",
            onLogout = { authViewModel.logoutUser { prefs.edit().clear().commit(); navController.navigate("LOGIN") { popUpTo(0) } } }
        )
    }
}

fun NavGraphBuilder.chatRoutes(
    navController: NavHostController,
    currentPhone: String,
    displayUserAccount: UserAccount?,
    currentProfile: DriverProfile?,
    allOrders: List<RideOrder>,
    privateChatOrderId: String,
    setPrivateChatOrderId: (String) -> Unit,
    meterViewModel: MeterViewModel
) {
    composable("ADMIN_GROUP_CHAT") {
        AdminGroupChatScreen(currentPhone = currentPhone, currentUserId = displayUserAccount?.userId ?: "", currentUserName = currentProfile?.name.takeIf { !it.isNullOrBlank() } ?: displayUserAccount?.role ?: "Driver", currentUserRole = displayUserAccount?.role ?: "Driver", onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("CHAT_SCREEN") {
        DriverSupportChatScreen(driverPhone = currentPhone,
            currentUserRole = displayUserAccount?.role ?: "Driver",
            currentUserId = displayUserAccount?.userId ?: "",
            currentUserName = currentProfile?.name ?: "Driver",
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("ADMIN_SUPPORT_SESSIONS") {
        AdminSupportSessionsScreen(
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            onNavigateToChat = { phone ->
                val safePhone = phone.trim()
                if (safePhone.isNotBlank()) {
                    navController.navigate("ADMIN_SUPPORT_CHAT_SCREEN/${android.net.Uri.encode(safePhone)}") {
                        launchSingleTop = true
                    }
                }
            },
            onNavigateToPrivateChat = { orderId ->
                val safeOrderId = orderId.trim()
                if (safeOrderId.isNotBlank()) {
                    setPrivateChatOrderId(safeOrderId)
                    navController.navigate("PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(safeOrderId)}") {
                        launchSingleTop = true
                    }
                }
            }
        )
    }
    composable("ADMIN_SUPPORT_CHAT_SCREEN/{phone}") { backStackEntry ->
        val phone = backStackEntry.arguments?.getString("phone") ?: ""
        AdminSupportChatScreen(driverPhone = phone, currentUserId = displayUserAccount?.userId ?: "", currentUserName = currentProfile?.name.takeIf { !it.isNullOrBlank() } ?: displayUserAccount?.role ?: "Admin", onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, currentUserPhone = currentPhone, currentUserRole = displayUserAccount?.role.orEmpty())
    }
    composable("PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}") { backStackEntry ->
        val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
        LaunchedEffect(orderId) { setPrivateChatOrderId(orderId) }
        PrivateChatScreen(orderId = orderId, currentPhone = currentPhone, currentUserId = displayUserAccount?.userId ?: "", allOrders = allOrders, currentRole = displayUserAccount?.role.orEmpty(), onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("PRIVATE_CHAT_SCREEN") {
        PrivateChatScreen(orderId = privateChatOrderId, currentPhone = currentPhone, currentUserId = displayUserAccount?.userId ?: "", allOrders = allOrders, currentRole = displayUserAccount?.role.orEmpty(), onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("GUIDE_TERMS") {
        val role = AccountRole.fromWire(displayUserAccount?.role)
        GuideTermsScreen(
            requireAcceptance = false,
            canEdit = role == AccountRole.ADMIN || role == AccountRole.SUPER_ADMIN,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    composable("HISTORY_CHAT_VIEWER") {
        HistoryChatViewerScreen(orderId = privateChatOrderId, allOrders = allOrders, currentRole = displayUserAccount?.role.orEmpty(), onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
}

@Composable
private fun MoveTaskToBackOnRootBack(
    navController: NavHostController,
    context: Context
) {
    BackHandler {
        if (navController.previousBackStackEntry != null) {
            navController.popBackStack()
        } else {
            context.findHostActivity()?.moveTaskToBack(true)
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
