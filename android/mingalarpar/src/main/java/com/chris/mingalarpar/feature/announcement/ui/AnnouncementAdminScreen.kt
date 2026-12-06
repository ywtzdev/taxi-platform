package com.chris.mingalarpar.feature.announcement.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator
import com.taxi.core.feature.announcement.data.AnnouncementRepository
import com.taxi.core.feature.announcement.model.Announcement
import com.chris.mingalarpar.feature.announcement.recording.AnnouncementRecorder
import com.chris.mingalarpar.feature.announcement.recording.RecordedAnnouncementAudio
import com.taxi.core.models.UserAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnouncementAdminScreen(currentUserAccount: UserAccount?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val role = currentUserAccount?.role.orEmpty().replace(" ", "").replace("_", "").replace("-", "").lowercase()
    val allowed = role in setOf("admin", "superadmin", "adminrole", "superadminrole", "monitor", "monitorrole")
    val recorder = remember { AnnouncementRecorder(context.applicationContext) }
    var recording by remember { mutableStateOf(false) }
    var recordingElapsedMs by remember { mutableLongStateOf(0L) }
    var recorded by remember { mutableStateOf<RecordedAnnouncementAudio?>(null) }
    var preview by remember { mutableStateOf<MediaPlayer?>(null) }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<Announcement>>(emptyList()) }

    fun toast(value: String) { Toast.makeText(context, value, Toast.LENGTH_SHORT).show() }
    fun refresh() { scope.launch { runCatching { AnnouncementRepository.list() }.onSuccess { history = it } } }
    fun startRecording() {
        preview?.let(com.chris.mingalarpar.utils.OrderAutoAudioPolicy::unbindRecordedPlayer); preview?.release(); preview = null
        recorded?.file?.delete(); recorded = null
        recorder.start().onSuccess { recording = true }.onFailure { toast(it.message ?: "Record failed") }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) startRecording() }

    LaunchedEffect(allowed) { if (allowed) refresh() }
    LaunchedEffect(recording) {
        recordingElapsedMs = 0L
        while (recording) { kotlinx.coroutines.delay(1_000L); if (recording) recordingElapsedMs += 1_000L }
    }
    val recordingLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(recordingLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP || event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                recorder.cancel(); recording = false
            }
        }
        recordingLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            recordingLifecycleOwner.lifecycle.removeObserver(observer)
            recorder.cancel()
            recorded?.file?.delete()
            runCatching { preview?.let(com.chris.mingalarpar.utils.OrderAutoAudioPolicy::unbindRecordedPlayer); preview?.release() }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("အသိပေးချက်", fontWeight = FontWeight.Bold) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { padding ->
        if (!allowed) { LaunchedEffect(Unit) { onBack() }; return@Scaffold }
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                        if (recording) {
                            recorder.stop().onSuccess { recorded = it; recording = false }.onFailure { recording = false; toast(it.message ?: "Stop failed") }
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Icon(if (recording) Icons.Default.Stop else Icons.Default.Mic, null); Spacer(Modifier.width(6.dp)); Text(if (recording) "ရပ်မည်" else "အသံသွင်းမည်") }
                    Button(modifier = Modifier.weight(1f), enabled = recorded != null && !recording && !busy && !GlobalAudioCoordinator.isAnnouncementActive(), onClick = {
                        val file = recorded?.file ?: return@Button
                        runCatching { preview?.let(com.chris.mingalarpar.utils.OrderAutoAudioPolicy::unbindRecordedPlayer); preview?.release(); preview = MediaPlayer().apply { com.chris.mingalarpar.utils.OrderAutoAudioPolicy.bindRecordedPlayer(context, this); setDataSource(file.absolutePath); setOnCompletionListener { com.chris.mingalarpar.utils.OrderAutoAudioPolicy.unbindRecordedPlayer(it); runCatching { it.release() }; preview = null }; prepare(); com.chris.mingalarpar.utils.OrderAutoAudioPolicy.applyRecordedPlayer(context, this); com.chris.mingalarpar.utils.OrderAutoAudioPolicy.startRecordedPlayer(context, this) } }
                    }) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("နားထောင်မည်") }
                }
            }
            item {
                val duration = if (recording) recordingElapsedMs else recorded?.durationMs ?: 0L
                if (recording || recorded != null) Text(formatDuration(duration), fontWeight = FontWeight.SemiBold)
            }
            item { OutlinedTextField(value = text, onValueChange = { text = it.take(5000) }, label = { Text("စာသား") }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 6) }
            item {
                Button(modifier = Modifier.fillMaxWidth(), enabled = recorded != null && !recording && !busy, onClick = {
                    val audio = recorded ?: return@Button
                    busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { AnnouncementRepository.publish(audio.file, audio.durationMs, text) } }
                            .onSuccess { audio.file.delete(); recorded = null; text = ""; refresh(); toast("ပို့ပြီးပါပြီ") }
                            .onFailure { toast(it.message ?: "Send failed") }
                        busy = false
                    }
                }) { if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("ပို့မည်") }
            }
            item { HorizontalDivider(); Text("အသိပေးချက် မှတ်တမ်း", fontWeight = FontWeight.Bold) }
            items(history, key = { it.id }) { item ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(SimpleDateFormat("dd-MMM-yyyy  HH:mm", Locale.getDefault()).format(Date(item.lastBroadcastAt.takeIf { it > 0 } ?: item.createdAt)), fontWeight = FontWeight.SemiBold)
                        Text(formatDuration(item.audioDurationMs))
                        if (item.text.isNotBlank()) Text(item.text)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                                busy = true; scope.launch { runCatching { AnnouncementRepository.repeat(item.id) }.onSuccess { refresh() }.onFailure { toast(it.message ?: "Repeat failed") }; busy = false }
                            }) { Icon(Icons.Default.Replay, null); Spacer(Modifier.width(4.dp)); Text("Repeat") }
                            OutlinedButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                                busy = true; scope.launch { runCatching { AnnouncementRepository.delete(item.id) }.onSuccess { history = history.filterNot { it.id == item.id } }.onFailure { toast(it.message ?: "Delete failed") }; busy = false }
                            }) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(4.dp)); Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(seconds / 60L, seconds % 60L)
}
