package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.Closeable

/**
 * Ports Mingalar's cooperative exclusive focus across intro + recorded order audio.
 * Other apps decide how to honor focus; Android does not grant OS-wide mute control.
 * Leaves CallMe lifecycle/system players and system stream volumes alone.
 */
object OrderPlaybackAudioFocus {
    private const val WATCHDOG_MS = 120_000L
    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val leases = linkedMapOf<Long, Runnable>()
    private var nextId = 0L
    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null
    private var legacyListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusGranted = false
    private var focusGeneration = 0L

    /** Each successful acquisition owns exactly one idempotent release. */
    class Lease internal constructor(private val id: Long, val owner: String) : Closeable {
        override fun close() = release(id)
    }

    fun acquireForeground(context: Context): Lease? = acquire(context, "foreground")
    fun acquireBackground(context: Context): Lease? = acquire(context, "background")

    private fun acquire(context: Context, owner: String): Lease? = synchronized(lock) {
        // A new order must never steal focus from this app's microphone session.
        if (CallMeRecordingAudioFocus.isActive()) return@synchronized null
        if (!focusGranted) {
            // A recorder or another app may have taken focus since the previous order.
            if (manager != null) abandonLocked()
            val audio = context.applicationContext
                .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return@synchronized null
            manager = audio
            val generation = ++focusGeneration
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                synchronized(lock) {
                    if (generation == focusGeneration) {
                        focusGranted = change == AudioManager.AUDIOFOCUS_GAIN
                    }
                }
            }
            val result = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(listener, handler)
                        .build()
                    request = req
                    audio.requestAudioFocus(req)
                } else {
                    legacyListener = listener
                    @Suppress("DEPRECATION")
                    audio.requestAudioFocus(
                        listener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                    )
                }
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            focusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!focusGranted) {
                abandonLocked()
                return@synchronized null
            }
        }
        // No lease is published for a failed request. Each watchdog expires only its lease.
        val id = ++nextId
        val watchdog = Runnable { release(id) }
        leases[id] = watchdog
        handler.postDelayed(watchdog, WATCHDOG_MS)
        Lease(id, owner)
    }

    private fun release(id: Long) = synchronized(lock) {
        val watchdog = leases.remove(id) ?: return@synchronized
        handler.removeCallbacks(watchdog)
        if (leases.isEmpty()) abandonLocked()
    }

    private fun abandonLocked() {
        // Ignore late callbacks from a request that has already been abandoned.
        focusGeneration++
        manager?.let { audio ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    request?.let(audio::abandonAudioFocusRequest)
                } else {
                    @Suppress("DEPRECATION")
                    legacyListener?.let(audio::abandonAudioFocus)
                }
            }
        }
        request = null
        legacyListener = null
        manager = null
        focusGranted = false
    }
}
