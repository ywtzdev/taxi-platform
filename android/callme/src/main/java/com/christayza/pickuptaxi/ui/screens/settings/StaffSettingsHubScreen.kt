package com.christayza.pickuptaxi.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.feature.settings.ActiveUserSettingsRepository
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.launch

private const val CALLME_GUIDE_TERMS_ROUTE = "GUIDE_TERMS"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StaffSettingsHubScreen(
    currentUserAccount: UserAccount?,
    manageUsersRoute: String?,
    pricingSettingsRoute: String?,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit
) {
    var showPhoneApprovals by remember { mutableStateOf(false) }
    if (showPhoneApprovals) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { showPhoneApprovals = false }) { Text("နောက်သို့") }
            Text("Customer ဖုန်းနံပါတ် ပြောင်းရန်အတည်ပြုချက်များ", style = MaterialTheme.typography.titleLarge)
            com.christayza.pickuptaxi.feature.customerflow.CustomerFlowQueue(staffPhoneQueue = true)
        }
        return
    }
    var specialScreen by remember { mutableStateOf(0) }
    if (specialScreen == 1) { SpecialPriceSettingsScreen(currentUserAccount) { specialScreen = 0 }; return }
    if (specialScreen == 2) { CustomerOrderSettingsScreen(currentUserAccount) { specialScreen = 0 }; return }
    var showActiveUserSettings by remember { mutableStateOf(false) }
    var showAnnouncement by remember { mutableStateOf(false) }
    if (showAnnouncement) {
        com.christayza.pickuptaxi.feature.announcement.ui.AnnouncementAdminScreen(
            currentUserAccount = currentUserAccount,
            onBack = { showAnnouncement = false }
        )
        return
    }
    if (showActiveUserSettings) {
        ActiveUserSettingsScreen(currentUserAccount = currentUserAccount, onBack = { showActiveUserSettings = false })
        return
    }
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase()
    val staff = role in setOf("admin", "monitor", "superadmin", "adminrole", "monitorrole", "superadminrole")
    val announcementAdmin = role in setOf("admin", "superadmin", "adminrole", "superadminrole", "monitor", "monitorrole")
    val monitorRestricted = role in setOf("monitor", "monitorrole")
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Settings / ဆက်တင်များ", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!staff) { Text("Staff access only", color = MaterialTheme.colorScheme.error); return@Column }
            SettingsItem(Icons.Default.Phone, "Customer ဖုန်းနံပါတ် အတည်ပြုရန်") { showPhoneApprovals = true }
            manageUsersRoute?.takeIf { it.isNotBlank() }?.let { route -> SettingsItem(Icons.Default.ManageAccounts, "Manage Accounts / အကောင့်များ စီမံရန်") { onNavigate(route) } }
            if (staff) {
                SettingsItem(Icons.Default.ManageAccounts, "Customer များ") {
                    onNavigate("CUSTOMER_MANAGEMENT_SCREEN")
                }
            }
            SettingsItem(Icons.Default.LocationOn, "Saved Locations / သိမ်းထားသော နေရာများ") { onNavigate("SAVED_LOCATIONS_SCREEN") }
            if (!monitorRestricted) { pricingSettingsRoute?.takeIf { it.isNotBlank() }?.let { route -> SettingsItem(Icons.Default.Settings, "Pricing Settings / စျေးနှုန်း သတ်မှတ်ရန်") { onNavigate(route) } } }
            SettingsItem(Icons.Default.MenuBook, "Usage & Terms / အသုံးပြုပုံနှင့် စည်းကမ်းချက်များ") { onNavigate(CALLME_GUIDE_TERMS_ROUTE) }
            if (announcementAdmin) SettingsItem(Icons.Default.Campaign, "အသိပေးချက်") { showAnnouncement = true }
            if (com.taxi.core.feature.ticker.TickerBannerPolicy.canEditTicker(currentUserAccount?.role)) {
                SettingsItem(Icons.Default.Campaign, "Ticker စာတန်း") { onNavigate("TICKER_BANNER_SETTINGS") }
            }
            if (com.christayza.pickuptaxi.feature.settings.SpecialOrderSettingsPolicy.allowed(currentUserAccount?.role.orEmpty())) {
                SettingsItem(Icons.Default.Settings, "Special Price Setting / အထူး စျေးနှုန်းဆက်တင်") { specialScreen = 1 }
                SettingsItem(Icons.Default.Settings, "Customer Order Settings") { specialScreen = 2 }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (!monitorRestricted) SettingsItem(Icons.Default.Group, "Active User Settings") { showActiveUserSettings = true }
        }
    }
}

