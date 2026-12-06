package com.christayza.pickuptaxi.feature.customerflow

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.feature.locations.SavedLocationPickerDialog
import com.christayza.pickuptaxi.feature.locations.GoogleMapsSavedLocationResolver
import com.christayza.pickuptaxi.feature.locations.SavedLocation
import com.christayza.pickuptaxi.feature.locations.SavedLocationRepository
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SharedLocationExtras(
    frequentContent: (@Composable (Modifier) -> Unit)? = null,
    offlineLocations: List<SavedLocation>? = null,
    onSelected: (LatLng, String) -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    var saved by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var featured by remember(epoch) { mutableStateOf<List<SavedLocation>>(emptyList()) }
    LaunchedEffect(epoch, offlineLocations) {
        if (offlineLocations != null) { featured = offlineLocations.filter { it.featured }; return@LaunchedEffect }
        if (epoch.isBlank()) return@LaunchedEffect
        try {
            featured = SavedLocationRepository.list().getOrThrow().filter {
                it.featured && it.latitude.isFinite() && it.longitude.isFinite() &&
                    it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 &&
                    (it.latitude != 0.0 || it.longitude != 0.0)
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (failure: Exception) {
            // Map pin and pasted-link selection remain usable while config is unavailable.
            featured = emptyList()
        }
    }
    if (featured.isNotEmpty()) {
        Text("Admin သတ်မှတ်ထားသော Quick Places", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(featured, key = { it.id }) { item ->
                AssistChip(onClick = { onSelected(LatLng(item.latitude, item.longitude), item.name) },
                    label = { Text(item.name) })
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        if (frequentContent != null) frequentContent(Modifier.weight(1f))
        TextButton(onClick = { showLink = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp)) {
            Text("Google Maps link", style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        TextButton(onClick = { saved = true }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 2.dp, vertical = 8.dp)) {
            Text("သိမ်းထားသော နေရာများ", style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    if (saved && offlineLocations != null) {
        var localQuery by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { saved = false }, title = { Text("သိမ်းထားသော နေရာများ • Offline") }, text = {
            Column(Modifier.heightIn(max = 360.dp)) {
                OutlinedTextField(localQuery, { localQuery = it.take(120) }, singleLine = true, label = { Text("နေရာအမည် ရှာရန်") })
                val matches = offlineLocations.filter { com.christayza.pickuptaxi.ui.screens.customer.CallMePlaceMatcher.score(localQuery, it.name, "") >= 0 }
                if (matches.isEmpty()) Text("သိမ်းထားသောနေရာ မတွေ့ပါ။")
                androidx.compose.foundation.lazy.LazyColumn {
                    items(matches, key = { it.id }) { item ->
                        TextButton(onClick = { onSelected(LatLng(item.latitude, item.longitude), item.name); saved = false }, modifier = Modifier.fillMaxWidth()) { Text(item.name) }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { saved = false }) { Text("ပိတ်မည်") } })
    } else if (saved) SavedLocationPickerDialog(title = "Admin သတ်မှတ်ထားသော နေရာများ", onDismiss = { saved = false }) { item ->
        onSelected(LatLng(item.latitude, item.longitude), item.name); saved = false
    }
    if (showLink) AlertDialog(onDismissRequest = { if (!busy) showLink = false },
        title = { Text("Google Maps link ဖြင့်ရွေးရန်") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(link, { link = it.take(3000); error = "" }, enabled = !busy,
                label = { Text("Google Maps မှ Share / Copy link") }, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = !busy, onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                link = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().take(3000)
            }) { Text("ကူးထားသော link ထည့်မည်") }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        } }, confirmButton = { Button(enabled = !busy && link.isNotBlank(), onClick = {
            busy = true; error = ""; val expected = epoch; val raw = link
            scope.launch {
                try {
                    val selected = GoogleMapsSavedLocationResolver.resolve(context, raw).getOrThrow()
                    SessionEventGate.runIfCurrent(expected) {
                        onSelected(selected.point, selected.name); showLink = false
                    }
                } catch (e: CancellationException) { throw e } catch (failure: Exception) { SessionEventGate.runIfCurrent(expected) { error = "နေရာကို အတည်ပြုမရပါ။ Google Maps link အသစ် သို့မဟုတ် Pin ဖြင့်ရွေးပါ။" } } finally { SessionEventGate.runIfCurrent(expected) { busy = false } }
            }
        }) { Text("နေရာယူမည်") } }, dismissButton = {
            TextButton(enabled = !busy, onClick = { showLink = false }) { Text("ပိတ်မည်") }
        })
}

fun customerBookingError(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    if (causes.any { it is java.net.UnknownHostException })
        return "Server နှင့်ချိတ်ဆက်မရပါ။ အင်တာနက် / DNS ကိုစစ်ပြီး ပြန်စမ်းပါ။ ရွေးထားသောနေရာများ မပျောက်ပါ။"
    val code = (error as? com.taxi.core.backend.V39BackendException)?.code.orEmpty()
    return when {
        code == "CUSTOMER_ROUTE_POINT_OFF_ROAD" -> "စမှတ် သို့မဟုတ် ဆုံးမှတ် Pin ကို ကားဝင်နိုင်သောလမ်း / ဝင်ပေါက်အနီး ရွှေ့ပေးပါ။"
        code == "CUSTOMER_ROUTE_NOT_CONNECTED" -> "ရွေးထားသော နေရာနှစ်ခုကြား ကားသွားလမ်း မတွေ့ပါ။ Pin နေရာကို ပြန်စစ်ပါ။"
        code.startsWith("CUSTOMER_ROUTE_") -> "လမ်းကြောင်းအလိုက် Dong စျေး မတွက်နိုင်သေးပါ။ ခဏနေရင် ဈေးနှုန်းပြန်တွက်ပါ။"
        code == "CUSTOMER_PRICING_INVALID" -> "စျေးနှုန်းဆက်တင် အတည်ပြုမရပါ။ Admin ကိုဆက်သွယ်ပါ။"
        code.startsWith("CUSTOMER_QUOTE_") -> "လက်ရှိစျေးနှုန်းကို ပြန်ယူရန်လိုပါသည်။ ဈေးနှုန်းပြန်တွက်ပါ။"
        causes.any { it is java.net.SocketTimeoutException } -> "ချိတ်ဆက်မှုကြာနေပါသည်။ ရွေးထားသောနေရာများကို ထိန်းထားပြီး ပြန်စမ်းပါ။"
        else -> "စျေးနှုန်း မရသေးပါ။ ချိတ်ဆက်မှုစစ်ပြီး ပြန်တွက်ပါ။"
    }
}
