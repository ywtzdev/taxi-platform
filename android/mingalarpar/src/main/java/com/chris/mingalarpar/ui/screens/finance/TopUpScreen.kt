package com.chris.mingalarpar.ui.screens.finance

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRules
import com.taxi.core.feature.finance.domain.CashWithdrawalStatus
import com.chris.mingalarpar.ui.theme.BackgroundColor
import com.chris.mingalarpar.ui.theme.PrimaryColor
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.viewmodels.AuthViewModel
import com.chris.mingalarpar.viewmodels.FinanceUIState
import com.chris.mingalarpar.viewmodels.FinanceV2ViewModel
import com.chris.mingalarpar.viewmodels.FinanceViewModel
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import com.taxi.core.models.TopUpRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopUpScreen(
    authViewModel: AuthViewModel,
    onBack: () -> Unit,
    initialTab: Int = 0,
    financeViewModel: FinanceViewModel = viewModel(),
    financeV2ViewModel: FinanceV2ViewModel = viewModel()
) {
    val context = LocalContext.current
    val isEnglishMode = com.chris.mingalarpar.utils.AppLanguageState.isEnglish.value
    val clipboardManager = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
    val redeemDateFormat = remember { SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()) }

    val currentUser by authViewModel.currentUserAccount.collectAsState()
    val currentProfile by authViewModel.currentProfile.collectAsState()
    val isCustomer = currentUser?.role.equals("Customer", ignoreCase = true) ||
        currentUser?.role.equals("Passenger", ignoreCase = true)
    val userPhone = currentUser?.phone ?: ""
    val userId = currentUser?.userId ?: ""
    val driverName = currentProfile?.name.orEmpty().ifBlank { currentUser?.driverName.orEmpty().ifBlank { if (isCustomer) "Customer" else "Driver" } }
    val primaryWalletBalance = if (isCustomer) currentUser?.customerTripBalance ?: 0 else currentUser?.balance ?: 0
    val cashWalletBalance = primaryWalletBalance
    val capabilities by BackendCapabilityRegistry.state.collectAsState()
    val withdrawalEnabled = capabilities.cashWithdrawalEnabled

    var tabIndex by remember(initialTab, isCustomer) { mutableIntStateOf(if (isCustomer) 0 else initialTab.coerceIn(0, 2)) }
    val effectiveTabIndex = if (isCustomer) 0 else tabIndex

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
    val depositHistory by financeViewModel.depositHistory.collectAsState()
    val depositHistoryLoading by financeViewModel.depositHistoryLoading.collectAsState()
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

    LaunchedEffect(userId, userPhone) {
        if (userId.isNotBlank() || userPhone.isNotBlank()) {
            financeViewModel.loadDepositHistory(userId, userPhone)
        }
    }

    LaunchedEffect(userPhone, isCustomer) {
        if (!isCustomer && userPhone.isNotEmpty()) {
            financeViewModel.loadRedeemHistory(userPhone)
        }
    }

    LaunchedEffect(uiState) {
        when (uiState) {
            is FinanceUIState.Success -> {
                val state = uiState as FinanceUIState.Success
                Toast.makeText(context, state.message, Toast.LENGTH_LONG).show()
                if (state.generatedCode != null) {
                    latestGeneratedCode = state.generatedCode
                } else {
                    inputRedeemCode = ""
                    amount = ""
                    slipBitmap = null
                }
                financeViewModel.resetState()
                financeViewModel.loadDepositHistory(userId, userPhone)

                if (effectiveTabIndex == 0) {
                    onBack()
                }
            }
            is FinanceUIState.Error -> {
                Toast.makeText(context, FinanceUiErrorPolicy.userMessage((uiState as FinanceUIState.Error).message), Toast.LENGTH_LONG).show()
                financeViewModel.resetState()
            }
            else -> {}
        }
    }

    LaunchedEffect(v2State.message, v2State.error) {
        val feedback = v2State.message ?: v2State.error
        if (!feedback.isNullOrBlank()) {
            Toast.makeText(context, FinanceUiErrorPolicy.userMessage(feedback), Toast.LENGTH_LONG).show()
            if (v2State.message != null) {
                withdrawalAmount = ""
                kpayNumber = ""
                authViewModel.refreshCurrentAccount()
            }
            financeV2ViewModel.consumeFeedback()
        }
    }

    val slipScope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        slipScope.launch {
            val scaled = runCatching { com.chris.mingalarpar.utils.ImageScale.decodeScaled(context, uri) }.getOrNull()
            if (scaled == null) Toast.makeText(context, "ပုံရွေးချယ်ရာတွင် အမှားရှိပါသည်", Toast.LENGTH_SHORT).show()
            else slipBitmap = scaled
        }
    }

    if (confirmWithdrawal) {
        AlertDialog(
            onDismissRequest = { confirmWithdrawal = false },
            title = { Text("Wallet ငွေထုတ်ရန်", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${withdrawalAmount.toIntOrNull() ?: 0} Ks ကို request တင်ချိန်တွင် " +
                        "Wallet ငွေထုတ်လက်ကျန်မှ reserve/နှုတ်ထားမည်။ Reject ဖြစ်ပါက အလိုအလျောက် ပြန်ထည့်မည်။"
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmWithdrawal = false
                    financeV2ViewModel.submitCashWithdrawal(withdrawalDraft)
                },
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(com.chris.mingalarpar.utils.AppText.t("Submit request", "တောင်းဆိုချက် တင်မည်")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmWithdrawal = false }) { Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ")) }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }

    if (confirmRedeemAmount != null) {
        AlertDialog(
            onDismissRequest = { confirmRedeemAmount = null },
            title = { Text("အတည်ပြုရန်", fontWeight = FontWeight.Bold) },
            text = { Text("Wallet မှ ${confirmRedeemAmount} Ks အား ဖြတ်၍ Redeem Code ကို သေချာပေါက် ထုတ်လုပ်မည်လား?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRedeemAmount?.let { financeViewModel.generateRedeemCode(it, userPhone) }
                        confirmRedeemAmount = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                    shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                ) { Text("ထုတ်မည်", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRedeemAmount = null }) { Text(com.chris.mingalarpar.utils.AppText.t("Cancel", "မလုပ်တော့ပါ"), color = PrimaryColor) }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
            containerColor = com.chris.mingalarpar.ui.theme.MPBrand.SurfaceSoft
        )
    }

    Scaffold(
        topBar = {
            androidx.compose.material3.CenterAlignedTopAppBar(
                title = { Text("Wallet", fontWeight = FontWeight.Bold, color = com.chris.mingalarpar.ui.theme.MPBrand.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "", tint = com.chris.mingalarpar.ui.theme.MPBrand.White) } },
                colors = com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors()
            )
        },
        containerColor = com.chris.mingalarpar.ui.theme.BackgroundColor
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().background(BackgroundColor).padding(padding).consumeWindowInsets(padding)) {
            UnifiedWalletBalanceCard(balance = primaryWalletBalance)
            if (!isCustomer) {
                PrimaryTabRow(selectedTabIndex = tabIndex, containerColor = com.chris.mingalarpar.ui.theme.MPBrand.RedMist, contentColor = com.chris.mingalarpar.ui.theme.MPBrand.Red) {
                    Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text(if (isEnglishMode) "Deposit" else "ငွေသွင်း", fontWeight = FontWeight.Bold, fontSize = 13.sp) })
                    Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text(if (isEnglishMode) "Withdraw" else "ငွေထုတ်", fontWeight = FontWeight.Bold, fontSize = 13.sp) })
                    Tab(
                        selected = tabIndex == 2,
                        onClick = { tabIndex = 2 },
                        text = { Text(if (isEnglishMode) "Redeem Codes" else "Redeem ကုတ်များ", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                    )
                }
            }

            if (effectiveTabIndex == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    Spacer(Modifier.height(16.dp))

                    WalletPaymentProviderLogos()
                    Spacer(Modifier.height(12.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = com.chris.mingalarpar.ui.theme.MPBrand.RedMist),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                "KBZ Pay / Wave Pay",
                                color = PrimaryColor,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("MingalarParTaxi", "09000000102"))
                                        Toast.makeText(
                                            context,
                                            com.chris.mingalarpar.utils.AppText.t("Phone number copied", "ဖုန်းနံပါတ် ကူးယူပြီးပါပြီ"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "09000000102",
                                    color = com.chris.mingalarpar.ui.theme.MPBrand.Ink,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Black,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = PrimaryColor, modifier = Modifier.size(20.dp))
                            }
                            Text(
                                com.chris.mingalarpar.utils.AppText.t("Tap the number to copy", "ကူးယူရန် ဖုန်းနံပါတ်ကို နှိပ်ပါ"),
                                color = com.chris.mingalarpar.ui.theme.MPBrand.Muted,
                                fontSize = 11.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                com.chris.mingalarpar.utils.AppText.t("Account name", "အကောင့်အမည်"),
                                color = com.chris.mingalarpar.ui.theme.MPBrand.Muted,
                                fontSize = 12.sp
                            )
                            Text(
                                "Nyein Chan",
                                color = com.chris.mingalarpar.ui.theme.MPBrand.Ink,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 2,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }

                    OutlinedTextField(value = amount, onValueChange = { amount = it }, label = { Text("ငွေပမာဏ (အနည်းဆုံး ၅၀၀၀ Ks)", color = PrimaryColor) }, modifier = Modifier.fillMaxWidth(), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Spacer(Modifier.height(16.dp))

                    Text(com.chris.mingalarpar.utils.AppText.t("Transfer receipt screenshot *required", "ငွေလွှဲပြေစာ (ပုံရိပ်) *မဖြစ်မနေထည့်ရန်"), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    val slipImageBitmap = remember(slipBitmap) { slipBitmap?.asImageBitmap() }
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp).background(Color.LightGray, RoundedCornerShape(12.dp)).clickable { imagePicker.launch("image/*") }, contentAlignment = Alignment.Center) {
                        if (slipImageBitmap != null) {
                            Image(bitmap = slipImageBitmap, contentDescription = "", modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Default.AddAPhoto, "", modifier = Modifier.size(40.dp), tint = Color.White)
                        }
                    }

                    Spacer(Modifier.height(32.dp))

                    Button(
                        onClick = {
                            val amt = amount.toIntOrNull() ?: 0
                            if (amt < 5000) { Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Minimum top-up is 5,000 Ks.", "အနည်းဆုံး ၅၀၀၀ ကျပ် ငွေဖြည့်ရပါမည်"), Toast.LENGTH_SHORT).show(); return@Button }
                            if (slipBitmap == null) { Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Receipt screenshot is required.", "ပြေစာ ပုံရိပ် လိုအပ်ပါသည်"), Toast.LENGTH_SHORT).show(); return@Button }

                            if (userId.isBlank() || userPhone.isBlank()) {
                                Toast.makeText(
                                    context,
                                    "အကောင့် ID ဖတ်နေဆဲဖြစ်သည်။ ခဏအကြာ ပြန်ကြိုးစားပါ။",
                                    Toast.LENGTH_LONG
                                ).show()
                            } else {
                                slipBitmap?.let { financeViewModel.submitDeposit(userId, userPhone, amt, driverName, it, currentUser?.role.orEmpty()) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape,
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        enabled = !isLoading
                    ) { Text(if(isLoading) com.chris.mingalarpar.utils.AppText.t("Processing...", "လုပ်ဆောင်နေသည်...") else com.chris.mingalarpar.utils.AppText.t("Submit top-up request", "ငွေသွင်းလွှာ တင်မည်"), color = SecondaryColor, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
                    Spacer(Modifier.height(28.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isEnglishMode) "Deposit History & Status" else "ငွေသွင်းမှတ်တမ်းနှင့် အခြေအနေ",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        IconButton(onClick = { financeViewModel.loadDepositHistory(userId, userPhone) }) {
                            Icon(Icons.Default.Refresh, contentDescription = if (isEnglishMode) "Refresh deposit history" else "ငွေသွင်းမှတ်တမ်း ပြန်ခေါ်ရန်")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    when {
                        depositHistoryLoading -> Box(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator() }
                        depositHistory.isEmpty() -> Text(
                            if (isEnglishMode) "No deposit history yet" else "ငွေသွင်းမှတ်တမ်း မရှိသေးပါ",
                            color = Color.Gray,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                        )
                        else -> depositHistory.forEach { record ->
                            DepositHistoryStatusCard(record, isEnglishMode)
                            Spacer(Modifier.height(10.dp))
                        }
                    }
}

            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    if (tabIndex == 1) {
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

                    val ownRequests = v2State.cashWithdrawals.filter { it.requesterUserId == userId }
                    if (ownRequests.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Text(com.chris.mingalarpar.utils.AppText.t("Withdrawal request history", "ငွေထုတ် တောင်းဆိုချက် မှတ်တမ်း"), fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                        ownRequests.forEach { request ->
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape,
                                border = androidx.compose.foundation.BorderStroke(1.dp, com.chris.mingalarpar.ui.theme.MPBrand.Divider),
                                elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 2.dp)
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text("${request.amount} Ks → ${request.kpayNumber}", fontWeight = FontWeight.Bold)
                                    Text(
                                        when (request.status) {
                                            CashWithdrawalStatus.PENDING -> "စောင့်ဆိုင်းနေသည်"
                                            CashWithdrawalStatus.APPROVED -> "ငွေလွှဲပြီး / အတည်ပြုပြီး"
                                            CashWithdrawalStatus.REJECTED -> "ငြင်းပယ်ပြီး / ငွေပြန်ထည့်ပြီး"
                                        },
                                        color = when (request.status) {
                                            CashWithdrawalStatus.PENDING -> Color(0xFFEF6C00)
                                            CashWithdrawalStatus.APPROVED -> com.chris.mingalarpar.ui.theme.MPBrand.Success
                                            CashWithdrawalStatus.REJECTED -> com.chris.mingalarpar.ui.theme.MPBrand.Danger
                                        }
                                    )
                                    WithdrawalPayoutSlip(request.payoutSlipUrl)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))

                    }

if (tabIndex == 2) {
                    Text(com.chris.mingalarpar.utils.AppText.t("Enter redeem code", "ငွေဖြည့်ကုဒ် ထည့်သွင်းရန်"), fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = inputRedeemCode, onValueChange = { inputRedeemCode = it.uppercase(Locale.ROOT) },
                            label = { Text(com.chris.mingalarpar.utils.AppText.t("Example: TAXI-A1B2-C3D4", "ဥပမာ: TAXI-A1B2-C3D4")) }, modifier = Modifier.weight(1f), shape = com.chris.mingalarpar.ui.theme.MPBrand.FieldShape,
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
                            onClick = { financeViewModel.applyRedeemCode(inputRedeemCode.trim(), userPhone, userId) },
                            modifier = Modifier.height(54.dp), shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B)), enabled = !isLoading && inputRedeemCode.isNotEmpty()
                        ) { Text(com.chris.mingalarpar.utils.AppText.t("apply", "ဖြည့်မည်"), color = Color.White, fontWeight = FontWeight.Bold) }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(16.dp))

                    Text(com.chris.mingalarpar.utils.AppText.t("Create new redeem code", "ငွေဖြည့်ကုဒ် အသစ်ထုတ်ရန်"), fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5000, 10000, 20000).forEach { amt ->
                            Button(
                                onClick = {
                                    if (cashWalletBalance >= amt) confirmRedeemAmount = amt
                                    else Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Insufficient balance.", "ငွေလုံလောက်မှုမရှိပါ"), Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                                enabled = !isLoading,
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
                            ) { Text("${numberFormat.format(amt)} Ks", color = SecondaryColor, maxLines = 1, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                        }
                    }

                    if (latestGeneratedCode != null) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape) {
                            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Column {
                                    Text(com.chris.mingalarpar.utils.AppText.t("Your redeem code:", "သင်၏ ငွေဖြည့်ကုဒ်:"), fontSize = 14.sp, color = Color.Gray)
                                    Text(latestGeneratedCode!!, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = PrimaryColor)
                                }
                                IconButton(onClick = {
                                    clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("MingalarParTaxi", latestGeneratedCode.orEmpty()))
                                    Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Copied.", "ကူးယူပြီးပါပြီ"), Toast.LENGTH_SHORT).show()
                                }) { Icon(Icons.Default.ContentCopy, "Copy", tint = PrimaryColor) }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))
                    Text(com.chris.mingalarpar.utils.AppText.t("Your issued redeem code history", "သင်ထုတ်ထားသော ငွေဖြည့်ကုဒ် မှတ်တမ်းများ"), fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(16.dp))

                    if (redeemHistory.isEmpty()) {
                        Text(com.chris.mingalarpar.utils.AppText.t("No records yet.", "မှတ်တမ်းမရှိသေးပါ"), color = Color.Gray)
                    } else {
                        redeemHistory.forEach { obj ->
                            val c = obj["code"] as? String ?: ""
                            val amt = (obj["amount"] as? Number)?.toInt() ?: 0
                            val isUsed = obj["status"] as? String == "used"
                            val dateStr = redeemDateFormat.format(Date((obj["timestamp"] as? Number)?.toLong() ?: 0L))

                            Card(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                colors = CardDefaults.cardColors(containerColor = if(isUsed) Color(0xFFF5F5F5) else Color.White),
                                elevation = CardDefaults.cardElevation(if (isUsed) 0.dp else 2.dp),
                                shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape
                            ) {
                                Row(modifier = Modifier.padding(16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text(c, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = if(isUsed) Color.Gray else PrimaryColor)
                                        Text("${numberFormat.format(amt)} Ks", color = if(isUsed) Color.Gray else com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.ExtraBold)
                                        Text(dateStr, color = Color.Gray, fontSize = 11.sp)
                                    }
                                    Text(if(isUsed) com.chris.mingalarpar.utils.AppText.t("Used", "အသုံးပြုပြီး") else com.chris.mingalarpar.utils.AppText.t("Active", "အသုံးပြုနိုင်"), color = if(isUsed) com.chris.mingalarpar.ui.theme.MPBrand.Danger else com.chris.mingalarpar.ui.theme.MPBrand.Success, fontWeight = FontWeight.Bold, fontSize = 13.sp)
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
}

@Composable
private fun DepositHistoryStatusCard(
    record: TopUpRecord,
    isEnglishMode: Boolean
) {
    val normalizedStatus = record.status.trim().lowercase()
    val statusLabel = when (normalizedStatus) {
        "completed", "approved" -> if (isEnglishMode) "APPROVED" else "အတည်ပြုပြီး"
        "rejected" -> if (isEnglishMode) "REJECTED" else "ငြင်းပယ်ထားသည်"
        "pending" -> if (isEnglishMode) "PENDING" else "စောင့်ဆိုင်းဆဲ"
        else -> record.status.ifBlank {
            if (isEnglishMode) "PENDING" else "စောင့်ဆိုင်းဆဲ"
        }
    }

    val statusColor = when (normalizedStatus) {
        "completed", "approved" -> Color(0xFF2E7D32)
        "rejected" -> Color.Red
        else -> Color(0xFFEF6C00)
    }

    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val numberFormat = remember { NumberFormat.getNumberInstance(Locale.US) }
    val timeText = remember(record.timestamp) {
        runCatching { dateFormat.format(Date(record.timestamp)) }.getOrElse { "-" }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceColor)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${numberFormat.format(record.amount)} Ks",
                    fontWeight = FontWeight.ExtraBold,
                    color = PrimaryColor,
                    fontSize = 16.sp
                )
                Text(
                    statusLabel,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(timeText, color = Color.Gray, fontSize = 12.sp)
        }
    }
}