@Composable
private fun SettingsItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(14.dp))
            Text(label, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Icon(Icons.Default.ChevronRight, contentDescription = null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveUserSettingsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase()
    val allowed = role in setOf("admin", "superadmin", "adminrole", "superadminrole")
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var enabled by remember { mutableStateOf(false) }
    var amountText by remember { mutableStateOf("0") }
    // Amount per time of day (Myanmar time, 24 h), picked on the clock dial.
    val slots = remember { mutableStateListOf<com.christayza.pickuptaxi.feature.settings.ActiveUserBoostSlot>() }
    var loading by remember { mutableStateOf(allowed) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun apply(value: com.christayza.pickuptaxi.feature.settings.ActiveUserBoostSettings) {
        enabled = value.enabled; amountText = value.defaultAmount.toString()
        slots.clear(); slots.addAll(value.slots)
    }
    fun pickTime(initial: String, onPicked: (String) -> Unit) {
        val m = com.christayza.pickuptaxi.feature.settings.ActiveUserBoostSettings.minutes(initial) ?: 0
        android.app.TimePickerDialog(context, { _, h, min -> onPicked(String.format(java.util.Locale.US, "%02d:%02d", h, min)) },
            m / 60, m % 60, true).show()
    }

    LaunchedEffect(allowed) {
        if (!allowed) return@LaunchedEffect
        runCatching { ActiveUserSettingsRepository.refresh() }
            .onSuccess { apply(it) }
            .onFailure { message = it.message ?: "Settings ဖတ်၍မရပါ။" }
        loading = false
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Active User Settings", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!allowed) { Text("Admin / SuperAdmin only", color = MaterialTheme.colorScheme.error); return@Column }
            if (loading) { CircularProgressIndicator(); return@Column }
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Active User Boost", fontWeight = FontWeight.Bold)
                        Text(if (enabled) "ON — amount is added to real Active Taxis" else "OFF — real Active Taxis count only", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it.filter(Char::isDigit).take(4) },
                label = { Text(if (slots.isEmpty()) "Amount (0–9999)" else "အချိန်မသတ်မှတ်ထားသော အချိန်များ Amount") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("အချိန်အလိုက် Amount (မြန်မာစံတော်ချိန် 24 နာရီ)", fontWeight = FontWeight.Bold)
            if (slots.isEmpty()) Text("အချိန် မသတ်မှတ်ရသေးပါ — တစ်နေကုန် အပေါ်က Amount ကိုသုံးမည်။", style = MaterialTheme.typography.bodySmall)
            slots.forEachIndexed { index, slot ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { pickTime(slot.start) { slots[index] = slots[index].copy(start = it) } },
                            contentPadding = PaddingValues(horizontal = 10.dp)) { Text(slot.start) }
                        Text(" – ")
                        OutlinedButton(onClick = { pickTime(slot.end) { slots[index] = slots[index].copy(end = it) } },
                            contentPadding = PaddingValues(horizontal = 10.dp)) { Text(slot.end) }
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            value = slot.amount.toString(),
                            onValueChange = { v -> slots[index] = slots[index].copy(amount = v.filter(Char::isDigit).take(4).toIntOrNull() ?: 0) },
                            singleLine = true, label = { Text("Amount") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { slots.removeAt(index) }) { Icon(Icons.Default.Delete, contentDescription = "Remove") }
                    }
                }
            }
            OutlinedButton(
                enabled = slots.size < 24,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val start = slots.lastOrNull()?.end ?: "04:00"
                    val endMinutes = ((com.christayza.pickuptaxi.feature.settings.ActiveUserBoostSettings.minutes(start) ?: 240) + 60) % 1440
                    slots.add(com.christayza.pickuptaxi.feature.settings.ActiveUserBoostSlot(
                        start, String.format(java.util.Locale.US, "%02d:%02d", endMinutes / 60, endMinutes % 60),
                        amountText.toIntOrNull() ?: 0))
                }
            ) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("အချိန် ထည့်မည်") }
            Text("ဥပမာ 04:00–05:00 = 100၊ 05:00–10:00 = 120။ 22:00–02:00 လို ညသန်းခေါင်ကျော်လည်း ရပါသည်။ အချိန်ချင်း မထပ်ရပါ။",
                style = MaterialTheme.typography.bodySmall)
            Button(
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
                onClick = save@{
                    val amount = amountText.toIntOrNull()
                    if (amount == null || amount !in 0..9_999) { message = "Amount ကို 0 မှ 9999 အတွင်းထည့်ပါ။"; return@save }
                    saving = true; message = ""
                    val toSave = slots.toList()
                    scope.launch {
                        runCatching { ActiveUserSettingsRepository.save(enabled, amount, toSave) }
                            .onSuccess { apply(it); message = "Saved — ယခု Amount ${it.amountAt()}" }
                            .onFailure { message = it.message ?: "Save မအောင်မြင်ပါ။" }
                        saving = false
                    }
                }
            ) { if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Save") }
            if (message.isNotBlank()) Text(message)
        }
    }
}
