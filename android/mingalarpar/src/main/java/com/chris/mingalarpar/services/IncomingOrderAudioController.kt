package com.chris.mingalarpar.services

import com.chris.mingalarpar.utils.OrderAutoAudioPolicy

import com.chris.mingalarpar.utils.IncomingOrderIntroPlayer
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import com.taxi.core.core.logging.AppLog
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.chris.mingalarpar.utils.OrderPlaybackAudioFocus

internal class IncomingOrderAudioController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAudioFinished: (String) -> Unit,
    private val onIdle: () -> Unit
) : Closeable {
    private val queue = ArrayDeque<AudioRequest>()
    private var mediaPlayer: MediaPlayer? = null
    private var audioFile: File? = null
    private var currentOrderId = ""
    private var preparingOrderId = ""

    fun enqueue(orderId: String, value: String) {
        if (value.isBlank() || isKnown(orderId)) return
        queue.addLast(AudioRequest(orderId, value))
        startNext()
    }

    fun isKnown(orderId: String): Boolean =
        currentOrderId == orderId ||
            preparingOrderId == orderId ||
            queue.any { it.orderId == orderId }

    fun hasWork(): Boolean =
        mediaPlayer != null ||
            currentOrderId.isNotBlank() ||
            preparingOrderId.isNotBlank() ||
            queue.isNotEmpty()

    fun orderIds(): List<String> = buildList {
        addAll(queue.map { it.orderId })
        if (currentOrderId.isNotBlank()) add(currentOrderId)
        if (preparingOrderId.isNotBlank()) add(preparingOrderId)
    }.distinct()

    fun cancel(orderId: String) {
        val retained = queue.filterNot { it.orderId == orderId }
        queue.clear()
        retained.forEach(queue::addLast)
        if (preparingOrderId == orderId) preparingOrderId = ""
        if (currentOrderId == orderId) finishCurrent(orderId)
        if (!hasWork()) onIdle()
    }

    private fun startNext() {
        if (mediaPlayer != null || preparingOrderId.isNotBlank()) return
        val request = queue.pollFirst() ?: run {
            onIdle()
            return
        }
        preparingOrderId = request.orderId
        scope.launch {
            val prepared = withContext(Dispatchers.IO) { runCatching { prepareAudioSource(request.value) }.getOrNull() }
            withContext(Dispatchers.Main) {
                if (preparingOrderId != request.orderId) {
                    prepared?.temporaryFile?.delete()
                    startNext()
                    return@withContext
                }
                preparingOrderId = ""
                if (prepared == null) {
                    // A broken/missing audio source must not leave Accept locked
                    // forever. Treat playback as finished, then start the same
                    // mandatory final three-second Call Me window.
                    onAudioFinished(request.orderId)
                    startNext()
                    return@withContext
                }
                OrderPlaybackAudioFocus.acquireBackground(context)
                val player = MediaPlayer()
                currentOrderId = request.orderId
                audioFile = prepared.temporaryFile
                mediaPlayer = player
                OrderAutoAudioPolicy.bindRecordedPlayer(context, player)
                runCatching {
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    player.setDataSource(prepared.source)
                    player.setOnPreparedListener { prepared ->
                        runCatching { OrderAutoAudioPolicy.applyRecordedPlayer(context, prepared) }
                        IncomingOrderIntroPlayer.playThen(context) {
                            if (currentOrderId != request.orderId || mediaPlayer !== prepared) return@playThen
                            // If the order/service stopped during intro, prepared may be
                            // released already; fail closed instead of crashing.
                            val started = runCatching {
                                com.chris.mingalarpar.utils.OrderAutoAudioPolicy.startRecordedPlayer(context, prepared)
                            }.getOrDefault(false)
                            if (!started) {
                                finishCurrent(request.orderId)
                            }
                        }
                    }
                    player.setOnCompletionListener { finishCurrent(request.orderId) }
                    player.setOnErrorListener { _, _, _ ->
                        finishCurrent(request.orderId)
                        true
                    }
                    player.prepareAsync()
                }.onFailure {
                    AppLog.w(TAG, "Order audio could not be played", it)
                    finishCurrent(request.orderId)
                }
            }
        }
    }

    private fun prepareAudioSource(value: String): PreparedAudio {
        val trimmed = value.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val secureUrl = trimmed.replaceFirst("http://", "https://")
            val file = com.chris.mingalarpar.core.backend.BackendMedia.download(context, secureUrl)
            return PreparedAudio(file.absolutePath, file)
        }
        val encoded = trimmed.substringAfter("base64,", trimmed)
        require(encoded.length <= MAX_ENCODED_AUDIO_CHARS) { "Order audio is too large" }
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val file = File.createTempFile("incoming_order_", ".audio", context.cacheDir)
        FileOutputStream(file).use { it.write(bytes) }
        return PreparedAudio(file.absolutePath, file)
    }

    private fun releasePlayerSafely(player: MediaPlayer?) {
        if (player == null) return
        runCatching { player.setOnPreparedListener(null) }
        runCatching { player.setOnCompletionListener(null) }
        runCatching { player.setOnErrorListener(null) }
        runCatching { OrderAutoAudioPolicy.unbindRecordedPlayer(player) }
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.release() }
    }

    private fun finishCurrent(orderId: String) {
        if (currentOrderId != orderId) return
        val player = mediaPlayer
        mediaPlayer = null
        releasePlayerSafely(player)
        runCatching { OrderPlaybackAudioFocus.releaseBackground() }
        runCatching { audioFile?.delete() }
        audioFile = null
        currentOrderId = ""
        onAudioFinished(orderId)
        startNext()
    }

    override fun close() {
        queue.clear()
        preparingOrderId = ""
        currentOrderId = ""
        val player = mediaPlayer
        mediaPlayer = null
        releasePlayerSafely(player)
        runCatching { OrderPlaybackAudioFocus.releaseBackground() }
        runCatching { audioFile?.delete() }
        audioFile = null
    }

    private data class AudioRequest(
        val orderId: String,
        val value: String
    )

    private data class PreparedAudio(
        val source: String,
        val temporaryFile: File?
    )

    private companion object {
        const val MAX_ENCODED_AUDIO_CHARS = 4_000_000
        const val TAG = "OrderAudioV31"
    }
}
