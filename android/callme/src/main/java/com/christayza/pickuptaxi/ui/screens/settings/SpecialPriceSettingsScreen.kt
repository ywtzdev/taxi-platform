package com.christayza.pickuptaxi.ui.screens.settings

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.feature.settings.*
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
fun SpecialPriceSettingsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) = SpecialSettingsEditor(currentUserAccount, false, onBack)
@Composable
fun CustomerOrderSettingsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) = SpecialSettingsEditor(currentUserAccount, true, onBack)

private fun myanmarDate(time: Long): String = SimpleDateFormat("dd MMM yyyy HH:mm", Locale.ENGLISH).apply { timeZone = SpecialOrderSettingsPolicy.myanmarZone }.format(Date(time))
@Composable
private fun MyanmarDateTimeButton(label: String, value: Long, enabled: Boolean, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    OutlinedButton(enabled = enabled, onClick = {
        val c = Calendar.getInstance(SpecialOrderSettingsPolicy.myanmarZone).apply { timeInMillis = value }
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                onChange(SpecialOrderSettingsPolicy.millis(year, month, day, hour, minute))
            }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).apply { setTitle("မြန်မာစံတော်ချိန် (Asia/Yangon)") }.show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).apply { setTitle("မြန်မာစံတော်ချိန် (Asia/Yangon)") }.show()
    }, modifier = Modifier.fillMaxWidth()) { Text("$label: ${myanmarDate(value)}") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpecialSettingsEditor(account: UserAccount?, timeoutOnly: Boolean, onBack: () -> Unit) {
    val allowed = SpecialOrderSettingsPolicy.allowed(account?.role.orEmpty())
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var settings by remember(account?.userId) { mutableStateOf<SpecialOrderSettings?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var editId by remember { mutableStateOf("") }
    var start by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var end by remember { mutableLongStateOf(System.currentTimeMillis() + 3_600_000L) }
    var types by remember { mutableStateOf(setOf<String>()) }
    var amount by remember { mutableStateOf("") }
    var seconds by remember { mutableStateOf("10") }
    var deleteId by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() {
        settings = SpecialOrderSettingsRepository.load()
        seconds = settings!!.customerOfferTimeoutSeconds.toString()
    }
    LaunchedEffect(allowed, account?.userId) {
        if (allowed) { busy = true; runCatching { refresh() }.onFailure { message = it.message.orEmpty() }; busy = false }
    }
    fun mutate(operation: suspend (Long) -> SpecialOrderSettings) {
        val revision = settings?.revision ?: return
        busy = true; message = ""
        scope.launch {
            runCatching { operation(revision) }.onSuccess { settings = it; message = "သိမ်းဆည်းပြီးပါပြီ။" }
                .onFailure { error -> message = error.message ?: "သိမ်းဆည်း၍မရပါ။"; runCatching { refresh() } }
            busy = false
        }
    }
    Scaffold(topBar = { TopAppBar(title = { Text(if (timeoutOnly) "Customer Order Settings" else "အထူး စျေးနှုန်းဆက်တင်") }, navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
    }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!allowed) { Text("Admin / SuperAdmin only"); return@Column }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (settings == null) {
                Text(message)
                Button(enabled = !busy, onClick = { busy = true; scope.launch { runCatching { refresh() }.onFailure { message = it.message.orEmpty() }; busy = false } }) { Text("Retry") }
                return@Column
            }
            if (timeoutOnly) {
                OutlinedTextField(seconds, { seconds = it }, label = { Text("Response time (1–60 seconds)") }, singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy, onClick = {
                    val value = seconds.takeIf { it.matches(Regex("[0-9]{1,2}")) }?.toIntOrNull()
                    if (value == null || value !in 1..60) message = "1–60 စက္ကန့် ထည့်ပါ။"
                    else mutate { SpecialOrderSettingsRepository.saveTimeout(value, it) }
                }) { Text("Save") }
            } else {
                Text("မြန်မာစံတော်ချိန် (Asia/Yangon)")
                MyanmarDateTimeButton("စတင်ချိန်", start, !busy) { start = it }
                MyanmarDateTimeButton("ပြီးဆုံးချိန်", end, !busy) { end = it }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((type, label) in listOf("CUSTOMER" to "Customer", "APP" to "App", "MANUAL" to "လက်တား")) {
                        FilterChip(selected = type in types, enabled = !busy, onClick = { types = if (type in types) types - type else types + type }, label = { Text(label) })
                    }
                }
                OutlinedTextField(amount, { amount = it }, label = { Text("ထပ်ပေါင်းမည့် စတက်စျေး (Ks)") }, enabled = !busy, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(enabled = !busy, onClick = {
                        val value = amount.takeIf { it.matches(Regex("[0-9]{1,9}")) }?.toIntOrNull()
                        if (value == null || value !in 0..100_000_000 || end <= start) message = "စျေးနှုန်းနှင့် စ/ဆုံးချိန်ကို စစ်ပါ။"
                        else { val id = editId.ifBlank { UUID.randomUUID().toString() }; editId = id; mutate { SpecialOrderSettingsRepository.saveSession(SpecialPriceSession(id, start, end, types, value), it) } }
                    }) { Text(if (editId.isBlank()) "Save" else "Save changes") }
                    OutlinedButton(enabled = !busy, onClick = { editId = ""; amount = ""; types = emptySet(); message = "" }) { Text("New") }
                }
                HorizontalDivider()
                for (session in settings!!.sessions.sortedByDescending { it.startAtMs }) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${myanmarDate(session.startAtMs)} → ${myanmarDate(session.endAtMs)}")
                            Text("${session.types.joinToString()}  +${session.amountKs} Ks")
                            Text(when { System.currentTimeMillis() < session.startAtMs -> "မစတင်သေးပါ"; System.currentTimeMillis() >= session.endAtMs -> "သက်တမ်းကုန်ပါပြီ"; else -> "အသုံးပြုနေပါသည်" })
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TextButton(enabled = !busy, onClick = { editId = session.id; start = session.startAtMs; end = session.endAtMs; types = session.types; amount = session.amountKs.toString() }) { Text("Edit") }
                                TextButton(enabled = !busy, onClick = { deleteId = session.id }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        }
    }
    deleteId?.let { id -> AlertDialog(onDismissRequest = { if (!busy) deleteId = null }, title = { Text("ဖျက်မည်လား။") }, confirmButton = {
        TextButton(enabled = !busy, onClick = { deleteId = null; mutate { SpecialOrderSettingsRepository.deleteSession(id, it) }; if (editId == id) editId = "" }) { Text("Delete") }
    }, dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } }) }
}
