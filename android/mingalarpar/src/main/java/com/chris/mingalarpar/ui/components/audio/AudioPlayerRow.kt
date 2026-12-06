package com.chris.mingalarpar.ui.components.audio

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
import com.chris.mingalarpar.ui.theme.PrimaryColor
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import com.chris.mingalarpar.utils.SessionEventGate

@Composable
fun AudioPlayerRow(audioBase64: String, context: Context, autoPlay: Boolean = false) {
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    var isPlaying by remember(audioBase64, epoch) { mutableStateOf(false) }
    var isLoading by remember(audioBase64, epoch) { mutableStateOf(false) }
    var mediaPlayer by remember(audioBase64, epoch) { mutableStateOf<MediaPlayer?>(null) }
    var hasAutoPlayed by remember(audioBase64, epoch) { mutableStateOf(false) }
    var playbackJob by remember(audioBase64, epoch) { mutableStateOf<Job?>(null) }

    DisposableEffect(audioBase64, epoch) {
        onDispose {
            playbackJob?.cancel()
            val player = mediaPlayer
            mediaPlayer = null
            if (player != null) {
                runCatching { com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(player) }
                runCatching { player.stop() }
                runCatching { player.release() }
            }
        }
    }

    // 🚀 AUTO PLAY LOGIC 🚀
    LaunchedEffect(autoPlay, audioBase64, epoch) {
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
            .background(Color(0xFFE3F2FD), RoundedCornerShape(16.dp))
            .clickable {
                if (isLoading) return@clickable
                if (isPlaying) {
                    runCatching { mediaPlayer?.pause() }
                    isPlaying = false
                } else {
                    playbackJob = scope.launch { playAudio(audioBase64, context,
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
    getPlayer: (MediaPlayer?) -> Unit,
    currentPlayer: MediaPlayer?
) {
    val owner = SessionEventGate.snapshot() ?: return
    if (currentPlayer != null) {
        var started = false
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.startOrHold(currentPlayer) {
            if (SessionEventGate.isCurrent(owner.epoch)) {
                runCatching {
                    currentPlayer.start()
                    started = true
                }
            }
        }
        onPlaying(started)
        return
    }

    onLoading(true)
    val mediaPlayer = MediaPlayer()
    getPlayer(mediaPlayer) // Disposal/logout can release a player even while its HTTP preparation is pending.
    try {
        mediaPlayer.apply {
            com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.registerPlayer(this)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build()
            )

            // Ensure HTTPS force replacement inside player as well for safety
            val source = sourceData.trim().replace("http://", "https://")

            AppLog.d("AudioPlayer", "Playback requested")

            setOnPreparedListener {
                if (!SessionEventGate.isCurrent(owner.epoch)) {
                    runCatching { com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(this) }
                    runCatching { release() }
                    return@setOnPreparedListener
                }
                onLoading(false)
                var started = false
                com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.startOrHold(this) {
                    if (SessionEventGate.isCurrent(owner.epoch)) {
                        runCatching {
                            start()
                            started = true
                        }
                    }
                }
                onPlaying(started)
            }
            setOnErrorListener { _, what, extra ->
                AppLog.e("AudioPlayer", "Network playback error: what=$what extra=$extra")
                if (SessionEventGate.isCurrent(owner.epoch)) { onLoading(false); onPlaying(false); getPlayer(null) }
                runCatching { setOnPreparedListener(null) }
                runCatching { setOnCompletionListener(null) }
                runCatching { setOnErrorListener(null) }
                runCatching { com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(this) }
                runCatching { release() }
                true
            }
            if (source.startsWith("http://") || source.startsWith("https://")) {
                com.chris.mingalarpar.core.backend.BackendMedia.setDataSource(this, context, source)
            } else {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    require(source.length <= 40_000_000) { "Audio exceeds size limit" }
                    val tempFile = File.createTempFile("audio", ".m4a", context.cacheDir)
                    try {
                        tempFile.writeBytes(android.util.Base64.decode(source, android.util.Base64.DEFAULT))
                        java.io.FileInputStream(tempFile).use { setDataSource(it.fd) }
                    } finally { tempFile.delete() }
                }
            }
            SessionEventGate.requireCurrent(owner.epoch)
            setOnCompletionListener {
                if (SessionEventGate.isCurrent(owner.epoch)) {
                    onPlaying(false)
                    runCatching { seekTo(0) }
                }
            }
            prepareAsync()
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(mediaPlayer)
        runCatching { mediaPlayer.release() }
        throw cancelled
    } catch (e: Exception) {
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(mediaPlayer)
        runCatching { mediaPlayer.release() }
        AppLog.e("AudioPlayer", "Player exception", e)
        if (SessionEventGate.isCurrent(owner.epoch)) {
            getPlayer(null); onLoading(false); onPlaying(false)
            Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("Error: Unable to play audio", "အမှား - အသံဖိုင် ဖွင့်၍မရပါ"), Toast.LENGTH_SHORT).show()
        }
    }
}
