@file:Suppress("DEPRECATION")

package com.christayza.pickuptaxi.ui.screens.fakeorder

import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.R
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.christayza.pickuptaxi.feature.locations.SavedLocationPickerDialog
import androidx.compose.material.icons.filled.LocationOn

/**
 *
 * Creator-only form. Recipient presentation is rendered through the same visual,
 * notification-channel and audio-controller contract as a normal incoming order.
 * Internal TEST routing remains isolated from every real business collection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FakeOrderScreen(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val authorized = remember(currentUserAccount?.userId) {
        FakeOrderAccess.canCreate(currentUserAccount?.userId)
    }

    var orderSuffix by rememberSaveable { mutableStateOf("") }
    var acceptedUserId by rememberSaveable { mutableStateOf("") }
    var locationLink by rememberSaveable { mutableStateOf("") }
    // CALLMETAXI_FAKE_ORDER_REALISM_V2
    var pickupText by rememberSaveable { mutableStateOf("") }
    var acceptMode by rememberSaveable { mutableStateOf("FAST") }
    var recordedPath by rememberSaveable { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingLease by remember { mutableStateOf<Long?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    val audioFile = remember(recordedPath) {
        recordedPath.takeIf(String::isNotBlank)
            ?.let(::File)
            ?.takeIf { it.isFile && it.length() > 0L }
    }

    fun stopRecording() {
        if (!isRecording && recorder == null && recordingLease == null) return
        val active = recorder
        recorder = null
        val lease = recordingLease
        recordingLease = null
        isRecording = false
        val stopped = runCatching { active?.stop() }.isSuccess
        runCatching { active?.release() }
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
        val file = recordedPath.takeIf(String::isNotBlank)?.let(::File)
        if (!stopped || file == null || !file.isFile || file.length() == 0L) {
            file?.delete()
            recordedPath = ""
            error = "Audio Record မပြည့်စုံပါ။ ပြန် Record လုပ်ပါ။"
        } else {
            message = "Audio Record ready • ${FakeOrderApi.audioDurationMs(file)} ms"
        }
    }

    fun startRecording() {
        if (isSubmitting || isRecording) return
        if (!com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.acquireExclusive(context) {
                stopRecording()
            }) {
            error = "ဖုန်းခေါ်ဆိုမှု သို့မဟုတ် အခြား Recording ရှိနေပါသည်"
            return
        }
        recordingLease = com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.currentLeaseId()
        if (recordingLease == null) {
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release()
            return
        }
        error = ""
        message = ""
        audioFile?.delete()
        val target = File(context.cacheDir, "global_test_order_${System.currentTimeMillis()}.m4a")
        runCatching {
            val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            recorder = next
            next.setOnErrorListener { failed, _, _ -> if (recorder === failed) stopRecording() }
            next.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000)
                setAudioSamplingRate(44_100)
                setMaxDuration(25_000)
                setOutputFile(target.absolutePath)
                prepare()
                start()
            }
            recorder = next
            recordedPath = target.absolutePath
            isRecording = true
            message = "Audio Record လုပ်နေပါသည်…"
        }.onFailure {
            runCatching { recorder?.release() }
            recorder = null
            val failedLease = recordingLease
            recordingLease = null
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(failedLease)
            target.delete()
            recordedPath = ""
            error = "Audio Record စတင်၍မရပါ: ${it.message.orEmpty()}"
        }
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording()
        else error = "Microphone permission လိုအပ်ပါသည်။"
    }

    val recordingLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(recordingLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP || event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                if (recorder != null || recordingLease != null) stopRecording()
            }
        }
        recordingLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            recordingLifecycleOwner.lifecycle.removeObserver(observer)
            if (isRecording || recorder != null || recordingLease != null) stopRecording()
        }
    }

    Scaffold(
        containerColor = BackgroundColor,
        topBar = {
            TopAppBar(
                title = { Text("App Order", fontWeight = FontWeight.ExtraBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PrimaryColor,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                )
            )
        }
    ) { padding ->
        if (!authorized) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text("Access မရှိပါ", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("ဒီ App Order ကို User ID 0000 / 0001 သာ ဖန်တီးနိုင်ပါသည်။")
                Spacer(Modifier.height(18.dp))
                Button(onClick = onBack) { Text("ပြန်ထွက်မည်") }
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(2.dp)) }
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = SecondaryColor.copy(alpha = 0.18f)
                    )
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("CALL ME TAXI APP ORDER", color = Color(0xFFC62828), fontWeight = FontWeight.ExtraBold)
                        Text(
                            "Order အသစ်ကို ယာဉ်မောင်းများထံ အသံနှင့်တကွ ပို့မည်။",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Order ပို့ပြီးနောက် စနစ်က သတ်မှတ်ထားသော User ID ဖြင့် အလိုအလျောက်လက်ခံပေးမည်။",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Location ကို ဒီ form ထဲက Google Maps pin link မှသာ ယူမည်။",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            item {
                Text("Audio Record", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (isRecording) stopRecording()
                            else if (
                                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                startRecording()
                            } else {
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        enabled = !isSubmitting,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRecording) Color(0xFFC62828) else PrimaryColor
                        )
                    ) {
                        Icon(if (isRecording) Icons.Default.Stop else Icons.Default.Mic, null)
                        Spacer(Modifier.size(6.dp))
                        Text(if (isRecording) "Stop" else "Record")
                    }
                    OutlinedButton(
                        onClick = {
                            val file = audioFile ?: return@OutlinedButton
                            runCatching {
                                MediaPlayer().apply {
                                    OrderAutoAudioPolicy.bindRecordedPlayer(context, this)
                                    setDataSource(file.absolutePath)
                                    setOnCompletionListener { player -> player.release() }
                                    prepare()
                                    OrderAutoAudioPolicy.startIfCurrent(context, this)
                                }
                            }.onFailure { error = "Audio play error: ${it.message.orEmpty()}" }
                        },
                        enabled = audioFile != null && !isRecording && !isSubmitting
                    ) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.size(6.dp))
                        Text("Play")
                    }
                    IconButton(
                        onClick = {
                            if (!isRecording && !isSubmitting) {
                                audioFile?.delete()
                                recordedPath = ""
                                message = ""
                            }
                        },
                        enabled = audioFile != null && !isRecording && !isSubmitting
                    ) { Icon(Icons.Default.Delete, "Delete audio") }
                }
            }
            item {
                OutlinedTextField(
                    value = orderSuffix,
                    onValueChange = { orderSuffix = it.filter(Char::isDigit).take(3) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Order ID") },
                    prefix = { Text("App-M") },
                    placeholder = { Text("000") },
                    supportingText = { Text("App-M ကို default ထားပြီး နောက်ဆုံး ဂဏန်း ၃ လုံးသာ ရိုက်ပါ") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !isSubmitting
                )
            }
            item {
                OutlinedTextField(
                    value = acceptedUserId,
                    onValueChange = { acceptedUserId = it.filter(Char::isDigit).take(4) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Accept User ID") },
                    placeholder = { Text("0005") },
                    supportingText = { Text(if (acceptMode == "NONE") "ဘယ်သူမှ မယူမည်ဖြစ်၍ မလိုပါ"
                        else "စိတ်ကြိုက် ဂဏန်း ၄ လုံး • တကယ့် account ရှိရန်မလို") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !isSubmitting && acceptMode != "NONE"
                )
            }
            item {
                Text("ယူသွားမည့်အချိန်", fontWeight = FontWeight.Bold)
                Text("Accept ခလုတ် ပွင့်ပြီးနောက် ဘယ်လောက်ကြာမှ ယူသွားမလဲ",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                listOf(
                    listOf("FAST" to "1–3 စက္ကန့်", "MEDIUM" to "3–10 စက္ကန့်"),
                    listOf("SLOW" to "10–30 စက္ကန့်", "NONE" to "ဘယ်သူမှ မယူ")
                ).forEach { rowModes ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowModes.forEach { (mode, label) ->
                            androidx.compose.material3.FilterChip(
                                selected = acceptMode == mode,
                                onClick = { acceptMode = mode },
                                label = { Text(label) },
                                enabled = !isSubmitting
                            )
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = pickupText,
                    onValueChange = { pickupText = it.replace('\n', ' ').take(120) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("စတင်မည့်နေရာ (မထည့်လည်းရ)") },
                    placeholder = { Text("ဥပမာ - နေမျိုးသူရလမ်း") },
                    supportingText = { Text("Driver တွေ မြင်ရမည့် နေရာအမည် • မထည့်ရင် 'အမည်မသိနေရာ' ပေါ်မည်") },
                    singleLine = true,
                    enabled = !isSubmitting
                )
            }
            item {
                var showSavedLocationPicker by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = locationLink,
                    onValueChange = { locationLink = it.take(1_000) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Location Link") },
                    placeholder = { Text("https://maps.app.goo.gl/...") },
                    supportingText = {
                        Text(
                            "Coordinate ရပါက coordinate link အဖြစ် သိမ်းမည်။ " +
                                "Coordinate မပါသော short link ကိုလည်း " +
                                "Google Maps location link အဖြစ် တိုက်ရိုက်အသုံးပြုမည်"
                        )
                    },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !isSubmitting,
                    trailingIcon = {
                        androidx.compose.material3.IconButton(onClick = { showSavedLocationPicker = true }) {
                            androidx.compose.material3.Icon(
                                imageVector = Icons.Default.LocationOn,
                                contentDescription = "Saved Location"
                            )
                        }
                    },
                )
                if (showSavedLocationPicker) {
                    SavedLocationPickerDialog(
                        title = "Saved Location ရွေးရန်",
                        onDismiss = { showSavedLocationPicker = false },
                        onSelect = { location ->
                            locationLink = location.mapLink.trim().ifBlank {
                                "https://maps.google.com/?q=${location.latitude},${location.longitude}"
                            }
                            showSavedLocationPicker = false
                        }
                    )
                }

            }
            if (message.isNotBlank()) {
                item { Text(message, color = PrimaryColor, fontWeight = FontWeight.SemiBold) }
            }
            if (error.isNotBlank()) {
                item { Text(error, color = Color(0xFFC62828), fontWeight = FontWeight.SemiBold) }
            }
            item {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isRecording && !isSubmitting,
                    onClick = {
                        error = ""
                        message = ""
                        val file = audioFile
                        when {
                            orderSuffix.length != 3 ->
                                error = "Order ID နောက်ဆုံး ဂဏန်း ၃ လုံး ပြည့်ရပါမည်။"
                            acceptMode != "NONE" && acceptedUserId.length != 4 ->
                                error = "Accept User ID ဂဏန်း ၄ လုံး ပြည့်ရပါမည်။"
                            file == null ->
                                error = "Audio Record အရင်လုပ်ပါ။"
                            locationLink.isBlank() ->
                                error = "Google Maps location link ထည့်ပါ။"
                            else -> scope.launch {
                                isSubmitting = true
                                try {
                                    val introDuration = withContext(Dispatchers.Main) {
                                        MediaPlayer.create(context, R.raw.callme_order)?.let { player ->
                                            val duration = player.duration.toLong().coerceAtLeast(0L)
                                            player.release()
                                            duration
                                        } ?: 0L
                                    }
                                    val result = FakeOrderApi.create(
                                        context = context.applicationContext,
                                        creatorUserId = currentUserAccount?.userId.orEmpty(),
                                        orderSuffix = orderSuffix,
                                        acceptedUserId = if (acceptMode == "NONE") "" else acceptedUserId,
                                        locationLink = locationLink,
                                        audioFile = file,
                                        introAudioDurationMs = introDuration,
                                        pickupText = pickupText,
                                        acceptMode = acceptMode
                                    )
                                    file.delete()
                                    recordedPath = ""
                                    orderSuffix = ""
                                    acceptedUserId = ""
                                    pickupText = ""
                                    locationLink = ""
                                    android.widget.Toast.makeText(
                                        context,
                                        "Order အသစ် တင်ပြီးပါပြီ (ID: ${result.displayId})",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                    onBack()
                                } catch (problem: Throwable) {
                                    error = (problem.message ?: "Order create မအောင်မြင်ပါ။")
                                        .replace("Fake Order", "App Order", ignoreCase = true)
                                        .replace("TEST", "Order", ignoreCase = true)
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        }
                    }
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(if (isSubmitting) "Order ပို့နေပါသည်…" else "Order တင်မည်")
                }
            }
            item {
                HorizontalDivider()
                Text(
                    "တစ်ကြိမ်လျှင် App Order တစ်ခုသာ ပို့မည်။ Audio ပြီး ၃ စက္ကန့် countdown နောက် ရွေးထားသော အချိန်အတွင်း " +
                        "စနစ်က အလိုအလျောက် ယူသွားမည် ('ဘယ်သူမှ မယူ' ဆိုလျှင် ၂ မိနစ်ပြည့်ရင် ပျောက်သွားမည်)။",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 18.dp)
                )
            }
        }
    }
}
