package com.christayza.pickuptaxi.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.christayza.pickuptaxi.models.*
import com.christayza.pickuptaxi.ui.screens.auth.*
import com.christayza.pickuptaxi.ui.screens.admin.*
import com.christayza.pickuptaxi.ui.screens.superadmin.*
import com.christayza.pickuptaxi.ui.screens.monitor.*
import com.christayza.pickuptaxi.ui.screens.chat.*
import com.christayza.pickuptaxi.ui.screens.finance.*
import com.christayza.pickuptaxi.ui.screens.reports.*
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.DispatchScreen
import com.christayza.pickuptaxi.ui.screens.driver.meter.TaxiMeterApp
import com.christayza.pickuptaxi.ui.screens.sharedscreen.*
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.hashPasscode
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.christayza.pickuptaxi.viewmodels.OrderViewModel
import com.christayza.pickuptaxi.viewmodels.meter.MeterViewModel
import com.google.android.gms.location.FusedLocationProviderClient
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import com.taxi.core.core.domain.AccountRole
import com.christayza.pickuptaxi.ui.screens.staff.StaffHubScreen
import com.christayza.pickuptaxi.ui.screens.staff.StaffHubRoleConfig
import com.christayza.pickuptaxi.ui.screens.settings.GuideTermsScreen
import com.christayza.pickuptaxi.ui.screens.settings.NotificationSoundSettingsScreen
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
    composable("SPLASH") {
        SplashScreen()
    }

    composable("PERMISSION_INTRO") {
        PermissionIntroScreen(
            onAccept = {
                val savedPhone = prefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
                if (savedPhone.isNotEmpty()) {
                    val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
                    if (authViewModel.currentUserAccount.value == null) {
                        authViewModel.loginUser(savedPhone, deviceId)
                    }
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

    composable("WELCOME") {
        WelcomeScreen(
            onLogin = {
                navController.navigate("LOGIN")
            },
            onRegister = {
                navController.navigate("ACCOUNT_TYPE")
            }
        )
    }

    composable("STAFF_SETTINGS") {
        val settingsRole = displayUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase()
        val settingsConfig = when (settingsRole) {
            "superadmin", "superadminrole" -> com.christayza.pickuptaxi.ui.screens.staff.StaffHubRoleConfig.SuperAdmin
            "monitor", "monitorrole" -> com.christayza.pickuptaxi.ui.screens.staff.StaffHubRoleConfig.Monitor
            else -> com.christayza.pickuptaxi.ui.screens.staff.StaffHubRoleConfig.Admin
        }
        com.christayza.pickuptaxi.ui.screens.settings.StaffSettingsHubScreen(
            currentUserAccount = displayUserAccount,
            manageUsersRoute = settingsConfig.manageUsersRoute,
            pricingSettingsRoute = settingsConfig.pricingSettingsRoute,
            onNavigate = { route -> navController.navigate(route) { launchSingleTop = true } },
            onBack = { navController.popBackStack() }
        )
    }
    composable("TICKER_BANNER_SETTINGS") {
        com.christayza.pickuptaxi.ui.screens.settings.TickerBannerSettingsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    composable("TRANSFER_RECORDS") {
        com.christayza.pickuptaxi.ui.screens.staff.TransferRecordsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }
    composable("REGISTRATION_TERMS") {
        val returnToWelcome: () -> Unit = {
            navController.navigate("WELCOME") {
                popUpTo(0)
                launchSingleTop = true
            }
        }
        GuideTermsScreen(
            requireAcceptance = true,
            canEdit = false,
            onAccept = {
                navController.navigate("DRIVER_REGISTER") {
                    popUpTo("REGISTRATION_TERMS") { inclusive = true }
                    launchSingleTop = true
                }
            },
            onDecline = returnToWelcome,
            onBack = returnToWelcome
        )
    }

    composable("ACCOUNT_TYPE") {
        com.christayza.pickuptaxi.ui.screens.auth.AccountTypeScreen(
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
            }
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
                    val nextScreen = when (account.role) {
                        "SuperAdmin", "Super Admin" ->
                            "SUPER_ADMIN_HUB"
                        "Admin" -> "ADMIN_HUB"
                        "Monitor" -> "MONITOR_HUB"
                        "Customer" -> "CUSTOMER_HOME"
                        else ->
                            if (
                                authViewModel.currentProfile.value != null
                            ) {
                                "DRIVER_DASHBOARD"
                            } else {
                                "PROFILE_SETUP"
                            }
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
        val routeScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
        ChangePasswordScreen(phone = currentPhone, onPasswordChanged = { newPassStr ->
            val hashedPasscode = hashPasscode(newPassStr)
            routeScope.launch {
                try {
                    val updated = withContext(Dispatchers.IO) {
                        val query = AppwriteClient.databases.listDocuments(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_USERS,
                            queries = listOf(Query.equal("phone", currentPhone), Query.limit(1))
                        )
                        if (query.documents.isNotEmpty()) {
                            AppwriteClient.databases.updateDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_USERS,
                                documentId = query.documents.first().id,
                                data = mapOf("passcode" to hashedPasscode, "firstLogin" to false)
                            )
                            true
                        } else false
                    }
                    if (updated) {
                        Toast.makeText(context, "Passcode ပြောင်းလဲပြီးပါပြီ။", Toast.LENGTH_SHORT).show()
                        prefs.edit().clear().apply()
                        navController.navigate("LOGIN") { popUpTo(0) }
                    }
                } catch (e: Exception) {
                    Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }
    composable("PROFILE_SETUP_SCREEN") {
        ProfileSetupScreen(
            phone = currentPhone,
            currentProfile = currentProfile,
            onSave = { updatedProfile ->
                navController.safeBack(homeRouteForRole(displayUserAccount?.role))
            }
        )
    }
    composable("PROFILE_SETUP") {
        val routeScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
        ProfileSetupScreen(phone = currentPhone, currentProfile = currentProfile, onSave = { profile ->
            val deviceId = com.christayza.pickuptaxi.core.backend.DeviceIdentityStore.getOrCreate(context)
            routeScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val query = AppwriteClient.databases.listDocuments(
                            databaseId = AppwriteClient.DATABASE_ID,
                            collectionId = AppwriteClient.COL_DRIVERS,
                            queries = listOf(Query.equal("phone", currentPhone), Query.limit(1))
                        )

                        var profilePicUrl = profile.profilePicBase64
                        var finalBase64 = profile.profilePicBase64

                        if (profile.profilePicBase64.isNotEmpty() && profile.profilePicBase64.length > 500) {
                            val tempFile = File.createTempFile("profile", ".jpg", context.cacheDir)
                            try {
                                val bytes = Base64.decode(profile.profilePicBase64, Base64.DEFAULT)
                                FileOutputStream(tempFile).use { it.write(bytes) }

                                val uploadedFile = AppwriteClient.storage.createFile(
                                    bucketId = AppwriteClient.BUCKET_ID,
                                    fileId = ID.unique(),
                                    file = InputFile.fromFile(tempFile)
                                )
                                profilePicUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploadedFile.id}/view?project=${AppwriteClient.PROJECT_ID}"
                                finalBase64 = ""
                            } catch (_: Exception) {
                            } finally {
                                tempFile.delete()
                            }
                        }

                        val dataMap = mapOf(
                            "phone" to profile.phone, "name" to profile.name, "licenseNo" to profile.licenseNo,
                            "carType" to profile.carType, "carNo" to profile.carNo, "township" to profile.township,
                            "hasCng" to profile.hasCng, "profilePicBase64" to finalBase64, "profileImageUrl" to profilePicUrl
                        )

                        if (query.documents.isNotEmpty()) {
                            AppwriteClient.databases.updateDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, query.documents.first().id, dataMap)
                        } else {
                            AppwriteClient.databases.createDocument(AppwriteClient.DATABASE_ID, AppwriteClient.COL_DRIVERS, ID.unique(), dataMap)
                        }
                    }

                    authViewModel.loginUser(currentPhone, deviceId)
                    val nextScreen = when (displayUserAccount?.role) {
                        "SuperAdmin", "Super Admin" -> "SUPER_ADMIN_HUB"
                        "Admin" -> "ADMIN_HUB"
                        "Monitor" -> "MONITOR_HUB"
                        "Customer" -> "CUSTOMER_HOME"
                        else -> "DRIVER_DASHBOARD"
                    }
                    navController.navigate(nextScreen) { popUpTo("PROFILE_SETUP") { inclusive = true } }
                } catch (e: Exception) {
                    Toast.makeText(context, "Profile သိမ်းဆည်း၍မရပါ: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        })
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
    val logoutAction: () -> Unit = { authViewModel.logoutUser { prefs.edit().clear().apply(); navController.navigate("LOGIN") { popUpTo(0) } } }

    composable("SUPER_ADMIN_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        SuperAdminHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("ADMIN_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        AdminHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("MONITOR_HUB") {
        MoveTaskToBackOnRootBack(navController, context)
        MonitorHubScreen(context = context, currentProfile = currentProfile, currentUserAccount = displayUserAccount, unreadChatCount = unreadChatCount, unreadAdminChatCount = unreadAdminChatCount, trips = allTrips, onNavigate = safeNavigate, onNavigateToDispatch = { navController.navigate("DISPATCH_SCREEN") { launchSingleTop = true } }, onRefresh = handleRefresh, onLogout = logoutAction)
    }
    composable("SUPER_ADMIN_MANAGE_USERS") { SuperAdminManageUsersScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("SUPER_ADMIN_SETTINGS") {
        val pricingRole = displayUserAccount?.role.orEmpty()
            .replace(" ", "").replace("_", "").replace("-", "").lowercase()
        val pricingAllowed = pricingRole in setOf("admin", "adminrole", "superadmin", "superadminrole")
        if (pricingAllowed) {
            SuperAdminPriceSettingsScreen(
                currentSettings = AppSettings(),
                onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
            )
        } else {
            androidx.compose.material3.Text("Access denied")
        }
    }
    composable("SUPER_ADMIN_REPORTS") { ComprehensiveReportsScreen(allOrders = allOrders, allTrips = allTrips, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, currentUserRole = displayUserAccount?.role) }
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
    composable("ADMIN_REPORTS") { ComprehensiveReportsScreen(allOrders = allOrders, allTrips = allTrips, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, currentUserRole = displayUserAccount?.role) }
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
        com.christayza.pickuptaxi.feature.locations.SavedLocationsScreen(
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
    composable("FAKE_ORDER_SCREEN") {
        if (!com.christayza.pickuptaxi.ui.screens.fakeorder.FakeOrderAccess
                .canCreate(displayUserAccount?.userId)) {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                navController.popBackStack()
            }
        } else {
            com.christayza.pickuptaxi.ui.screens.fakeorder.FakeOrderScreen(
                currentUserAccount = displayUserAccount,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable("GUIDE_TERMS") {
        val role = AccountRole.fromWire(displayUserAccount?.role)
        GuideTermsScreen(
            requireAcceptance = false,
            canEdit = role == AccountRole.ADMIN || role == AccountRole.SUPER_ADMIN,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }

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

    // Both legacy entry routes land on the
    // same authoritative three-tab Finance screen and receive the realtime account.
    composable("NOTIFICATION_SOUND_SETTINGS") {
        NotificationSoundSettingsScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }

    composable("TOP_UP_SCREEN") {
        if (displayUserAccount?.role?.trim()?.equals("Customer", ignoreCase = true) == true) {
            LaunchedEffect(Unit) { navController.navigate("CUSTOMER_HOME") { popUpTo("TOP_UP_SCREEN") { inclusive = true }; launchSingleTop = true } }
        } else TopUpScreen(
            authViewModel = authViewModel,
            currentUserAccount = displayUserAccount,
            initialTab = 0,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    composable("CASH_WALLET_SCREEN") {
        if (displayUserAccount?.role?.trim()?.equals("Customer", ignoreCase = true) == true) {
            LaunchedEffect(Unit) { navController.navigate("CUSTOMER_HOME") { popUpTo("CASH_WALLET_SCREEN") { inclusive = true }; launchSingleTop = true } }
        } else TopUpScreen(
            authViewModel = authViewModel,
            currentUserAccount = displayUserAccount,
            initialTab = 1,
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    composable("CASH_CREDIT_SCREEN") { AdminCashCreditScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("MONITOR_CASH_CREDIT_SCREEN") { MonitorCashCreditScreen(currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("CUSTOMER_MANAGEMENT_SCREEN") {
        com.christayza.pickuptaxi.ui.screens.customer.CustomerManagementScreen(
            currentUserAccount = displayUserAccount,
            onBack = { navController.popBackStack() }
        )
    }

    composable("CUSTOMER_HOME") {
        MoveTaskToBackOnRootBack(navController, context)
        com.christayza.pickuptaxi.ui.screens.customer.CustomerHomeScreen(
            currentUserAccount = displayUserAccount,
            allOrders = allOrders,
            onMyOrders = { navController.navigate("CUSTOMER_ORDERS_SCREEN") { launchSingleTop = true } },
            onOpenPrivateChat = { orderId ->
                if (orderId.isNotBlank()) navController.navigate(
                    "CUSTOMER_PRIVATE_CHAT_SCREEN/${android.net.Uri.encode(orderId)}"
                ) { launchSingleTop = true }
            },
            onOpenSupportChat = { navController.navigate("CUSTOMER_SUPPORT_CHAT") { launchSingleTop = true } },
            onHistory = { navController.navigate("CUSTOMER_HISTORY_SCREEN") { launchSingleTop = true } },
            onProfile = { navController.navigate("CUSTOMER_PROFILE_SCREEN") { launchSingleTop = true } },
            onNotifications = { navController.navigate("NOTIFICATION_CENTER") { launchSingleTop = true } },
            onLogout = { authViewModel.logoutUser { prefs.edit().clear().commit(); navController.navigate("LOGIN") { popUpTo(0) } } }
        )
    }

    composable("DISPATCH_SCREEN") { DispatchScreen(currentPhone = currentPhone, currentUserAccount = displayUserAccount, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }) }
    composable("ACTIVE_ORDERS") { OrderListScreen(title = "လက်ရှိ Order များ", orders = activeOrders, currentPhone = currentPhone, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onOrderSelected = { setOrderDialogData(it) }, onRefresh = handleRefresh) }
    composable("ICE_ORDERS") { OrderListScreen(title = "ဖျက်သိမ်း Order များ", orders = iceOrders, currentPhone = currentPhone, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onOrderSelected = { setOrderDialogData(it) }, onRefresh = handleRefresh) }

    composable("CUSTOMER_PROFILE_SCREEN") {
        com.christayza.pickuptaxi.ui.screens.customer.CustomerProfileScreen(
            account = displayUserAccount,
            onBack = { navController.popBackStack() },
            onSaved = { cid, name -> authViewModel.updateCustomerProfileDisplay(cid, name); navController.popBackStack() },
            onRelogin = { authViewModel.logoutUser {
                Toast.makeText(context, "ဖုန်းနံပါတ်အသစ်နှင့် ပြန်ဝင်ပါ", Toast.LENGTH_LONG).show()
                prefs.edit().clear().apply(); navController.navigate("LOGIN") { popUpTo(0) }
            } }
        )
    }
    composable("CUSTOMER_HISTORY_SCREEN") {
        com.christayza.pickuptaxi.ui.screens.customer.CustomerOrdersUxScreen(
            history = true, account = displayUserAccount, allOrders = allOrders,
            onBack = { navController.safeBack("CUSTOMER_HOME") },
            onTracking = { navController.navigate("CUSTOMER_HOME") { launchSingleTop = true } },
            onChat = { id -> navController.navigate("PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(id)}") { launchSingleTop = true } }
        )
    }
    composable("CUSTOMER_ORDERS_SCREEN") {
        if (displayUserAccount?.role.equals("Customer", ignoreCase = true) ||
            prefs.getBoolean("CALLME_CUSTOMER_MODE", false) ||
            prefs.getString("USER_ROLE", "").orEmpty().equals("Customer", ignoreCase = true)) {
            com.christayza.pickuptaxi.ui.screens.customer.CustomerOrdersUxScreen(
                history = false, account = displayUserAccount?.takeIf { it.role.trim().equals("Customer", true) }, allOrders = allOrders,
                onBack = { navController.safeBack("CUSTOMER_HOME") },
                onTracking = { navController.navigate("CUSTOMER_HOME") { launchSingleTop = true } },
                onChat = { id -> navController.navigate("PRIVATE_CHAT_SCREEN_WITH_ID/${android.net.Uri.encode(id)}") { launchSingleTop = true } }
            )
        } else CustomerOrdersScreen(
            myPhone = currentPhone, allOrders = allOrders, privateMessages = allPrivateMessages, unreadPrivateCounts = privateUnreadCounts, currentUserId = displayUserAccount?.userId ?: "", onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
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
            },
            onCancelOrderWithPreStartCompensation = { orderToCancel ->
                orderViewModel.cancelOrderWithPreStartCompensation(
                    order = orderToCancel,
                    cancelerName = currentProfile?.name ?: "Customer",
                    cancelerRole = "Order Creator",
                    cancelerPhone = currentPhone,
                    onResult = {}
                )
            }
        )
    }

    composable("HISTORY") { TripHistoryScreen(phone = currentPhone, allTrips = allTrips, allOrders = allOrders, unreadPrivateCounts = privateUnreadCounts, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }, onRefresh = handleRefresh, onViewChat = { orderId -> setPrivateChatOrderId(orderId); navController.navigate("HISTORY_CHAT_VIEWER") { launchSingleTop = true } }) }

    composable("PERSONAL_REPORT") {
        com.christayza.pickuptaxi.ui.screens.reports.PersonalReportScreen(
            phone = currentPhone.ifBlank { displayUserAccount?.phone.orEmpty() },
            userId = displayUserAccount?.userId.orEmpty(),
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }

    composable("DRIVER_DASHBOARD") {
        MoveTaskToBackOnRootBack(navController, context)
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

        // Recover server stop state into the live meter.
        val activeMultiStopOrder = allOrders.find { it.id == activeTrackedOrderId }
        LaunchedEffect(activeTrackedOrderId, activeMultiStopOrder?.multiStopUpdatedAt, activeMultiStopOrder?.specialPricingJson, activeMultiStopOrder?.isDongOrder) {
            activeMultiStopOrder?.let { meterViewModel.syncCustomerFareMode(it); meterViewModel.syncMultiStopOrder(it) }
        }

        val callMeLiveCommissionOrder = allOrders.firstOrNull { it.id == activeTrackedOrderId }
        val callMeLiveCreatorCommission = com.christayza.pickuptaxi.utils.LiveFareDisplayPolicy.creatorCommission(
            trackingType = trackingType,
            activeOrder = callMeLiveCommissionOrder,
            settings = globalSettings,
            driverUserId = displayUserAccount?.userId.orEmpty()
        )
        val callMeLiveDisplayFare = com.christayza.pickuptaxi.utils.LiveFareDisplayPolicy.displayTotal(
            fareSubtotal = fare,
            distanceKm = distance,
            isTracking = isTracking,
            creatorCommission = callMeLiveCreatorCommission
        )

        TaxiMeterApp(
            fusedLocationClient = fusedLocationClient, currentProfile = currentProfile, currentUserAccount = displayUserAccount,
            settings = globalSettings, activeCount = activeOrders.size, unreadChatCount = unreadChatCount,
            allOrders = allOrders, unreadPrivateCounts = privateUnreadCounts, globalBannerMsg = globalBannerMsg,
            allTrips = allTrips,
            isTracking = isTracking, trackingType = trackingType, isDongOrder = isDongOrder, dongPrice = dongPrice,
            distance = distance, fare = callMeLiveDisplayFare, extraStops = extraStops, minusStops = minusStops,
            accumulatedWaitSeconds = accWait, isWaitingTimerRunning = isWaitRun, showWaitingWarning = showWaitWarn,
            onToggleWaitTimer = { meterViewModel.toggleWaitingTimer() }, onDismissWaitWarning = { meterViewModel.dismissWaitingWarning() },
            lastLocation = null, currentLat = currentLat, currentLng = currentLng, currentBearing = currentBearing,
            startLatLng = startLatLng, tripStartTime = tripStart, currentRoute = routePath, currentRouteSegments = routeSegments,
            isOfflineMode = isOfflineMode, onToggleOffline = onToggleOffline,
            // Service owns ordered meter fixes.
            onLocationUpdate = { _, _, _, _ -> },
            onStartTracking = { type, orderId, isDong, price, serviceFee -> meterViewModel.startTracking(currentProfile?.phone ?: "", type, orderId, isDong, price, false, serviceFee) },
            onStopTracking = {
                val completedOrder = allOrders.find { it.id == activeTrackedOrderId }
                    ?: com.christayza.pickuptaxi.repository.ManualActiveTripCoordinator.cached(activeTrackedOrderId)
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
                { val dest = if (displayUserAccount?.role?.contains("Super") == true) "SUPER_ADMIN_HUB" else if (displayUserAccount?.role == "Monitor") "MONITOR_HUB" else "ADMIN_HUB"; navController.navigate(dest) { popUpTo("DRIVER_DASHBOARD") { inclusive = true }; launchSingleTop = true } }
            } else null,
            myOrdersUnreadBadge = if (myOrdersUnreadCount > 0) "$myOrdersUnreadCount" else "",
            onLogout = { authViewModel.logoutUser { prefs.edit().clear().apply(); navController.navigate("LOGIN") { popUpTo(0) } } }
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
    composable("CUSTOMER_SUPPORT_CHAT") {
        DriverSupportChatScreen(
            driverPhone = displayUserAccount?.phone?.takeIf { it.isNotBlank() } ?: currentPhone,
            currentUserId = displayUserAccount?.userId.orEmpty(),
            currentUserName = displayUserAccount?.driverName?.takeIf { it.isNotBlank() } ?: "Customer",
            currentUserRole = "Customer",
            onBack = { navController.safeBack("CUSTOMER_HOME") }
        )
    }
    composable("CUSTOMER_PRIVATE_CHAT_SCREEN/{orderId}") { entry ->
        val orderId = entry.arguments?.getString("orderId").orEmpty()
        PrivateChatScreen(
            orderId = orderId,
            currentPhone = displayUserAccount?.phone?.takeIf { it.isNotBlank() } ?: currentPhone,
            currentUserId = displayUserAccount?.userId.orEmpty(), allOrders = allOrders,
            currentRole = "Customer", meterViewModel = meterViewModel,
            onBack = { navController.safeBack("CUSTOMER_HOME") }
        )
    }
    composable("CHAT_SCREEN") {
        DriverSupportChatScreen(
            driverPhone = currentPhone,
            currentUserId = displayUserAccount?.userId ?: "",
            currentUserName = if (displayUserAccount?.role.equals("Customer", ignoreCase = true)) displayUserAccount?.driverName?.takeIf { it.isNotBlank() } ?: "Customer" else currentProfile?.name?.takeIf { it.isNotBlank() } ?: "Driver",
            currentUserRole = displayUserAccount?.role ?: "Driver",
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    composable("ADMIN_SUPPORT_SESSIONS") {
        AdminSupportSessionsScreen(
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) },
            onNavigateToChat = { phone ->
                val safePhone = phone.trim()
                if (safePhone.isNotBlank()) {
                    navController.navigate("ADMIN_SUPPORT_CHAT_SCREEN/$safePhone") {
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
        AdminSupportChatScreen(
            driverPhone = phone,
            currentUserId = displayUserAccount?.userId ?: "",
            currentUserName = currentProfile?.name.takeIf { !it.isNullOrBlank() } ?: displayUserAccount?.role ?: "Admin",
            currentUserPhone = currentPhone,
            currentUserRole = displayUserAccount?.role ?: "Admin",
            onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) }
        )
    }
    composable("PRIVATE_CHAT_SCREEN_WITH_ID/{orderId}") { backStackEntry ->
        val orderId = backStackEntry.arguments?.getString("orderId") ?: ""
        LaunchedEffect(orderId) { setPrivateChatOrderId(orderId) }
        PrivateChatScreen(orderId = orderId, currentPhone = currentPhone, currentUserId = displayUserAccount?.userId ?: "", allOrders = allOrders, currentRole = displayUserAccount?.role.orEmpty(), meterViewModel = meterViewModel, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("PRIVATE_CHAT_SCREEN") {
        PrivateChatScreen(orderId = privateChatOrderId, currentPhone = currentPhone, currentUserId = displayUserAccount?.userId ?: "", allOrders = allOrders, currentRole = displayUserAccount?.role.orEmpty(), meterViewModel = meterViewModel, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
    }
    composable("HISTORY_CHAT_VIEWER") {
        HistoryChatViewerScreen(orderId = privateChatOrderId, allOrders = allOrders, onBack = { navController.safeBack(homeRouteForRole(displayUserAccount?.role)) })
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
