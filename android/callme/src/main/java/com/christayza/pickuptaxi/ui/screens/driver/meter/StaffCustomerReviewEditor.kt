package com.christayza.pickuptaxi.ui.screens.driver.meter

import android.net.Uri
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.christayza.pickuptaxi.feature.announcement.recording.AnnouncementRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.ui.screens.customer.CustomerShowcaseMapPicker
import com.christayza.pickuptaxi.ui.screens.customer.CustomerAnonymousOrderAudioUploader
import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private fun reviewPin(link: String): LatLng? = runCatching {
    val values = Uri.parse(link).getQueryParameter("q")?.split(',') ?: return@runCatching null
    if (values.size != 2) return@runCatching null
    val lat = values[0].trim().toDouble(); val lng = values[1].trim().toDouble()
    if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) null else LatLng(lat, lng)
}.getOrNull()

@Composable
internal fun StaffCustomerReviewEditor(order: RideOrder, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val epoch = remember(order.id) { SessionEventGate.snapshot()?.epoch.orEmpty() }
    var phone by remember(order.id) { mutableStateOf(order.customerPhone) }
    var pickupName by remember(order.id) { mutableStateOf(order.pickupAddress) }
    var destinationName by remember(order.id) { mutableStateOf(order.dropoffAddress) }
    var pickup by remember(order.id) { mutableStateOf(reviewPin(order.pickupMapLink.ifBlank { order.mapLink })) }
    var destination by remember(order.id) { mutableStateOf(reviewPin(order.dropoffMapLink)) }
    var notes by remember(order.id) { mutableStateOf(order.customerNote) }
    var audioUrl by remember(order.id) { mutableStateOf(order.audioBase64) }
    var audioDuration by remember(order.id) { mutableStateOf(order.audioDurationMs) }
    var localAudio by remember(order.id) { mutableStateOf<File?>(null) }
    var mapTarget by remember(order.id) { mutableStateOf<String?>(null) }
    var savedForRelease by remember(order.id) { mutableStateOf(false) }
    var busy by remember(order.id) { mutableStateOf(false) }
    var error by remember(order.id) { mutableStateOf("") }
    val recorder = remember(order.id) { AnnouncementRecorder(context.applicationContext) }
    var recording by remember(order.id) { mutableStateOf(false) }
    var recordingStarted by remember(order.id) { mutableLongStateOf(0L) }
    var recordingSeconds by remember(order.id) { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var alive by remember(order.id) { mutableStateOf(true) }
    DisposableEffect(order.id) {
        onDispose { alive = false; recorder.cancel(); localAudio?.delete() }
    }
    fun current() = alive && SessionEventGate.isCurrent(epoch)
    val editable = order.status.trim().lowercase() == "pending" && order.dispatchWave == "STAFF" &&
        !order.isDongOrder && !order.dispatchHasClaim && !order.isLocked
    fun stopRecording() {
        if (!recording) return
        recording = false
        val result = recorder.stop()
        result.onSuccess { clip ->
            if (current() && clip.file.length() in 512L..5_000_000L && clip.durationMs in 350L..120_000L) {
                localAudio?.delete(); localAudio = clip.file; audioDuration = clip.durationMs
                savedForRelease = false; error = ""
            } else {
                clip.file.delete()
                if (current()) error = "အသံကို ၂ မိနစ်အတွင်း ပြန်ဖမ်းပါ။"
            }
        }.onFailure { if (current()) error = "အသံဖမ်းမအောင်မြင်ပါ။ ပြန်ဖမ်းပါ။" }
    }
    fun startRecording() {
        if (!current() || !editable || busy || recording) return
        recorder.start().onSuccess {
            recordingStarted = android.os.SystemClock.elapsedRealtime()
            recordingSeconds = 0; recording = true; error = ""
        }.onFailure { error = "မိုက်သုံးမရပါ။ Microphone permission နှင့် အခြားအသံဖမ်း app ကို စစ်ပါ။" }
    }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
        else if (current()) error = "အသံဖမ်းရန် Microphone permission ပေးပါ။"
    }
    LaunchedEffect(recording) {
        while (recording) {
            recordingSeconds = ((android.os.SystemClock.elapsedRealtime() - recordingStarted) / 1000L).toInt()
            if (recordingSeconds >= 119) { stopRecording(); break }
            delay(250L)
        }
    }
    DisposableEffect(lifecycleOwner, order.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { recorder.cancel(); recording = false }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); recorder.cancel() }
    }
    fun save(release: Boolean) {
        val pin = pickup ?: return
        if (busy || recording || !editable || !current() || pickupName.isBlank() || phone.isBlank()) return
        busy = true; error = ""
        val data = JSONObject().put("orderId", order.id)
            .put("pickupAddress", pickupName.trim()).put("dropoffAddress", destinationName.trim())
            .put("pickupLat", pin.latitude).put("pickupLng", pin.longitude).put("customerNote", notes.trim()).put("requestedVehicleClass", "OTHERS")
            .put("audioDurationMs", audioDuration)
        val end = destination
        if (end != null) data.put("dropoffLat", end.latitude).put("dropoffLng", end.longitude)
        else data.put("clearDestination", true)
        val clip = localAudio; val existingUrl = audioUrl
        scope.launch {
            try {
                val url = if (clip != null) withContext(Dispatchers.IO) { CustomerAnonymousOrderAudioUploader.upload(context, clip) } else existingUrl
                if (!current()) return@launch
                data.put("audioBase64", url)
                if (!release || !savedForRelease) {
                    V39BusinessApi.call("STAFF_UPDATE_ORDER_ROUTE", data, expectedSessionEpoch = epoch)
                    if (current()) savedForRelease = true
                }
                if (!current()) return@launch
                audioUrl = url; localAudio?.delete(); localAudio = null
                if (release) V39BusinessApi.call("RELEASE_CUSTOMER_STAFF_ORDER", JSONObject().put("orderId", order.id), expectedSessionEpoch = epoch)
                if (current()) onDismiss()
            } catch (cancelled: CancellationException) { throw cancelled } catch (e: Exception) { if (current()) error = e.message ?: "လုပ်ဆောင်မှု မအောင်မြင်ပါ" }
            finally { if (current()) busy = false }
        }
    }
    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Customer Order ပြင်ရန်", style = MaterialTheme.typography.titleMedium)
                Text(order.orderDisplayIdV2.ifBlank { order.visibleOrderId })
                if (!editable) Text("Staff review အဆင့်မှာသာ ပြင်နိုင်ပါသည်", color = Color.Red)
                Text(order.customerName.ifBlank { "Customer" }, style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(phone, {}, label = { Text("ဖုန်းနံပါတ် (ပြင်မရ)") }, readOnly = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pickupName, { savedForRelease = false; pickupName = it.take(512) }, label = { Text("စမှတ်") }, enabled = editable && !busy && !recording, modifier = Modifier.fillMaxWidth())
                // Visible/copyable inside the pickup form.
                val pickupLink = pickup?.let { "https://www.google.com/maps?q=${it.latitude},${it.longitude}" }
                    ?: order.pickupMapLink.ifBlank { order.mapLink }.takeIf { link ->
                        val uri = Uri.parse(link)
                        uri.scheme == "https" && uri.host in setOf("maps.google.com", "www.google.com", "maps.app.goo.gl", "goo.gl")
                    }.orEmpty()
                OutlinedTextField(value = pickupLink, onValueChange = {}, readOnly = true,
                    label = { Text("စမှတ် Google Maps link") }, modifier = Modifier.fillMaxWidth(),
                    minLines = 1, maxLines = 3,
                    trailingIcon = {
                        TextButton(onClick = {
                            runCatching { uriHandler.openUri(pickupLink) }.onFailure { error = "Maps ဖွင့်၍မရပါ။ Link ကို copy ယူနိုင်ပါသည်။" }
                        }, enabled = pickupLink.isNotBlank() && !busy && !recording) { Text("Map ဖွင့်မယ်") }
                    })
                TextButton(onClick = { mapTarget = "pickup" }, enabled = editable && !busy && !recording) { Text("စမှတ် Pin ရွေးရန်") }
                OutlinedTextField(destinationName, { savedForRelease = false; destinationName = it.take(512) }, label = { Text("ဆုံးမှတ်") }, enabled = editable && !busy && !recording, modifier = Modifier.fillMaxWidth())
                Row {
                    TextButton(onClick = { mapTarget = "destination" }, enabled = editable && !busy && !recording) { Text("ဆုံးမှတ် Pin ရွေးရန်") }
                    TextButton(onClick = { savedForRelease = false; destination = null; destinationName = "" }, enabled = editable && !busy && !recording) { Text("ဖယ်မည်") }
                }
                OutlinedTextField(notes, { savedForRelease = false; notes = it.take(1000) }, label = { Text("Notes") }, enabled = editable && !busy && !recording, modifier = Modifier.fillMaxWidth())
                Row {
                    TextButton(onClick = {
                        if (recording) stopRecording()
                        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                        else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = editable && !busy) {
                        Text(if (recording) "အသံဖမ်းနေသည် ${recordingSeconds}s — ရပ်မည်" else if (localAudio != null || audioUrl.isNotBlank()) "အသံပြန်ဖမ်းမည်" else "အသံဖမ်းမည်")
                    }
                    if (localAudio != null || audioUrl.isNotBlank()) {
                        Text("●", color = Color(0xFF16823B))
                        TextButton(onClick = { localAudio?.delete(); savedForRelease = false; localAudio = null; audioUrl = ""; audioDuration = 0L }, enabled = editable && !busy && !recording) { Text("ဖယ်မည်") }
                    }
                }
                if (error.isNotBlank()) Text(error, color = Color.Red)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss, enabled = !busy && !recording) { Text("ပိတ်မည်") }
                    Button(onClick = { save(false) }, enabled = editable && !busy && !recording && pickup != null && pickupName.isNotBlank() && phone.isNotBlank()) { Text("Save") }
                    Button(onClick = { save(true) }, enabled = editable && !busy && !recording && pickup != null && pickupName.isNotBlank() && phone.isNotBlank()) { Text("Release") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
    mapTarget?.let { target ->
        Dialog(onDismissRequest = { mapTarget = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CustomerShowcaseMapPicker(title = if (target == "pickup") "စမှတ်" else "ဆုံးမှတ်",
                initial = if (target == "pickup") pickup else destination, onDismiss = { mapTarget = null },
                onSelected = { point, name ->
                    savedForRelease = false
                    if (target == "pickup") { pickup = point; pickupName = name } else { destination = point; destinationName = name }
                    mapTarget = null
                })
        }
    }
}
