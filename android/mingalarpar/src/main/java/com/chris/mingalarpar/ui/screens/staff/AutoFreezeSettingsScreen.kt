package com.chris.mingalarpar.ui.screens.staff

import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// MINGALARPAR_AUTO_FREEZE_SETTINGS_UI_V1: Admin/SuperAdmin adjust how long an unaccepted order
// waits before it is frozen, and up to four Myanmar-time windows that freeze or cancel instead.
private const val AF_DEFAULT_MINUTES = 3
private const val AF_MIN = 1
private const val AF_MAX = 60
private const val AF_RULES = 4
private val HM = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

data class AutoFreezeRule(
    val enabled: Boolean = false,
    val from: String = "00:00",
    val to: String = "05:00",
    val cancel: Boolean = false,
    val minutes: String = AF_DEFAULT_MINUTES.toString()
)

internal object AutoFreezeSettingsApi {
    fun parse(json: JSONObject): Pair<Int, List<AutoFreezeRule>> {
        val rules = json.optJSONArray("rules") ?: JSONArray()
        val list = (0 until AF_RULES).map { i ->
            val r = rules.optJSONObject(i) ?: JSONObject()
            AutoFreezeRule(
                enabled = r.optBoolean("enabled", false),
                from = r.optString("from", "00:00").takeIf { HM.matches(it) } ?: "00:00",
                to = r.optString("to", "05:00").takeIf { HM.matches(it) } ?: "05:00",
                cancel = r.optString("action", "FREEZE").equals("CANCEL", ignoreCase = true),
                minutes = r.optInt("minutes", AF_DEFAULT_MINUTES).coerceIn(AF_MIN, AF_MAX).toString()
            )
        }
        return json.optInt("defaultMinutes", AF_DEFAULT_MINUTES).coerceIn(AF_MIN, AF_MAX) to list
    }

    suspend fun load() = parse(V39BusinessApi.call("AUTO_FREEZE_SETTINGS_GET"))

    suspend fun save(defaultMinutes: Int, rules: List<AutoFreezeRule>) = parse(
        V39BusinessApi.call(
            "AUTO_FREEZE_SETTINGS_UPDATE",
            JSONObject()
                .put("defaultMinutes", defaultMinutes)
                .put("rules", JSONArray().apply {
                    rules.forEach { r ->
                        put(JSONObject()
                            .put("enabled", r.enabled)
                            .put("from", r.from)
                            .put("to", r.to)
                            .put("action", if (r.cancel) "CANCEL" else "FREEZE")
                            .put("minutes", r.minutes.toInt()))
                    }
                })
        )
    )

