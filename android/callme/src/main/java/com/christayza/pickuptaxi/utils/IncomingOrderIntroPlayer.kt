package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.christayza.pickuptaxi.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 *
 * Correct sequencing contract:
 *
 * Foreground:
 *   playAndWait(context)
 *   -> suspend until callmetaxi_order.wav finishes/fails
 *   -> caller starts its EXISTING prepared order MediaPlayer
 *
 * Background overlay:
 *   playThen(context) { existing prepared player.start() }
 *
 * This intentionally does NOT own, release, reset, or otherwise mutate the
 * existing recorded-order MediaPlayer. It owns only the short raw intro.
 */
object IncomingOrderIntroPlayer {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<MediaPlayer>()
    fun cancelAll() {
        active.toList().forEach { player ->
            active.remove(player)
            OrderAutoAudioPolicy.unbindRecordedPlayer(player)
            runCatching { player.setOnPreparedListener(null) }
            runCatching { player.setOnCompletionListener(null) }
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
    }

    suspend fun playAndWait(context: Context, customerOrder: Boolean = false) {
        val appContext = context.applicationContext
        val generation = SessionEventGate.snapshot()?.epoch ?: return

        suspendCancellableCoroutine<Unit> { continuation ->
            var ownedIntro: MediaPlayer? = null

            fun releaseOwnedIntro() {
                val player = ownedIntro
                ownedIntro = null
                player?.let { active.remove(it); OrderAutoAudioPolicy.unbindRecordedPlayer(it) }

                runCatching {
                    if (player?.isPlaying == true) {
                        player.stop()
                    }
                }
                runCatching { player?.reset() }
                runCatching { player?.release() }
            }

            continuation.invokeOnCancellation {
                mainHandler.post {
                    releaseOwnedIntro()
                }
            }

            mainHandler.post {
                if (!continuation.isActive || !SessionEventGate.isCurrent(generation)) {
                    continuation.cancel()
                    releaseOwnedIntro()
                    return@post
                }

                ownedIntro = startOwnedIntro(
                    context = appContext,
                    customerOrder = customerOrder,
                    onFinished = {
                        ownedIntro = null
                        if (continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    }
                )
            }
        }
    }

    fun playThen(
        context: Context,
        onFinished: () -> Unit
    ) {
        val appContext = context.applicationContext
        val generation = SessionEventGate.snapshot()?.epoch ?: return
        mainHandler.post {
            if (!SessionEventGate.isCurrent(generation)) return@post
            startOwnedIntro(
                context = appContext,
                onFinished = onFinished
            )
        }
    }

    /**
     * Returns the owned intro player while active.
     * Completion/error always releases ONLY this intro player.
     * If intro setup fails, onFinished is still called (fail-open).
     */
    private fun startOwnedIntro(
        context: Context,
        customerOrder: Boolean = false,
        onFinished: () -> Unit
    ): MediaPlayer? {
        val generation = SessionEventGate.snapshot()?.epoch ?: return null
        var player: MediaPlayer? = null
        var finished = false

        fun finishOnce() {
            if (finished) return
            finished = true

            val owned = player
            player = null
            owned?.let { active.remove(it); OrderAutoAudioPolicy.unbindRecordedPlayer(it) }

            runCatching {
                if (owned?.isPlaying == true) {
                    owned.stop()
                }
            }
            runCatching { owned?.reset() }
            runCatching { owned?.release() }

            if (SessionEventGate.isCurrent(generation)) runCatching { onFinished() }
        }

        return try {
            val afd = context.resources.openRawResourceFd(if (customerOrder) R.raw.cus else R.raw.callme_order)
                ?: run {
                    finishOnce()
                    return null
                }

            val created = MediaPlayer()
            player = created
            active.add(created)
            OrderAutoAudioPolicy.bindRecordedPlayer(context, created)

            try {
                created.setWakeMode(context.applicationContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
                created.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                created.setDataSource(
                    afd.fileDescriptor,
                    afd.startOffset,
                    afd.length
                )
            } finally {
                runCatching { afd.close() }
            }

            created.setOnCompletionListener {
                finishOnce()
            }

            created.setOnErrorListener { _, _, _ ->
                finishOnce()
                true
            }

            created.setOnPreparedListener { prepared ->
                runCatching {
                    OrderAutoAudioPolicy.startIfCurrent(context, prepared)
                }.onFailure {
                    finishOnce()
                }
            }

            created.prepareAsync()
            created
        } catch (_: Throwable) {
            finishOnce()
            null
        }
    }
}
