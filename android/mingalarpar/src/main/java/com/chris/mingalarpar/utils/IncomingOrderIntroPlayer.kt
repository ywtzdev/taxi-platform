package com.chris.mingalarpar.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.chris.mingalarpar.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 *
 * Correct sequencing contract:
 *
 * Foreground:
 *   playAndWait(context)
 *   -> suspend until mingalarpar_order.wav finishes/fails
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

    suspend fun playAndWait(context: Context) {
        val appContext = context.applicationContext
        while (com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.isAnnouncementActive()) kotlinx.coroutines.delay(100L)

        suspendCancellableCoroutine<Unit> { continuation ->
            var ownedIntro: MediaPlayer? = null

            fun releaseOwnedIntro() {
                val player = ownedIntro
                ownedIntro = null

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
                if (!continuation.isActive) {
                    releaseOwnedIntro()
                    return@post
                }

                ownedIntro = startOwnedIntro(
                    context = appContext,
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
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        if (com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            if (SessionEventGate.isCurrent(epoch)) playThen(context, onFinished)
        }) return
        val appContext = context.applicationContext
        mainHandler.post {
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
        onFinished: () -> Unit
    ): MediaPlayer? {
        var player: MediaPlayer? = null
        var finished = false

        fun finishOnce() {
            if (finished) return
            finished = true

            val owned = player
            player = null

            runCatching {
                if (owned?.isPlaying == true) {
                    owned.stop()
                }
            }
            owned?.let { com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(it) }
            runCatching { owned?.reset() }
            runCatching { owned?.release() }

            runCatching { onFinished() }
        }

        return try {
            val afd = context.resources.openRawResourceFd(R.raw.callme_order)
                ?: run {
                    finishOnce()
                    return null
                }

            val created = MediaPlayer()
            player = created
            com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.registerPlayer(created)

            try {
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
                    com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.startOrHold(prepared) { prepared.start() }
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
