package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer

/** Customer lifecycle assets use the same raw-only retry and silence policy as Driver. */
internal object CustomerLifecycleAudio {
    private val lock = Any()
    private var fallbackPlayer: MediaPlayer? = null

    fun play(context: Context, rawId: Int, expectedEpoch: String): Boolean = synchronized(lock) {
        if (!SessionEventGate.isCurrent(expectedEpoch) || OrderAutoAudioPolicy.isSilent(context)) return@synchronized false
        val app = context.applicationContext
        if (rawId == com.christayza.pickuptaxi.R.raw.end) {
            return@synchronized CustomerCompletionAudio.play(app, rawId, expectedEpoch)
        }
        if (AppAudioRegistry.playRawOnly(app, rawId)) return@synchronized true
        // No device/default/selected sound replaces these two bundled assets.
        var candidate: MediaPlayer? = null
        val played = runCatching {
            fallbackPlayer?.let { release(it) }
            val player = MediaPlayer.create(app, rawId) ?: return@runCatching false
            candidate = player
            fallbackPlayer = player
            OrderAutoAudioPolicy.bindRecordedPlayer(app, player)
            player.setOnCompletionListener { completed -> synchronized(lock) { release(completed) } }
            player.setOnErrorListener { failed, _, _ ->
                synchronized(lock) { release(failed) }
                true
            }
            if (!SessionEventGate.isCurrent(expectedEpoch) || OrderAutoAudioPolicy.isSilent(app)) return@runCatching false
            OrderAutoAudioPolicy.startIfCurrent(app, player)
        }.getOrDefault(false)
        if (!played) candidate?.let { release(it) }
        played
    }

    private fun release(player: MediaPlayer) {
        if (fallbackPlayer === player) fallbackPlayer = null
        OrderAutoAudioPolicy.unbindRecordedPlayer(player)
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.release() }
    }
}
