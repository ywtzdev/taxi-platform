package com.christayza.pickuptaxi.ui.components.audio

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.taxi.core.core.logging.AppLog
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

@Composable
fun AudioPlayerRow(audioBase64: String, context: Context, autoPlay: Boolean = false) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    var isPlaying by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var hasAutoPlayed by remember { mutableStateOf(false) } // တစ်ခါပဲ Auto play ဖို့

    DisposableEffect(Unit) {
        onDispose {
            val active = mediaPlayer
            mediaPlayer = null
            runCatching { active?.stop() }
            runCatching { active?.release() }
        }
    }

    // 🚀 AUTO PLAY LOGIC 🚀
    LaunchedEffect(autoPlay) {
        if (autoPlay && !hasAutoPlayed && audioBase64.isNotEmpty()) {
            hasAutoPlayed = true
            playAudio(audioBase64, context,
                onLoading = { isLoading = it },
                onPlaying = { isPlaying = it },
                getPlayer = { mediaPlayer = it },
                currentPlayer = mediaPlayer
            )
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFE3F2FD), RoundedCornerShape(12.dp))
            .clickable {
                if (isLoading) return@clickable
                if (isPlaying) {
                    mediaPlayer?.pause()
                    isPlaying = false
                } else {
                    scope.launch { playAudio(audioBase64, context,
                        onLoading = { isLoading = it },
                        onPlaying = { isPlaying = it },
                        getPlayer = { mediaPlayer = it },
                        currentPlayer = mediaPlayer
                    ) }
                }
            }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp), color = PrimaryColor, strokeWidth = 3.dp)
        } else {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Play/Pause",
                tint = PrimaryColor,
                modifier = Modifier.size(32.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = if (isLoading) "ဖွင့်ရန် ပြင်ဆင်နေပါသည်..." else if (isPlaying) "ဖွင့်နေပါသည်..." else "အသံဖိုင် နားထောင်မည်",
            color = PrimaryColor,
            fontWeight = FontWeight.Bold
        )
    }
}

// 🚀 Helper Function
private suspend fun playAudio(
    sourceData: String,
    context: Context,
    onLoading: (Boolean) -> Unit,
    onPlaying: (Boolean) -> Unit,
    getPlayer: (MediaPlayer) -> Unit,
    currentPlayer: MediaPlayer?
) {
    if (!SessionEventGate.isActive()) return
    if (currentPlayer != null) {
        OrderAutoAudioPolicy.startIfCurrent(context, currentPlayer)
        onPlaying(true)
        return
    }

    onLoading(true)
    var createdPlayer: MediaPlayer? = null
    try {
        val mediaPlayer = MediaPlayer().apply {
            createdPlayer = this
            OrderAutoAudioPolicy.bindRecordedPlayer(context, this)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )

            // Ensure HTTPS force replacement inside player as well for safety
            val source = sourceData.trim().replace("http://", "https://")

            AppLog.d("AudioPlayer", "Playback requested")

            if (source.startsWith("http://") || source.startsWith("https://")) {
                if (com.christayza.pickuptaxi.core.backend.BackendMedia.isFederated(source)) {
                    withContext(Dispatchers.IO) { com.christayza.pickuptaxi.core.backend.BackendMedia.setDataSource(this@apply, context, source) }
                } else setDataSource(source)
                prepareAsync()
                setOnPreparedListener {
                    onLoading(false)
                    OrderAutoAudioPolicy.startIfCurrent(context, this)
                    onPlaying(true)
                }
                setOnErrorListener { _, what, extra ->
                    AppLog.e("AudioPlayer", "Network playback error: what=$what extra=$extra")
                    onLoading(false)
                    onPlaying(false)
                    Toast.makeText(context, "Network Error: အသံဖိုင် ဖွင့်၍ မရပါ", Toast.LENGTH_SHORT).show()
                    true
                }
            } else {
                withContext(Dispatchers.IO) {
                    val tempFile = File.createTempFile("audio", ".m4a", context.cacheDir)
                    try {
                        val bytes = android.util.Base64.decode(source, android.util.Base64.DEFAULT)
                        tempFile.writeBytes(bytes)
                        FileInputStream(tempFile).use { fis ->
                            setDataSource(fis.fd)
                        }
                        prepare()
                    } finally {
                        tempFile.delete()
                    }
                }
                onLoading(false)
                OrderAutoAudioPolicy.startIfCurrent(context, this)
                onPlaying(true)
            }

            setOnCompletionListener {
                onPlaying(false)
                seekTo(0)
            }
        }
        getPlayer(mediaPlayer)
    } catch (e: Exception) {
        runCatching { createdPlayer?.release() }
        AppLog.e("AudioPlayer", "Player exception", e)
        onLoading(false)
        Toast.makeText(context, "Error: အသံဖိုင် ဖွင့်၍ မရပါ", Toast.LENGTH_SHORT).show()
    }
}
