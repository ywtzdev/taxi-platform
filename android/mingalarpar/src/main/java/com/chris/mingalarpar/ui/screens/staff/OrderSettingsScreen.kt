package com.chris.mingalarpar.ui.screens.staff

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val DEFAULT_DISTANCE_RELAY_SECONDS = 15
private const val COMPAT_GLOBAL_RELAY_SECONDS = 30
private const val MIN_DISTANCE_RELAY_SECONDS = 1
private const val MAX_DISTANCE_RELAY_SECONDS = 30
private const val MIN_GLOBAL_RELAY_SECONDS = 1
private const val MAX_GLOBAL_RELAY_SECONDS = 120

private data class OrderRelaySettings(
    val distanceSeconds: Int = DEFAULT_DISTANCE_RELAY_SECONDS,
    val preservedGlobalSeconds: Int = COMPAT_GLOBAL_RELAY_SECONDS
)

private object OrderRelaySettingsApi {
    private fun parse(json: JSONObject): OrderRelaySettings = OrderRelaySettings(
        distanceSeconds = json.optInt("distanceRelaySeconds", DEFAULT_DISTANCE_RELAY_SECONDS)
            .coerceIn(MIN_DISTANCE_RELAY_SECONDS, MAX_DISTANCE_RELAY_SECONDS),
        preservedGlobalSeconds = json.optInt("globalRelaySeconds", COMPAT_GLOBAL_RELAY_SECONDS)
            .coerceIn(MIN_GLOBAL_RELAY_SECONDS, MAX_GLOBAL_RELAY_SECONDS)
    )

    suspend fun load(): OrderRelaySettings = parse(
        V39BusinessApi.call("ORDER_RELAY_SETTINGS_GET")
    )

    suspend fun save(distanceSeconds: Int, preservedGlobalSeconds: Int): OrderRelaySettings = parse(
        V39BusinessApi.call(
            "ORDER_RELAY_SETTINGS_UPDATE",
            JSONObject()
                .put("distanceRelaySeconds", distanceSeconds)
                .put("globalRelaySeconds", preservedGlobalSeconds.coerceIn(MIN_GLOBAL_RELAY_SECONDS, MAX_GLOBAL_RELAY_SECONDS))
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderSettingsScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").lowercase()
    val allowed = role in setOf("admin", "superadmin", "adminrole", "superadminrole")
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var distanceText by remember { mutableStateOf(DEFAULT_DISTANCE_RELAY_SECONDS.toString()) }
    var preservedGlobalSeconds by remember { mutableStateOf(COMPAT_GLOBAL_RELAY_SECONDS) }
    var loading by remember { mutableStateOf(allowed) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(allowed) {
        if (!allowed) return@LaunchedEffect
        runCatching { OrderRelaySettingsApi.load() }
            .onSuccess {
                distanceText = it.distanceSeconds.toString()
                preservedGlobalSeconds = it.preservedGlobalSeconds
            }
            .onFailure { message = it.message ?: "Order Settings ဖတ်၍မရပါ။" }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Order Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!allowed) {
                Text("SuperAdmin နှင့် Admin သာ Order Settings ပြင်နိုင်ပါသည်။", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            if (loading) {
                CircularProgressIndicator()
                return@Column
            }

            Text("Distance Order Relay", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = distanceText,
                onValueChange = { distanceText = it.filter(Char::isDigit).take(2) },
                label = { Text("Distance relay seconds (1–30)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(4.dp))
            Button(
                enabled = !saving,
                onClick = save@{
                    val distance = distanceText.toIntOrNull()
                    if (distance == null || distance !in MIN_DISTANCE_RELAY_SECONDS..MAX_DISTANCE_RELAY_SECONDS) {
                        message = "Distance Relay ကို 1 မှ 30 seconds အတွင်းထည့်ပါ။"
                        return@save
                    }
                    saving = true
                    message = ""
                    scope.launch {
                        runCatching { OrderRelaySettingsApi.save(distance, preservedGlobalSeconds) }
                            .onSuccess {
                                distanceText = it.distanceSeconds.toString()
                                preservedGlobalSeconds = it.preservedGlobalSeconds
                                message = ""
                            }
                            .onFailure { message = it.message ?: "Order Settings သိမ်း၍မရပါ။" }
                        saving = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (saving) CircularProgressIndicator(Modifier.height(20.dp), strokeWidth = 2.dp)
                else Text("Save")
            }
            if (message.isNotBlank()) Text(message)
            HorizontalDivider()
            CustomerOfferTimeoutSettings()
        }
    }
}
@Composable
private fun CustomerOfferTimeoutSettings() {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var seconds by remember { mutableStateOf("10") }
    var revision by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { val r = V39BusinessApi.call("CUSTOMER_DISPATCH_SETTINGS_GET"); seconds = r.getInt("customerOfferTimeoutSeconds").toString(); revision = r.getLong("revision") }
        catch (error: Exception) { status = error.message ?: "Customer setting ဖတ်မရပါ" }
    }
    Text("Customer အော်ဒါ — တစ်ယောက်ချင်း လက်ခံချိန်", fontWeight = FontWeight.Bold)
    Text("အသံပြီး၍ 3-second gate ပြည့်ပြီးနောက် စရေတွက်မည်")
    OutlinedTextField(value = seconds, onValueChange = { seconds = it.filter(Char::isDigit).take(2) }, label = { Text("စက္ကန့် (1–60)") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
    Button(enabled = !busy && revision != null, onClick = {
        val value = seconds.toIntOrNull()
        if (value == null || value !in 1..60) { status = "1 မှ 60 seconds အတွင်းထည့်ပါ" }
        else scope.launch {
            busy = true
            try { val r = V39BusinessApi.call("CUSTOMER_DISPATCH_SETTINGS_UPDATE", JSONObject().put("seconds", value).put("expectedRevision", revision)); revision = r.getLong("revision"); seconds = r.getInt("customerOfferTimeoutSeconds").toString(); status = "သိမ်းပြီးပါပြီ" }
            catch (error: Exception) { status = error.message ?: "Customer setting သိမ်းမရပါ" }
            finally { busy = false }
        }
    }) { Text("Customer လက်ခံချိန် သိမ်းမည်") }
    if (status.isNotBlank()) Text(status)
}
