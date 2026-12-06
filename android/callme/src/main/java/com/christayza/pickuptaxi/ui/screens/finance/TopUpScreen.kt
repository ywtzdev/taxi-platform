package com.christayza.pickuptaxi.ui.screens.finance

import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.christayza.pickuptaxi.R
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRules
import com.taxi.core.feature.finance.domain.CashWithdrawalStatus
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.formatKs
import com.christayza.pickuptaxi.viewmodels.AuthViewModel
import com.christayza.pickuptaxi.viewmodels.FinanceUIState
import com.christayza.pickuptaxi.viewmodels.FinanceV2ViewModel
import com.christayza.pickuptaxi.viewmodels.FinanceViewModel
import com.christayza.pickuptaxi.viewmodels.MyDepositStatus
import com.christayza.pickuptaxi.viewmodels.MyFinanceOverviewViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TextPrimary = Color(0xFF0A0A0A)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopUpScreen(
    authViewModel: AuthViewModel,
    onBack: () -> Unit,
    currentUserAccount: UserAccount? = null,
    initialTab: Int = 0,
    financeViewModel: FinanceViewModel = viewModel(),
    financeV2ViewModel: FinanceV2ViewModel = viewModel(),
    financeOverviewViewModel: MyFinanceOverviewViewModel = viewModel()
) {
    val context = LocalContext.current
    val clipboardManager = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    val historyDateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }

    val authCurrentUser by authViewModel.currentUserAccount.collectAsState()
    val currentProfile by authViewModel.currentProfile.collectAsState()
    val currentUser = currentUserAccount ?: authCurrentUser
    val financeOverviewState by financeOverviewViewModel.state.collectAsState()
    val userPhone = currentUser?.phone ?: ""
    val userId = currentUser?.userId ?: ""
    val driverName = currentProfile?.name.orEmpty().ifBlank { currentUser?.driverName.orEmpty().ifBlank { "Driver" } }
    // The routed display account carries
    // realtime cash updates. V39 is the secure snapshot fallback; raw auth is last.
    val cashWalletBalance = currentUserAccount?.cashWallet
        ?: financeOverviewState.overview?.cashWallet
        ?: authCurrentUser?.cashWallet
        ?: 0
    val capabilities by BackendCapabilityRegistry.state.collectAsState()
    val withdrawalEnabled = capabilities.cashWithdrawalEnabled

    var tabIndex by rememberSaveable(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    val pagerState = rememberPagerState(pageCount = { 2 })

    var amount by remember { mutableStateOf("") }
    var slipBitmap by remember { mutableStateOf<Bitmap?>(null) }

    var inputRedeemCode by remember { mutableStateOf("") }
    var confirmRedeemAmount by remember { mutableStateOf<Int?>(null) }
    var latestGeneratedCode by remember { mutableStateOf<String?>(null) }
    var withdrawalAmount by remember { mutableStateOf("") }
    var kpayNumber by remember { mutableStateOf("") }
    var confirmWithdrawal by remember { mutableStateOf(false) }

    val uiState by financeViewModel.uiState.collectAsState()
    val redeemHistory by financeViewModel.redeemHistory.collectAsState()
    val v2State by financeV2ViewModel.state.collectAsState()
    val isLoading = uiState is FinanceUIState.Loading || v2State.isLoading
    val withdrawalDraft = CashWithdrawalDraft(
        requesterName = driverName,
        requesterUserId = userId,
        requesterPhone = userPhone,
        amountText = withdrawalAmount,
        kpayNumber = kpayNumber
    )
    val withdrawalValidation = CashWithdrawalRules.validateDraft(withdrawalDraft, cashWalletBalance)

    LaunchedEffect(userPhone, userId, withdrawalEnabled) {
        if (userPhone.isNotEmpty()) {
            financeViewModel.loadRedeemHistory(userPhone)
            financeOverviewViewModel.refresh()
        }
        if (withdrawalEnabled) {
            financeV2ViewModel.refresh(cashWithdrawalEnabled = true, adminCommissionEnabled = false)
        }
    }

    LaunchedEffect(uiState) {
        when (uiState) {
            is FinanceUIState.Success -> {
                val state = uiState as FinanceUIState.Success
                Toast.makeText(context, state.message, Toast.LENGTH_LONG).show()
                if (state.generatedCode != null) {
                    latestGeneratedCode = state.generatedCode
                }
                if (tabIndex == 0) {
                    amount = ""
                    slipBitmap = null
                }
                if (tabIndex == 2 && state.generatedCode == null) {
                    inputRedeemCode = ""
                }
                // Keep the user on Finance so the new Pending/Approved/Rejected history is visible.
                authViewModel.refreshCurrentAccount()
                financeOverviewViewModel.refresh()
                financeViewModel.resetState()
            }
            is FinanceUIState.Error -> {
                Toast.makeText(context, (uiState as FinanceUIState.Error).message, Toast.LENGTH_LONG).show()
                financeViewModel.resetState()
            }
            else -> {}
        }
    }

    LaunchedEffect(v2State.message, v2State.error) {
        val feedback = v2State.message ?: v2State.error
        if (!feedback.isNullOrBlank()) {
            Toast.makeText(context, feedback, Toast.LENGTH_LONG).show()
            if (v2State.message != null) {
                withdrawalAmount = ""
                kpayNumber = ""
                authViewModel.refreshCurrentAccount()
                financeOverviewViewModel.refresh()
            }
            financeV2ViewModel.consumeFeedback()
        }
    }

    LaunchedEffect(financeOverviewState.error) {
        financeOverviewState.error?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            financeOverviewViewModel.clearError()
        }
    }

    val slipScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        slipScope.launch {
            val scaled = runCatching { com.christayza.pickuptaxi.utils.ImageScale.decodeScaled(context, uri) }.getOrNull()
            if (scaled == null) Toast.makeText(context, "ပုံရွေးချယ်ရာတွင် အမှားရှိပါသည်", Toast.LENGTH_SHORT).show()
            else slipBitmap = scaled
        }
    }

    if (confirmWithdrawal) {
        AlertDialog(
            onDismissRequest = { confirmWithdrawal = false },
            title = { Text("Cash Wallet ငွေထုတ်ရန်", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${withdrawalAmount.toIntOrNull() ?: 0} Ks ကို request တင်ချိန်တွင် " +
                        "Cash Wallet မှ reserve/နှုတ်ထားမည်။ Reject ဖြစ်ပါက အလိုအလျောက် ပြန်ထည့်မည်။"
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmWithdrawal = false
                    financeV2ViewModel.submitCashWithdrawal(withdrawalDraft)
                }) { Text("Request တင်မည်") }
            },
            dismissButton = {
                TextButton(onClick = { confirmWithdrawal = false }) { Text("မလုပ်တော့ပါ") }
            }
        )
    }

    if (confirmRedeemAmount != null) {
        AlertDialog(
            onDismissRequest = { confirmRedeemAmount = null },
            title = { Text("အတည်ပြုရန်", fontWeight = FontWeight.Bold) },
            text = { Text("မိမိ၏ Cash Balance မှ ${confirmRedeemAmount} Ks အား ဖြတ်၍ Redeem Code ကို သေချာပေါက် ထုတ်လုပ်မည်လား?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRedeemAmount?.let { financeViewModel.generateRedeemCode(it, userPhone) }
                        confirmRedeemAmount = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor)
                ) { Text("ထုတ်မည်", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRedeemAmount = null }) { Text("မလုပ်တော့ပါ", color = PrimaryColor) }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ငွေကြေးစီမံရန် (Finance)", fontWeight = FontWeight.Bold, color = PrimaryColor) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = PrimaryColor) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding)) {
            PrimaryTabRow(selectedTabIndex = tabIndex, containerColor = SurfaceColor, contentColor = PrimaryColor) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("Bank Transfer", fontWeight = FontWeight.Bold, fontSize = 12.sp) })
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("Cash Wallet", fontWeight = FontWeight.Bold, fontSize = 12.sp) })
                Tab(selected = tabIndex == 2, onClick = { tabIndex = 2 }, text = { Text("Redeem Code", fontWeight = FontWeight.Bold, fontSize = 12.sp) })
            }

            if (tabIndex == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    // Compile-time resource references prevent runtime getIdentifier failures.
                    Image(
                        painter = painterResource(id = R.drawable.kpaylogo),
                        contentDescription = "KBZ Pay Logo",
                        modifier = Modifier.height(90.dp).align(Alignment.CenterHorizontally),
                        contentScale = ContentScale.Fit
                    )
                    Spacer(Modifier.height(16.dp))

                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().height(180.dp)) { page ->
                        Card(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFEEEEEE)), elevation = CardDefaults.cardElevation(2.dp)) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (page == 0) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
                                            clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("CallMeTaxi", "09000000103"))
                                            Toast.makeText(context, "ဖုန်းနံပါတ် Copy ကူးပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                                        }.padding(8.dp)) {
                                            Text("KBZ Pay - 09000000103", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = PrimaryColor)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = PrimaryColor, modifier = Modifier.size(20.dp))
                                        }
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text("Name - Ko Kyi Min Han", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.DarkGray)
                                    }
                                } else {
                                    Image(
                                        painter = painterResource(id = R.drawable.kpayqr),
                                        contentDescription = "KBZ Pay QR",
                                        modifier = Modifier.fillMaxSize().padding(4.dp),
                                        contentScale = ContentScale.Fit
                                    )
                                }
                            }
                        }
                    }

                    Row(Modifier.height(24.dp).fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        repeat(2) { iteration ->
                            val color = if (pagerState.currentPage == iteration) PrimaryColor else Color.LightGray
                            Box(modifier = Modifier.padding(4.dp).clip(CircleShape).background(color).size(8.dp))
                        }
                    }

                    OutlinedTextField(value = amount, onValueChange = { amount = it }, label = { Text("ငွေပမာဏ (အနည်းဆုံး ၅၀၀၀ Ks)", color = PrimaryColor) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Spacer(Modifier.height(16.dp))

                    Text("ငွေလွှဲပြေစာ (Screenshot) *မဖြစ်မနေထည့်ရန်", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp).background(Color.LightGray, RoundedCornerShape(8.dp)).clickable { imagePicker.launch("image/*") }, contentAlignment = Alignment.Center) {
                        if (slipBitmap != null) {
                            Image(bitmap = slipBitmap!!.asImageBitmap(), contentDescription = "", modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Default.AddAPhoto, "", modifier = Modifier.size(40.dp), tint = Color.White)
                        }
                    }

                    Spacer(Modifier.height(32.dp))

                    Button(
                        onClick = {
                            val amt = amount.toIntOrNull() ?: 0
                            if (amt < 5000) { Toast.makeText(context, "အနည်းဆုံး ၅၀၀၀ Ks သွင်းရပါမည်", Toast.LENGTH_SHORT).show(); return@Button }
                            if (slipBitmap == null) { Toast.makeText(context, "ပြေစာ Screenshot လိုအပ်ပါသည်", Toast.LENGTH_SHORT).show(); return@Button }

                            if (userId.isBlank() || userPhone.isBlank()) {
                                Toast.makeText(
                                    context,
                                    "အကောင့်အချက်အလက် မပြည့်စုံသေးပါ။ App ကိုပြန်ဝင်ပြီးမှ ငွေသွင်းပါ။",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@Button
                            }
                            financeViewModel.submitDeposit(
                                userId, userPhone, amt, driverName, slipBitmap!!,
                                currentUser?.role.orEmpty()
                            ) // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — ROLE_AWARE_FINANCE
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        enabled = !isLoading
                    ) { Text(if(isLoading) "လုပ်ဆောင်နေသည်..." else "ငွေသွင်းလွှာ တင်မည်", color = SecondaryColor, fontWeight = FontWeight.Bold, fontSize = 16.sp) }

                    Spacer(Modifier.height(32.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Deposit History & Status", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { financeOverviewViewModel.refresh() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh deposit history", tint = PrimaryColor)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val deposits = financeOverviewState.overview?.deposits.orEmpty()
                    when {
                        financeOverviewState.isLoading && financeOverviewState.overview == null -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        }
                        deposits.isEmpty() -> Text("ငွေသွင်းမှတ်တမ်း မရှိသေးပါ", color = Color.Gray)
                        else -> deposits.forEach { deposit ->
                            val label = when (deposit.status) {
                                MyDepositStatus.PENDING -> "Pending"
                                MyDepositStatus.APPROVED -> "Approved"
                                MyDepositStatus.REJECTED -> "Rejected"
                            }
                            val statusColor = when (deposit.status) {
                                MyDepositStatus.PENDING -> Color(0xFFEF6C00)
                                MyDepositStatus.APPROVED -> Color(0xFF2E7D32)
                                MyDepositStatus.REJECTED -> Color.Red
                            }
                            val date = if (deposit.timestamp > 0L) {
                                historyDateFormat.format(Date(deposit.timestamp))
                            } else ""
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(formatKs(deposit.amount), fontWeight = FontWeight.Bold, color = TextPrimary)
                                        Text(deposit.paymentMethod, color = Color.Gray, fontSize = 12.sp)
                                        if (date.isNotBlank()) Text(date, color = Color.Gray, fontSize = 11.sp)
                                    }
                                    Text(label, color = statusColor, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }

            } else if (tabIndex == 1) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = PrimaryColor.copy(alpha = 0.1f))) {
                        Column(modifier = Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.AccountBalanceWallet, contentDescription = "Wallet", modifier = Modifier.size(48.dp), tint = PrimaryColor)
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Cash Wallet Balance", fontSize = 16.sp, color = Color.Gray)
                            Text(text = formatKs(cashWalletBalance), fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, color = PrimaryColor)
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    CashWithdrawalRequestSection(
                        requesterName = driverName,
                        requesterUserId = userId,
                        amount = withdrawalAmount,
                        onAmountChange = { withdrawalAmount = it.filter(Char::isDigit) },
                        kpayNumber = kpayNumber,
                        onKpayNumberChange = { kpayNumber = it.filter(Char::isDigit).take(11) },
                        backendEnabled = withdrawalEnabled,
                        isLoading = isLoading,
                        validationMessage = withdrawalValidation.message,
                        canSubmit = withdrawalValidation.isValid,
                        onSubmit = { confirmWithdrawal = true }
                    )

                    val ownRequests = remember(v2State.cashWithdrawals, userId) {
                        v2State.cashWithdrawals.filter { it.requesterUserId == userId }
                    }
                    if (ownRequests.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Text("ငွေထုတ် Request မှတ်တမ်း", fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                        ownRequests.forEach { request ->
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text("${formatKs(request.amount)} → ${request.kpayNumber}", fontWeight = FontWeight.Bold)
                                    Text(
                                        when (request.status) {
                                            CashWithdrawalStatus.PENDING -> "စောင့်ဆိုင်းနေသည်"
                                            CashWithdrawalStatus.APPROVED -> "ငွေလွှဲပြီး / အတည်ပြုပြီး"
                                            CashWithdrawalStatus.REJECTED -> "ငြင်းပယ်ပြီး / ငွေပြန်ထည့်ပြီး"
                                        },
                                        color = when (request.status) {
                                            CashWithdrawalStatus.PENDING -> Color(0xFFEF6C00)
                                            CashWithdrawalStatus.APPROVED -> Color(0xFF2E7D32)
                                            CashWithdrawalStatus.REJECTED -> Color.Red
                                        }
                                    )
                                    WithdrawalPayoutSlip(request.payoutSlipUrl)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = PrimaryColor.copy(alpha = 0.08f))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("Redeem Code", fontWeight = FontWeight.Bold, color = PrimaryColor)
                            Text("Available Cash Wallet: ${formatKs(cashWalletBalance)}", color = Color.DarkGray, fontSize = 12.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))

                    Text("Redeem Code ထည့်သွင်းရန်", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = inputRedeemCode, onValueChange = { inputRedeemCode = it.uppercase(Locale.ROOT) },
                            label = { Text("ဥပမာ: TAXI-A1B2-C3D4") }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                            trailingIcon = {
                                IconButton(onClick = {
                                    clipboardManager.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { pasteText ->
                                        inputRedeemCode = pasteText.uppercase(Locale.ROOT)
                                    }
                                }) { Icon(Icons.Default.ContentPaste, "Paste", tint = PrimaryColor) }
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { financeViewModel.applyRedeemCode(
                                            inputRedeemCode.trim(), userPhone, userId,
                                            currentUser?.role.orEmpty()
                                        ) },
                            modifier = Modifier.height(54.dp), shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B)), enabled = !isLoading && inputRedeemCode.isNotEmpty()
                        ) { Text("ဖြည့်မည်", color = Color.White, fontWeight = FontWeight.Bold) }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(16.dp))

                    Text("Redeem Code အသစ်ထုတ်ရန်", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        listOf(5000, 10000, 20000).forEach { amt ->
                            Button(
                                onClick = {
                                    if (cashWalletBalance >= amt) confirmRedeemAmount = amt
                                    else Toast.makeText(context, "ငွေလုံလောက်မှုမရှိပါ", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor), enabled = !isLoading
                            ) { Text("$amt Ks", color = SecondaryColor) }
                        }
                    }

                    if (latestGeneratedCode != null) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9))) {
                            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Column {
                                    Text("သင်၏ Redeem Code:", fontSize = 14.sp, color = Color.Gray)
                                    Text(latestGeneratedCode!!, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = PrimaryColor)
                                }
                                IconButton(onClick = {
                                    clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("CallMeTaxi", latestGeneratedCode.orEmpty()))
                                    Toast.makeText(context, "Copy ကူးပြီးပါပြီ", Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Default.ContentCopy, "Copy", tint = PrimaryColor) }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                    Text("သင်ထုတ်ထားသော Redeem Code မှတ်တမ်းများ", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))

                    if (redeemHistory.isEmpty()) {
                        Text("မှတ်တမ်းမရှိသေးပါ", color = Color.Gray)
                    } else {
                        redeemHistory.forEach { obj ->
                            val c = obj["code"] as? String ?: ""
                            val amt = (obj["amount"] as? Number)?.toInt() ?: 0
                            val isUsed = obj["status"] as? String == "used"
                            val dateStr = historyDateFormat.format(Date((obj["timestamp"] as? Number)?.toLong() ?: 0L))

                            Card(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = if(isUsed) Color(0xFFF5F5F5) else Color.White),
                                elevation = CardDefaults.cardElevation(if (isUsed) 0.dp else 2.dp)
                            ) {
                                Row(modifier = Modifier.padding(16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text(c, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = if(isUsed) Color.Gray else PrimaryColor)
                                        Text(formatKs(amt), color = if(isUsed) Color.Gray else Color(0xFF2E7D32), fontWeight = FontWeight.ExtraBold)
                                        Text(dateStr, color = Color.Gray, fontSize = 11.sp)
                                    }
                                    Text(if(isUsed) "Used" else "Active", color = if(isUsed) Color.Red else Color(0xFF388E3C), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }
    }
}
