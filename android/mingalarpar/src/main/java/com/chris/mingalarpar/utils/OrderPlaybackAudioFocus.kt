package com.chris.mingalarpar.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 *
 * Ask other apps to duck through Android audio focus.
 * Never stop Mingalarpar-owned lifecycle/system audio players.
 */
object OrderPlaybackAudioFocus {
    private const val WATCHDOG_MS = 120_000L
    private const val OWNER_FOREGROUND = "foreground"
    private const val OWNER_BACKGROUND = "background"

    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val ownerCounts = linkedMapOf<String, Int>()
    private val watchdogs = linkedMapOf<String, Runnable>()

    private var manager: AudioManager? = null
    private var request: AudioFocusRequest? = null
    private var legacyListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusGranted = false

    @JvmStatic
    fun acquireForeground(context: Context): Boolean = acquire(context, OWNER_FOREGROUND)

    @JvmStatic
    fun releaseForeground() = release(OWNER_FOREGROUND)

    @JvmStatic
    fun acquireBackground(context: Context): Boolean = acquire(context, OWNER_BACKGROUND)

    @JvmStatic
    fun releaseBackground() = release(OWNER_BACKGROUND)

    private fun acquire(context: Context, owner: String): Boolean = synchronized(lock) {
        ownerCounts[owner] = (ownerCounts[owner] ?: 0) + 1
        armWatchdogLocked(owner)

        if (manager != null && focusGranted) return@synchronized true

        val audio = context.applicationContext
            .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: run {
                decrementOwnerLocked(owner)
                return@synchronized false
            }

        manager = audio
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                request = req
                audio.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                val listener = AudioManager.OnAudioFocusChangeListener { }
                legacyListener = listener
                @Suppress("DEPRECATION")
                audio.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        focusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!focusGranted) {
            decrementOwnerLocked(owner)
            if (ownerCounts.isEmpty()) abandonLocked()
        }
        focusGranted
    }

    private fun release(owner: String) = synchronized(lock) {
        decrementOwnerLocked(owner)
        if (ownerCounts.isEmpty()) abandonLocked()
    }

    private fun decrementOwnerLocked(owner: String) {
        val current = ownerCounts[owner] ?: 0
        when {
            current <= 1 -> {
                ownerCounts.remove(owner)
                watchdogs.remove(owner)?.let(handler::removeCallbacks)
            }
            else -> ownerCounts[owner] = current - 1
        }
    }

    private fun armWatchdogLocked(owner: String) {
        watchdogs.remove(owner)?.let(handler::removeCallbacks)
        val watchdog = Runnable {
            synchronized(lock) {
                ownerCounts.remove(owner)
                watchdogs.remove(owner)
                if (ownerCounts.isEmpty()) abandonLocked()
            }
        }
        watchdogs[owner] = watchdog
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    private fun abandonLocked() {
        val audio = manager
        if (audio != null && focusGranted) {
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
