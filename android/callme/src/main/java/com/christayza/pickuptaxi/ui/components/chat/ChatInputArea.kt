package com.christayza.pickuptaxi.ui.components.chat

import androidx.compose.material.icons.automirrored.filled.Send

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.christayza.pickuptaxi.ui.components.media.rememberBase64ImageBitmap
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SurfaceColor
import com.christayza.pickuptaxi.utils.ImageScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatInputArea(
    context: Context,
    isSending: Boolean = false,
    failedDraft: Pair<String, String>? = null,
    onFailedDraftConsumed: () -> Unit = {},
    onSend: (String, String, String) -> Unit
) {
    val scope = rememberGuardedCoroutineScope()
    var messageText by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var isProcessingMedia by remember { mutableStateOf(false) }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingLease by remember { mutableStateOf<Long?>(null) }
    val audioFile = remember { File(context.cacheDir, "chat_audio_${System.currentTimeMillis()}.m4a") }
    var imageBase64 by remember { mutableStateOf("") }

    LaunchedEffect(failedDraft) {
        if (failedDraft != null) {
            if (messageText.isBlank() && failedDraft.first.isNotBlank()) {
                messageText = failedDraft.first
            }
            if (imageBase64.isBlank() && failedDraft.second.isNotBlank()) {
                imageBase64 = failedDraft.second
            }
            onFailedDraftConsumed()
        }
    }

    fun finishChatRecording(send: Boolean) {
        val active = mediaRecorder
        val lease = recordingLease
        mediaRecorder = null
        recordingLease = null
        isRecording = false
        val stopped = active != null && runCatching { active.stop() }.isSuccess
        runCatching { active?.release() }
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
        if (!send) {
            runCatching { audioFile.delete() }
            return
        }
        if (!stopped) {
            runCatching { audioFile.delete() }
            Toast.makeText(context, "အသံဖမ်းဖိုင် မရရှိပါ။ ပြန်ဖမ်းပါ", Toast.LENGTH_SHORT).show()
            return
        }
        isProcessingMedia = true
        scope.launch {
            val audioData = try {
                withContext(Dispatchers.IO) {
                    if (audioFile.exists() && audioFile.length() > 500L) {
                        android.util.Base64.encodeToString(audioFile.readBytes(), android.util.Base64.DEFAULT)
                    } else ""
                }
            } catch (_: Exception) {
                ""
            } finally {
                withContext(Dispatchers.IO) { runCatching { audioFile.delete() } }
                isProcessingMedia = false
            }
            if (audioData.isNotEmpty()) {
                onSend("", "", audioData)
            } else {
                Toast.makeText(context, "အသံဖမ်းဖိုင် မရရှိပါ။ ပြန်ဖမ်းပါ", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startChatRecording() {
        if (isRecording || isProcessingMedia || isSending) return
        if (!com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.acquireExclusive(context) {
                finishChatRecording(false)
            }) {
            Toast.makeText(context, "ဖုန်းခေါ်ဆိုမှု သို့မဟုတ် အခြား Recording ရှိနေပါသည်", Toast.LENGTH_SHORT).show()
            return
        }
        recordingLease = com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.currentLeaseId()
        if (recordingLease == null) {
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release()
            return
        }
        try {
            val next = createMediaRecorderCompat(context)
            mediaRecorder = next
            next.setOnErrorListener { failed, _, _ -> if (mediaRecorder === failed) finishChatRecording(false) }
            next.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(audioFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = next
            isRecording = true
        } catch (_: Exception) {
            finishChatRecording(false)
            Toast.makeText(context, "အသံဖမ်းယူမှု စတင်၍မရပါ", Toast.LENGTH_SHORT).show()
        }
    }

    val recordingLifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(recordingLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP || event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) finishChatRecording(false)
        }
        recordingLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            recordingLifecycleOwner.lifecycle.removeObserver(observer)
            if (mediaRecorder != null || recordingLease != null) finishChatRecording(false)
            runCatching { audioFile.delete() }
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        isProcessingMedia = true
        scope.launch {
            try {
                val scaled = ImageScale.decodeScaled(context, uri, maxEdge = 800)
                if (scaled == null) {
                    Toast.makeText(context, "ပုံထည့်၍ မရပါ", Toast.LENGTH_SHORT).show()
                } else {
                    imageBase64 = ImageScale.jpegBase64(scaled, quality = 70)
                }
            } catch (_: Exception) {
                Toast.makeText(context, "ပုံထည့်၍ မရပါ", Toast.LENGTH_SHORT).show()
            } finally {
                isProcessingMedia = false
            }
        }
    }

    val requestMicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startChatRecording() else Toast.makeText(
            context, "Microphone permission is required", Toast.LENGTH_SHORT
        ).show()
    }

    val previewBitmap = rememberBase64ImageBitmap(imageBase64, maxEdge = 400)
    val inputBusy = isProcessingMedia || isSending

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceColor)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        if (imageBase64.isNotEmpty()) {
            Box(modifier = Modifier.padding(bottom = 8.dp)) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap,
                        contentDescription = "",
                        modifier = Modifier.size(80.dp).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier.size(80.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFEEEEEE)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PrimaryColor)
                    }
                }
                IconButton(
                    onClick = { if (!inputBusy) imageBase64 = "" },
                    enabled = !inputBusy,
                    modifier = Modifier.align(Alignment.TopEnd).size(24.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, "", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { imagePickerLauncher.launch("image/*") },
                enabled = !isRecording && !inputBusy,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.Default.Image, "Image", tint = if (!isRecording && !inputBusy) PrimaryColor else Color.Gray)
            }

            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (isRecording) Color.Red.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable(enabled = !inputBusy) {
                        if (ContextCompat.checkSelfPermission(
                            context, android.Manifest.permission.RECORD_AUDIO
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestMicLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                        } else if (isRecording) {
                            finishChatRecording(true)
                        } else {
                            startChatRecording()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Mic, "Mic", tint = if (isRecording) Color.Red else if (!inputBusy) PrimaryColor else Color.Gray)
            }

            OutlinedTextField(
                value = messageText,
                onValueChange = { messageText = it },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                placeholder = {
                    Text(
                        when {
                            isRecording -> "အသံဖမ်းနေသည်.. ရပ်ရန် ထပ်နှိပ်ပါ"
                            isProcessingMedia -> "ဖိုင်ပြင်ဆင်နေပါသည်..."
                            isSending -> "ပို့နေပါသည်..."
                            else -> "စာရိုက်ရန်..."
                        }
                    )
                },
                shape = RoundedCornerShape(24.dp),
                enabled = !isRecording && !isProcessingMedia
            )

            IconButton(
                modifier = Modifier.size(40.dp),
                enabled = !isRecording && !inputBusy && (messageText.isNotEmpty() || imageBase64.isNotEmpty()),
                onClick = {
                    if (messageText.isNotEmpty() || imageBase64.isNotEmpty()) {
                        val outgoingText = messageText
                        val outgoingImage = imageBase64
                        messageText = ""
                        imageBase64 = ""
                        onSend(outgoingText, outgoingImage, "")
                    }
                }
            ) {
                if (inputBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PrimaryColor)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, "ပို့မည်", tint = PrimaryColor)
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun createMediaRecorderCompat(context: android.content.Context): MediaRecorder =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        MediaRecorder()
    }
