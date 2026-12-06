package com.chris.mingalarpar.ui.screens.finance

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.chris.mingalarpar.feature.finance.domain.FinanceAccessPolicy
import com.chris.mingalarpar.feature.finance.domain.FinanceRecordClassifier
import com.chris.mingalarpar.feature.finance.domain.FinanceSection
import com.taxi.core.models.RedeemCodeModel
import com.taxi.core.models.TopUpRecord
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.repository.StaffFinanceRepository
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.viewmodels.FinanceV2ViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CashCreditScreenV39(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit,
    financeV2ViewModel: FinanceV2ViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val access = remember(currentUserAccount?.role, currentUserAccount?.userId) {
        FinanceAccessPolicy.forAccount(currentUserAccount?.role, currentUserAccount?.userId)
    }
    val clipboardManager = remember {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val capabilities by BackendCapabilityRegistry.state.collectAsState()
    val v2State by financeV2ViewModel.state.collectAsState()

    var records by remember { mutableStateOf(emptyList<TopUpRecord>()) }
    var redeemCodes by remember { mutableStateOf(emptyList<RedeemCodeModel>()) }
    var walletHistory by remember { mutableStateOf(emptyList<Map<String, Any>>()) }
    val financeIdentityNames = rememberFinanceIdentityNames(records, redeemCodes)
    var selectedSectionIndex by remember { mutableIntStateOf(0) }
    var selectedApprovalQueue by remember { mutableStateOf(ApprovalQueue.DRIVER_WALLET_DEPOSIT) }
    var expandedImageUrl by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }

    // A reopened screen must force one full baseline even if repository cursors from
    // an older screen instance still exist.
    var hasDashboardBaseline by remember { mutableStateOf(false) }

    // The old screen downloaded the complete finance dashboard every 5 seconds.
    // Realtime is now the fast path; a conflated signal coalesces bursts from one
    // finance operation, and a slow safety refresh repairs rare missed events.
    val financeRefreshSignals = remember { Channel<Boolean>(Channel.CONFLATED) }

    fun refresh(showErrors: Boolean = false) {
        financeRefreshSignals.trySend(showErrors)
    }

    fun applyFinanceRealtimePayload(
        collection: String,
        payload: Map<String, Any>,
        deleted: Boolean
    ) {
        val documentId = payload["\$id"]?.toString().orEmpty()
        when (collection) {
            AppwriteClient.COL_TOPUPS -> {
                if (documentId.isBlank()) return refresh()
                records = if (deleted) {
                    records.filterNot { it.id == documentId }
                } else {
                    val updated = StaffFinanceRepository.topUpFromPayload(documentId, payload)
                    FinanceRecordClassifier.retainPendingWhenBounding(
                        listOf(updated) + records.filterNot { it.id == documentId },
                        historyLimit = 1000
                    )
                }
            }
            AppwriteClient.COL_REDEEMS -> {
                val code = payload["code"]?.toString().orEmpty()
                if (code.isBlank()) return refresh()
                redeemCodes = if (deleted) {
                    redeemCodes.filterNot { it.code == code }
                } else {
                    val previousName = redeemCodes.firstOrNull { it.code == code }
                        ?.createdByName.orEmpty()
                    val updated = StaffFinanceRepository.redeemFromPayload(
                        payload,
                        fallbackCreatedByName = previousName.ifBlank { "အမည်မသိ" }
                    )
                    (listOf(updated) + redeemCodes.filterNot { it.code == code })
                        .sortedByDescending { it.timestamp }
                        .take(1000)
                }
            }
            "WalletHistory" -> {
                if (payload["type"]?.toString() != "redeem_code") return
                if (documentId.isBlank()) return refresh()
                walletHistory = if (deleted) {
                    walletHistory.filterNot { it["\$id"]?.toString() == documentId }
                } else {
                    val updated = StaffFinanceRepository.walletHistoryFromPayload(documentId, payload)
                    (listOf(updated) + walletHistory.filterNot { it["\$id"]?.toString() == documentId })
                        .sortedByDescending { (it["timestamp"] as? Number)?.toLong() ?: 0L }
                        .take(1000)
                }
            }
        }
    }

    LaunchedEffect(access.canOpenCashCredit) {
        if (!access.canOpenCashCredit) return@LaunchedEffect
        financeRefreshSignals.trySend(false)
        while (isActive) {
            var showErrors = financeRefreshSignals.receive()
            delay(250L)
            while (true) {
                val queued = financeRefreshSignals.tryReceive().getOrNull() ?: break
                showErrors = showErrors || queued
            }
            val previousDashboard = if (hasDashboardBaseline) {
                StaffFinanceRepository.DashboardData(
                    records = records,
                    redeemCodes = redeemCodes,
                    redeemWalletHistory = walletHistory
                )
            } else {
                null
            }

            runCatching {
                val data = StaffFinanceRepository.loadDashboard(previous = previousDashboard).getOrThrow()
                val directWithdrawals = if (access.canUseDirectTransfer) {
                    StaffFinanceRepository.loadV39DirectTransferHistory().getOrThrow()
                } else {
                    emptyList()
                }
                data to directWithdrawals
            }
                .onSuccess { data ->
                    val (dashboard, directWithdrawals) = data
                    records = (dashboard.records + directWithdrawals)
                        .distinctBy { it.id }
                        .sortedByDescending { it.timestamp }
                    redeemCodes = dashboard.redeemCodes
                    walletHistory = dashboard.redeemWalletHistory
                    hasDashboardBaseline = true
                    loadError = null
                }
                .onFailure { error ->
                    loadError = FinanceUiErrorPolicy.userMessage(error.message)
                    if (showErrors) {
                        Toast.makeText(context, loadError, Toast.LENGTH_LONG).show()
                    }
                }
        }
    }

    LaunchedEffect(access.canOpenCashCredit) {
        if (!access.canOpenCashCredit) return@LaunchedEffect

        combine(
            AppSyncCoordinator.isForeground,
            AppSyncCoordinator.refreshVersion
        ) { foreground, version -> foreground to version }
            .distinctUntilChanged()
            .collect { (foreground, _) ->
                if (!foreground) return@collect

                when (AppSyncCoordinator.lastRequest.value.reason) {
                    "APP_FOREGROUND",
                    "NETWORK_AVAILABLE",
                    "AUTH_READY",
                    "MANUAL_REFRESH" -> financeRefreshSignals.trySend(false)
                }
            }
    }

    DisposableEffect(access.canOpenCashCredit) {
        if (!access.canOpenCashCredit) {
            onDispose { }
        } else {
            val collections = listOf(
                AppwriteClient.COL_TOPUPS,
                AppwriteClient.COL_REDEEMS,
                "WalletHistory"
            )
            val subscriptions = collections.mapNotNull { collection ->
                val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.$collection.documents"
                runCatching {
                    AppRealtimeHub.subscribe(channel) { event ->
                        @Suppress("UNCHECKED_CAST")
                        val payload = event.payload as? Map<String, Any>
                        if (payload == null) {
                            financeRefreshSignals.trySend(false)
                        } else {
                            val deleted = event.events.any { it.contains(".delete") }
                            scope.launch {
                                applyFinanceRealtimePayload(collection, payload, deleted)
                            }
                        }
                    }
                }.getOrNull()
            }
            onDispose {
                subscriptions.forEach { subscription -> runCatching { subscription.close() } }
            }
        }
    }

    LaunchedEffect(access.canOpenCashCredit) {
        if (!access.canOpenCashCredit) return@LaunchedEffect
        while (isActive) {
            // Realtime payloads are the fast path. A slow full refresh only repairs
            // the rare case where a socket event was missed across a network handoff.
            delay(1_800_000L)
            if (AppSyncCoordinator.isForeground.value) {
                financeRefreshSignals.trySend(false)
            }
        }
    }

    // V2-only finance data refresh is explicit from the UI.
    // Opening Wallet Management must not fire a background V39 request.

    LaunchedEffect(v2State.message, v2State.error) {
        val feedback = v2State.message ?: v2State.error
        if (!feedback.isNullOrBlank()) {
            Toast.makeText(context, FinanceUiErrorPolicy.userMessage(feedback), Toast.LENGTH_LONG).show()
            financeV2ViewModel.consumeFeedback()
        }
    }

    Scaffold(
        topBar = {
            androidx.compose.material3.CenterAlignedTopAppBar(
                title = {
                    Text(
                        "Wallet Management",
                        fontWeight = FontWeight.Bold,
                        color = com.chris.mingalarpar.ui.theme.MPBrand.White,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = com.chris.mingalarpar.ui.theme.MPBrand.White)
                    }
                },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(BackgroundColor)
                .padding(padding)
        ) {
            if (!access.canOpenCashCredit) {
                AccessDeniedContent()
                return@Column
            }

            val sections = access.sections
            LaunchedEffect(sections.size) {
                if (selectedSectionIndex !in sections.indices) selectedSectionIndex = 0
            }

            PrimaryScrollableTabRow(
                selectedTabIndex = selectedSectionIndex,
                containerColor = SurfaceColor,
                contentColor = PrimaryColor,
                edgePadding = 8.dp
            ) {
                sections.forEachIndexed { index, section ->
                    Tab(
                        selected = selectedSectionIndex == index,
                        onClick = { selectedSectionIndex = index },
                        text = {
                            Text(
                                sectionLabel(section),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                lineHeight = 14.sp,
                                maxLines = 2,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    )
                }
            }

val selectedFinanceSection = sections.getOrNull(selectedSectionIndex)
if (
    selectedFinanceSection == FinanceSection.APPROVALS ||
    selectedFinanceSection == FinanceSection.ADMIN_COMMISSION
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(
            onClick = {
                financeV2ViewModel.refresh(
                    cashWithdrawalEnabled = access.canReviewCashWithdrawals && capabilities.cashWithdrawalEnabled,
                    adminCommissionEnabled = access.canAccessAdminCommission && capabilities.adminCommissionEnabled
                )
            }
        ) {
            Text(
                com.chris.mingalarpar.utils.AppText.t("Refresh", "ပြန်လည်ရယူမည်"),
                fontWeight = FontWeight.Bold
            )
        }
    }
}

            loadError?.let { message ->
                Text(
                    text = message,
                    color = com.chris.mingalarpar.ui.theme.MPBrand.Danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            when (sections.getOrNull(selectedSectionIndex)) {
                FinanceSection.APPROVALS -> ApprovalSection(
                    identityNames = financeIdentityNames,
                    selectedQueue = selectedApprovalQueue,
                    onQueueSelected = { selectedApprovalQueue = it },
                    pendingDeposits = FinanceRecordClassifier.pendingDriverWalletDeposits(records),
                    cashWithdrawals = v2State.cashWithdrawals,
                    cashWithdrawalBackendEnabled = capabilities.cashWithdrawalEnabled,
                    isLoading = isLoading || v2State.isLoading,
                    reviewerUserId = currentUserAccount?.userId.orEmpty(),
                    reviewerName = currentUserAccount?.driverName.orEmpty().ifBlank { currentUserAccount?.role.orEmpty() },
                    onReviewDeposit = { record, approved ->
                        isLoading = true
                        scope.launch {
                            StaffFinanceRepository.reviewDriverWalletDeposit(
                                record = record,
                                approved = approved,
                                reviewerUserId = currentUserAccount?.userId.orEmpty()
                            )
                                .onSuccess {
                                    Toast.makeText(
                                        context,
                                        if (approved) "အတည်ပြုပြီးပါပြီ" else "ငြင်းပယ်လိုက်ပါပြီ",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refresh(showErrors = true)
                                }
                                .onFailure { error ->
                                    Toast.makeText(
                                        context,
                                        FinanceUiErrorPolicy.userMessage(error.message),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            isLoading = false
                        }
                    },
                    onReviewCashWithdrawal = { request, approved, payoutAttachment ->
                        financeV2ViewModel.reviewCashWithdrawal(
                            requestId = request.id,
                            approve = approved,
                            payoutAttachment = payoutAttachment,
                            reviewerUserId = currentUserAccount?.userId.orEmpty(),
                            reviewerName = currentUserAccount?.driverName.orEmpty().ifBlank { currentUserAccount?.role.orEmpty() }
                        )
                    },
                    onOpenImage = { expandedImageUrl = it }
                )

                FinanceSection.HISTORY -> FinanceHistorySection(
                    records = FinanceRecordClassifier.normalHistory(records),
                    redeemHistory = walletHistory,
                    onOpenImage = { expandedImageUrl = it }
                )

                FinanceSection.DIRECT_TRANSFER -> DirectWalletAdjustmentSection(
                    isLoading = isLoading,
                    onTransfer = { userId, amount, deposit ->
                        isLoading = true
                        scope.launch {
                            StaffFinanceRepository.directWalletAdjustment(userId, amount, deposit)
                                .onSuccess {
                                    Toast.makeText(
                                        context,
                                        if (deposit) "Wallet သို့ တိုက်ရိုက် ငွေဖြည့်ပြီးပါပြီ။ History တွင် ကြည့်နိုင်ပါသည်။"
                                        else "Wallet မှ တိုက်ရိုက် ငွေနှုတ်ပြီးပါပြီ။ History တွင် ကြည့်နိုင်ပါသည်။",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refresh(showErrors = true)
                                }
                                .onFailure { error ->
                                    Toast.makeText(context, FinanceUiErrorPolicy.userMessage(error.message), Toast.LENGTH_LONG).show()
                                }
                            isLoading = false
                        }
                    }
                )

                FinanceSection.REDEEM_CODES -> RedeemCodeSection(
                    identityNames = financeIdentityNames,
                    isLoading = isLoading,
                    redeemCodes = redeemCodes,
                    clipboardManager = clipboardManager,
                    context = context,
                    onGenerate = { amount ->
                        isLoading = true
                        scope.launch {
                            StaffFinanceRepository.generateRedeemCode(amount, currentUserAccount)
                                .onSuccess {
                                    Toast.makeText(context, "$amount Ks ကုတ်ထုတ်ပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                                    refresh(showErrors = true)
                                }
                                .onFailure { error ->
                                    Toast.makeText(
                                        context,
                                        FinanceUiErrorPolicy.userMessage(error.message),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            isLoading = false
                        }
                    }
                )

                FinanceSection.COIN_REDEEMABLE -> CoinAdminManagementSection(
                    currentAdmin = currentUserAccount
                )

                FinanceSection.ADMIN_COMMISSION -> AdminCommissionSection(
                    backendEnabled = capabilities.adminCommissionEnabled,
                    isLoading = v2State.isLoading,
                    currentAdminUserId = currentUserAccount?.userId.orEmpty(),
                    currentAdminName = currentUserAccount?.driverName.orEmpty().ifBlank { "Admin" },
                    dashboard = v2State.adminCommission,
                    onRequestClear = { amount ->
                        financeV2ViewModel.requestAdminCommissionClear(
                            amount = amount,
                            requesterUserId = currentUserAccount?.userId.orEmpty(),
                            requesterName = currentUserAccount?.driverName.orEmpty().ifBlank { "Admin" }
                        )
                    },
                    onApprove = { requestId ->
                        financeV2ViewModel.approveAdminCommissionClear(
                            requestId = requestId,
                            adminUserId = currentUserAccount?.userId.orEmpty(),
                            adminName = currentUserAccount?.driverName.orEmpty().ifBlank { "Admin" }
                        )
                    }
                )

                null -> Unit
            }
        }

        expandedImageUrl?.let { imageUrl ->
            FullScreenImageDialog(imageUrl = imageUrl) { expandedImageUrl = null }
        }
    }
}
