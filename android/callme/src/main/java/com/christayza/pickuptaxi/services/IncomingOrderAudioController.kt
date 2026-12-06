package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.utils.OrderPlaybackAudioFocus
import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import com.christayza.pickuptaxi.utils.IncomingOrderIntroPlayer
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import com.taxi.core.core.logging.AppLog
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class IncomingOrderAudioController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAudioFinished: (String) -> Unit,
    private val onIdle: () -> Unit,
    private val onPlaybackChanged: (String, Boolean) -> Unit = { _, _ -> }
) : Closeable {
    private val epoch = SessionEventGate.snapshot()?.epoch
    private var closed = false
    private val queue = ArrayDeque<AudioRequest>()
    private var mediaPlayer: MediaPlayer? = null
    private var audioFile: File? = null
    private var currentOrderId = ""
    private var preparingOrderId = ""
    private var introJob: Job? = null
    private var focusLease: OrderPlaybackAudioFocus.Lease? = null

    fun enqueue(orderId: String, value: String, customerOrder: Boolean = false) {
        if (closed || !SessionEventGate.isCurrent(epoch)) return
        if ((!customerOrder && value.isBlank()) || isKnown(orderId)) return
        queue.addLast(AudioRequest(orderId, value, customerOrder))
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
        if (closed || !SessionEventGate.isCurrent(epoch)) return
        if (mediaPlayer != null || preparingOrderId.isNotBlank()) return
        val request = queue.pollFirst() ?: run {
            onIdle()
            return
        }
        preparingOrderId = request.orderId
        scope.launch {
            val prepared = runCatching { if (request.value.isBlank() && request.customerOrder) PreparedAudio("android.resource://${context.packageName}/${com.christayza.pickuptaxi.R.raw.cus}", null) else prepareAudioSource(request.value) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (closed || !SessionEventGate.isCurrent(epoch) || preparingOrderId != request.orderId) {
                    prepared?.temporaryFile?.delete()
                    startNext()
                    return@withContext
                }
                preparingOrderId = ""
                if (prepared == null) {
                    startNext()
                    return@withContext
                }
                val player = MediaPlayer()
                currentOrderId = request.orderId
                audioFile = prepared.temporaryFile
                mediaPlayer = player
                OrderAutoAudioPolicy.bindRecordedPlayer(context, player)
                runCatching {
                    // Owned by this player's lifecycle; release/stop releases its CPU wake lock.
                    player.setWakeMode(context.applicationContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    if (request.value.isBlank() && request.customerOrder) player.setDataSource(context, android.net.Uri.parse(prepared.source)) else player.setDataSource(prepared.source)
                    player.setOnPreparedListener { prepared ->
                        if (closed || introJob != null || !SessionEventGate.isCurrent(epoch) ||
                            mediaPlayer !== prepared || currentOrderId != request.orderId) {
                            return@setOnPreparedListener
                        }
                        OrderAutoAudioPolicy.applyRecordedPlayer(context, prepared)
                        // Cancellation releases only THIS intro.
                        // Muting changes volume, never playback duration or the acceptance clock.
                        introJob?.cancel()
                        focusLease = OrderPlaybackAudioFocus.acquireBackground(context)
                        onPlaybackChanged(request.orderId, true)
                        // Publish the job before an immediately completed/failed intro can clean up.
                        introJob = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
                            var recordedStarted = false
                            try {
                                if (request.value.isNotBlank()) IncomingOrderIntroPlayer.playAndWait(context, customerOrder = request.customerOrder)
                                if (!closed && SessionEventGate.isCurrent(epoch) &&
                                    mediaPlayer === prepared && currentOrderId == request.orderId) {
                                    recordedStarted = OrderAutoAudioPolicy.startIfCurrent(context, prepared)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                AppLog.w(TAG, "Order intro could not be played", error)
                            } finally {
                                // Completion/error of the recording owns cleanup after a successful start.
                                // Cancellation, session expiry, or intro failure owns cleanup before start.
                                if (!recordedStarted && mediaPlayer === prepared) {
                                    finishCurrent(request.orderId)
                                }
                            }
                        }
                        introJob?.start()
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
        if (com.christayza.pickuptaxi.core.backend.BackendMedia.isFederated(value)) {
            val file = com.christayza.pickuptaxi.core.backend.BackendMedia.download(context, value)
            return PreparedAudio(file.absolutePath, file)
        }
        if (value.startsWith("http://") || value.startsWith("https://")) {
            return PreparedAudio(value, null)
        }
        val encoded = value.substringAfter("base64,", value)
        require(encoded.length <= MAX_ENCODED_AUDIO_CHARS) { "Order audio is too large" }
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val file = File.createTempFile("incoming_order_", ".audio", context.cacheDir)
        FileOutputStream(file).use { it.write(bytes) }
        return PreparedAudio(file.absolutePath, file)
    }

    private fun finishCurrent(orderId: String) {
        if (currentOrderId != orderId) return
        try {
            introJob?.cancel()
            introJob = null
            onPlaybackChanged(orderId, false)
            mediaPlayer?.let { OrderAutoAudioPolicy.unbindRecordedPlayer(it) }
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            audioFile?.delete()
            audioFile = null
            currentOrderId = ""
        } finally {
            focusLease?.close()
            focusLease = null
        }
        if (!closed && SessionEventGate.isCurrent(epoch)) onAudioFinished(orderId)
        startNext()
    }

    override fun close() {
        closed = true
        try {
            introJob?.cancel()
            introJob = null
            if (currentOrderId.isNotBlank()) onPlaybackChanged(currentOrderId, false)
            queue.clear()
            preparingOrderId = ""
            currentOrderId = ""
            mediaPlayer?.let { OrderAutoAudioPolicy.unbindRecordedPlayer(it) }
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            audioFile?.delete()
            audioFile = null
        } finally {
            focusLease?.close()
            focusLease = null
        }
    }

    private data class AudioRequest(
        val orderId: String,
        val value: String,
        val customerOrder: Boolean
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
