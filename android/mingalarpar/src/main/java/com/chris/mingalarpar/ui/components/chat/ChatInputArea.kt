package com.chris.mingalarpar.ui.components.chat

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
import androidx.compose.material.icons.automirrored.filled.Send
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.taxi.core.core.concurrency.rememberGuardedCoroutineScope
import com.chris.mingalarpar.ui.components.media.rememberBase64ImageBitmap
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary as PrimaryColor
import com.chris.mingalarpar.ui.theme.SurfaceColor
import com.chris.mingalarpar.utils.ImageScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatInputArea(context: Context, onSend: suspend (String, String, String) -> Boolean) {
    val scope = rememberGuardedCoroutineScope()
    var messageText by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var isProcessingMedia by remember { mutableStateOf(false) }
    var isSending by remember { mutableStateOf(false) }
    var mediaRecorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var activeAudioFile by remember { mutableStateOf<File?>(null) }
    var imageBase64 by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            val recorder = mediaRecorder
            mediaRecorder = null
            if (recorder != null) {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }
            activeAudioFile?.let { file -> runCatching { file.delete() } }
            activeAudioFile = null
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            isProcessingMedia = true
            try {
                val encoded = withContext(Dispatchers.IO) {
                    val scaled = ImageScale.decodeScaled(context, uri, maxEdge = 800) ?: return@withContext null
                    try {
                        ImageScale.jpegBase64(scaled, quality = 70)
                    } finally {
                        if (!scaled.isRecycled) scaled.recycle()
                    }
                }
                if (encoded.isNullOrEmpty()) {
                    Toast.makeText(context, "ပုံထည့်၍ မရပါ", Toast.LENGTH_SHORT).show()
                } else {
                    imageBase64 = encoded
                }
            } catch (_: Exception) {
                Toast.makeText(context, "ပုံထည့်၍ မရပါ", Toast.LENGTH_SHORT).show()
            } finally {
                isProcessingMedia = false
            }
        }
    }

    val requestMicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, "Mic ခွင့်ပြုချက် လိုအပ်ပါသည်", Toast.LENGTH_SHORT).show()
    }

    val previewBitmap = rememberBase64ImageBitmap(imageBase64, maxEdge = 400)
    val controlsBusy = isProcessingMedia || isSending

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceColor)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        if (isProcessingMedia) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = PrimaryColor)
                Text("မီဒီယာ ပြင်ဆင်နေသည်...", fontSize = 12.sp, color = Color.Gray)
            }
        }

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
                    onClick = { if (!controlsBusy) imageBase64 = "" },
                    modifier = Modifier.align(Alignment.TopEnd).size(24.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, "", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { if (!controlsBusy && !isRecording) imagePickerLauncher.launch("image/*") },
                enabled = !controlsBusy && !isRecording,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.Default.Image, "Image", tint = if (!controlsBusy && !isRecording) PrimaryColor else Color.Gray)
            }

            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (isRecording) Color.Red.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable(enabled = !controlsBusy) {
                        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestMicLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                        } else {
                            if (!isRecording) {
                                val file = File(context.cacheDir, "chat_audio_${System.currentTimeMillis()}.m4a")
                                var createdRecorder: MediaRecorder? = null
                                try {
                                    createdRecorder = createMediaRecorderCompat(context).apply {
                                        setAudioSource(MediaRecorder.AudioSource.MIC)
                                        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                        setOutputFile(file.absolutePath)
                                        prepare()
                                        start()
                                    }
                                    mediaRecorder = createdRecorder
                                    activeAudioFile = file
                                    isRecording = true
                                } catch (_: Exception) {
                                    isRecording = false
                                    runCatching { createdRecorder?.release() }
                                    mediaRecorder = null
                                    runCatching { file.delete() }
                                    activeAudioFile = null
                                    Toast.makeText(context, "အသံဖမ်း၍ မရပါ", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                isRecording = false
                                val recorder = mediaRecorder
                                mediaRecorder = null
                                val file = activeAudioFile
                                activeAudioFile = null
                                val stoppedCleanly = runCatching { recorder?.stop() }.isSuccess
                                runCatching { recorder?.release() }
                                if (file == null || !stoppedCleanly) {
                                    file?.let { runCatching { it.delete() } }
                                    Toast.makeText(context, "အသံဖိုင် သိမ်း၍မရပါ။ ထပ်မံစမ်းပါ။", Toast.LENGTH_SHORT).show()
                                } else {
                                    scope.launch {
                                        isProcessingMedia = true
                                        val audioData = try {
                                            withContext(Dispatchers.IO) {
                                                try {
                                                    if (file.exists() && file.length() > 0L) {
                                                        android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.DEFAULT)
                                                    } else ""
                                                } finally {
                                                    runCatching { file.delete() }
                                                }
                                            }
                                        } catch (_: Exception) {
                                            ""
                                        } finally {
                                            isProcessingMedia = false
                                        }

                                        if (audioData.isNotEmpty()) {
                                            isSending = true
                                            try {
                                                onSend("", "", audioData)
                                            } finally {
                                                isSending = false
                                            }
                                        } else {
                                            Toast.makeText(context, "အသံဖိုင် ဗလာဖြစ်နေပါသည်", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Mic, "Mic", tint = if (isRecording) Color.Red else if (!controlsBusy) PrimaryColor else Color.Gray)
            }

            OutlinedTextField(
                value = messageText,
                onValueChange = { messageText = it },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                placeholder = { Text(if (isRecording) "အသံဖမ်းနေသည်.. ရပ်ရန် ထပ်နှိပ်ပါ" else "စာရိုက်ရန်...") },
                shape = RoundedCornerShape(24.dp),
                enabled = !isRecording && !isSending
            )

            IconButton(
                modifier = Modifier.size(40.dp),
                enabled = !controlsBusy && !isRecording && (messageText.isNotEmpty() || imageBase64.isNotEmpty()),
                onClick = {
                    val draftText = messageText
                    val draftImage = imageBase64
                    if (draftText.isNotEmpty() || draftImage.isNotEmpty()) {
                        scope.launch {
                            isSending = true
                            val sent = try {
                                onSend(draftText, draftImage, "")
                            } finally {
                                isSending = false
                            }
                            if (sent) {
                                if (messageText == draftText) messageText = ""
                                if (imageBase64 == draftImage) imageBase64 = ""
                            }
                        }
                    }
                }
            ) {
                if (isSending) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PrimaryColor)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, "ပို့မည်", tint = if (!controlsBusy && !isRecording) PrimaryColor else Color.Gray)
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun createMediaRecorderCompat(context: Context): MediaRecorder =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        MediaRecorder()
    }