    /** Null when valid, otherwise a Burmese message for the first problem. */
    fun validate(defaultMinutes: String, rules: List<AutoFreezeRule>): String? {
        if (defaultMinutes.toIntOrNull()?.let { it in AF_MIN..AF_MAX } != true) return "ပုံမှန်အချိန်ကို $AF_MIN မှ $AF_MAX မိနစ်အတွင်း ထည့်ပါ။"
        rules.forEachIndexed { i, r ->
            if (r.minutes.toIntOrNull()?.let { it in AF_MIN..AF_MAX } != true) return "အချိန်ပိုင်း ${i + 1}: မိနစ်ကို $AF_MIN မှ $AF_MAX အတွင်း ထည့်ပါ။"
            if (!HM.matches(r.from) || !HM.matches(r.to)) return "အချိန်ပိုင်း ${i + 1}: အချိန်ကို ရွေးပါ။"
            if (r.from == r.to) return "အချိန်ပိုင်း ${i + 1}: စချိန်နှင့် ဆုံးချိန် မတူရပါ။"
        }
        return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoFreezeSettingsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase()
    val allowed = role in setOf("admin", "superadmin", "adminrole", "superadminrole")
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val context = LocalContext.current
    var defaultText by remember { mutableStateOf(AF_DEFAULT_MINUTES.toString()) }
    val rules = remember { mutableStateListOf<AutoFreezeRule>().apply { repeat(AF_RULES) { add(AutoFreezeRule()) } } }
    var loading by remember { mutableStateOf(allowed) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun apply(result: Pair<Int, List<AutoFreezeRule>>) {
        defaultText = result.first.toString()
        result.second.forEachIndexed { i, r -> if (i < rules.size) rules[i] = r }
    }

    suspend fun loadSettings() {
        loading = true
        message = ""
        runCatching { AutoFreezeSettingsApi.load() }
            .onSuccess { apply(it); loaded = true }
            .onFailure { loaded = false; message = it.message ?: "Settings ဖတ်၍မရပါ။" }
        loading = false
    }

    LaunchedEffect(allowed) {
        if (!allowed) return@LaunchedEffect
        loadSettings()
    }

    fun pickTime(current: String, onPicked: (String) -> Unit) {
        val parts = current.split(":")
        TimePickerDialog(
            context,
            { _, h, m -> onPicked("%02d:%02d".format(h, m)) },
            parts.getOrNull(0)?.toIntOrNull() ?: 0,
            parts.getOrNull(1)?.toIntOrNull() ?: 0,
            false
        ).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Order Auto ရေခဲ / ဖျက်သိမ်း", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!allowed) {
                Text("SuperAdmin နှင့် Admin သာ ပြင်နိုင်ပါသည်။", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            if (loading) { CircularProgressIndicator(); return@Column }
            if (!loaded) {
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(
                    onClick = { scope.launch { loadSettings() } },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ပြန်လည်ဖတ်ရှုမည် (Retry)") }
                return@Column
            }

            Text("ဘယ်သူမှ လက်မခံသေးတဲ့ App Order ကို သတ်မှတ်ချိန်ပြည့်ရင် အလိုအလျောက် ရေခဲ (Freeze) သို့မဟုတ် ဖျက်သိမ်း (Cancel) ပါမည်။",
                style = MaterialTheme.typography.bodyMedium)

            Text("ပုံမှန်အချိန် (Freeze)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = defaultText,
                onValueChange = { defaultText = it.filter(Char::isDigit).take(2) },
                label = { Text("မိနစ် ($AF_MIN–$AF_MAX)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("အချိန်ပိုင်းအလိုက် (မြန်မာစံတော်ချိန်)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Order တင်ချိန်က အချိန်ပိုင်းထဲ ကျရင် အဲ့ဒီ အချိန်ပိုင်းရဲ့ စည်းကမ်းကို သုံးပါမည်။ အချိန်ပိုင်း ထပ်နေရင် အပေါ်ဆုံးကို သုံးပါမည်။",
                style = MaterialTheme.typography.bodySmall)

            rules.forEachIndexed { i, r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("အချိန်ပိုင်း ${i + 1}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Switch(checked = r.enabled, onCheckedChange = { rules[i] = r.copy(enabled = it) })
                        }
                        if (r.enabled) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { pickTime(r.from) { if (i < rules.size) rules[i] = rules[i].copy(from = it) } }) { Text("စ ${r.from}") }
                                Spacer(Modifier.width(8.dp))
                                Text("→")
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(onClick = { pickTime(r.to) { if (i < rules.size) rules[i] = rules[i].copy(to = it) } }) { Text("ဆုံး ${r.to}") }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(selected = !r.cancel, onClick = { rules[i] = r.copy(cancel = false) }, label = { Text("ရေခဲ (Freeze)") })
                                Spacer(Modifier.width(8.dp))
                                FilterChip(selected = r.cancel, onClick = { rules[i] = r.copy(cancel = true) }, label = { Text("ဖျက်သိမ်း (Cancel)") })
                            }
                            OutlinedTextField(
                                value = r.minutes,
                                onValueChange = { rules[i] = r.copy(minutes = it.filter(Char::isDigit).take(2)) },
                                label = { Text("မိနစ် ($AF_MIN–$AF_MAX)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Button(
                enabled = loaded && !saving,
                onClick = save@{
                    AutoFreezeSettingsApi.validate(defaultText, rules)?.let { message = it; return@save }
                    saving = true
                    message = ""
                    scope.launch {
                        runCatching { AutoFreezeSettingsApi.save(defaultText.toInt(), rules.toList()) }
                            .onSuccess { apply(it); message = "သိမ်းပြီးပါပြီ။ ၁ မိနစ်အတွင်း အသက်ဝင်ပါမည်။" }
                            .onFailure { message = it.message ?: "သိမ်း၍မရပါ။" }
                        saving = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (saving) CircularProgressIndicator(Modifier.height(20.dp), strokeWidth = 2.dp) else Text("Save")
            }
            if (message.isNotBlank()) Text(message)
        }
    }
}
