package com.taxi.core.utils

import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import java.util.Collections
import java.util.WeakHashMap

/**
 *
 * Order-recording playback only.
 * +350 mB = +3.5 dB.
 *
 * Does not modify Android system media volume.
 * Does not target alarm, notification, or chat-audio playback.
 */
object OrderAudioBoost {
    private const val TARGET_GAIN_MB = 350

    private val enhancers = Collections.synchronizedMap(
        WeakHashMap<MediaPlayer, LoudnessEnhancer>()
    )

    fun attach(player: MediaPlayer) {
        release(player)
        runCatching {
            LoudnessEnhancer(player.audioSessionId).apply {
                setTargetGain(TARGET_GAIN_MB)
                enabled = true
            }
        }.onSuccess { enhancer ->
            enhancers[player] = enhancer
        }
    }

    fun release(player: MediaPlayer?) {
        if (player == null) return
        val enhancer = enhancers.remove(player) ?: return
        runCatching { enhancer.enabled = false }
        runCatching { enhancer.release() }
    }
}
