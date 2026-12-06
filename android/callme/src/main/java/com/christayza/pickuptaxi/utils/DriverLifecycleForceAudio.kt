package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer
import android.os.SystemClock
import com.christayza.pickuptaxi.R

object DriverLifecycleForceAudio {
    private const val REMOTE_DEDUPE_MS = 12_000L
    private val lock = Any()
    @Volatile private var lastType: String = ""
    @Volatile private var lastAt: Long = 0L
    private var fallbackPlayer: MediaPlayer? = null

    /** CALLME_START_SOUND_YOUKSHI_V1: pressing Start plays youkshi.mp3 only (the departure sound belongs to
     *  the 100 m "trip_departed" event). The same arrival chat event arriving right after is not replayed. */
    fun forceArrival(context: Context, token: String): Boolean =
        force(context, "driver_arrived", R.raw.youkshi, token)

    fun forceCompleted(context: Context, token: String): Boolean =
        force(context, "trip_completed", R.raw.end, token)

    fun wasRecentlyForced(type: String): Boolean {
        val normalized = type.trim().lowercase()
        if (normalized != "trip_departed" && normalized != "trip_completed" && normalized != "driver_arrived") return false
        return lastType == normalized && SystemClock.elapsedRealtime() - lastAt in 0..REMOTE_DEDUPE_MS
    }

    private fun force(context: Context, type: String, resId: Int, token: String): Boolean = synchronized(lock) {
        if (!SessionEventGate.isActive() || OrderAutoAudioPolicy.isSilent(context)) return@synchronized false
        val now = SystemClock.elapsedRealtime()
        val normalized = type.trim().lowercase()
        // The meter/settlement success path is single-authority; this second fence protects rapid UI retries.
        if (lastType == normalized && now - lastAt in 0..1_500L) return true
        val app = context.applicationContext
        val played = if (AppAudioRegistry.playRawOnly(app, resId)) {
            true
        } else {
            runCatching {
                fallbackPlayer?.runCatching { stop() }
                fallbackPlayer?.let(OrderAutoAudioPolicy::unbindRecordedPlayer)
                fallbackPlayer?.release()
                fallbackPlayer = MediaPlayer.create(app, resId)?.apply {
                    OrderAutoAudioPolicy.bindRecordedPlayer(app, this)
                    setOnCompletionListener { completed ->
                        synchronized(lock) {
                            if (fallbackPlayer === completed) fallbackPlayer = null
                            OrderAutoAudioPolicy.unbindRecordedPlayer(completed)
                            completed.release()
                        }
                    }
                    setOnErrorListener { failed, _, _ ->
                        synchronized(lock) {
                            if (fallbackPlayer === failed) fallbackPlayer = null
                            OrderAutoAudioPolicy.unbindRecordedPlayer(failed)
                            failed.release()
                        }
                        true
                    }
                    OrderAutoAudioPolicy.startIfCurrent(app, this)
                }
                fallbackPlayer != null
            }.getOrDefault(false)
        }
        if (played) {
            lastType = normalized
            lastAt = now
        }
        played
    }
}
