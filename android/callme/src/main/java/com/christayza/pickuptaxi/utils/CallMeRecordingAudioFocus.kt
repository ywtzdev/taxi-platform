package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * One microphone recording owns one lease. Active calls and a second recorder are hard blocks.
 * App-owned short audio is stopped, exclusive focus is requested, and readable controllable
 * MUSIC/NOTIFICATION/SYSTEM/RING/ALARM streams are muted to 0 when Android permits it.
 * OEM/restricted stream failures and audio-focus denial are best-effort and never block the mic.
 */
object CallMeRecordingAudioFocus {
    private class Lease(
        val id: Long,
        val audio: AudioManager,
        val context: Context,
        val onLost: (() -> Unit)?
    ) {
        var request: Any? = null
        var listener: AudioManager.OnAudioFocusChangeListener? = null
        var granted = false
        var lost = false
        var releasing = false
        var guard: Runnable? = null
        val originals = linkedMapOf<Int, Int>()
        val attempted = linkedSetOf<Int>()
        val silenced = linkedSetOf<Int>()
    }

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var nextId = 0L
    @Volatile private var current: Lease? = null
    private var restoreFailures = emptySet<Int>()
    private var failureReason = ""

    private val controlledStreams = listOf(
        AudioManager.STREAM_MUSIC,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_SYSTEM,
        AudioManager.STREAM_RING,
        AudioManager.STREAM_ALARM
    )

    fun lastFailureReason(): String = synchronized(lock) { failureReason }
    fun lastRestoreFailures(): Set<Int> = synchronized(lock) { restoreFailures.toSet() }
    fun isActive(): Boolean = current != null
    fun currentLeaseId(): Long? = synchronized(lock) { current?.id }

    fun acquireExclusive(context: Context, onInterrupted: (() -> Unit)? = null): Boolean = synchronized(lock) {
        RecordingSilenceRules.hardBlockReason(
            recordingAlreadyActive = current != null,
            communicationActive = false
        )?.let { reason ->
            failureReason = reason
            return@synchronized false
        }
        failureReason = ""
        val audio = runCatching {
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull() ?: run {
            failureReason = "AUDIO_SERVICE_UNAVAILABLE"
            return@synchronized false
        }
        RecordingSilenceRules.hardBlockReason(
            recordingAlreadyActive = false,
            communicationActive = runCatching { audio.mode != AudioManager.MODE_NORMAL }.getOrDefault(true)
        )?.let { reason ->
            failureReason = reason
            return@synchronized false
        }

        val owner = Lease(++nextId, audio, context.applicationContext, onInterrupted)
        current = owner
        OrderAutoAudioPolicy.refreshRecordingSilence(owner.context)

        // Do not dismiss order UI. Stop only app-owned audible playback.
        runCatching { AppAudioRegistry.stopShortAudio() }
        // Intro and recorded-order players remain bound and muted; keep their completion clocks.

        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (
                change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            ) {
                interrupt(owner.id, "AUDIO_FOCUS_LOST")
            }
        }
        owner.listener = listener

        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                owner.request = request
                audio.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                audio.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        if (current !== owner || owner.lost) {
            failureReason = "AUDIO_FOCUS_LOST"
            if (current === owner) releaseLocked(owner)
            return@synchronized false
        }

        // Same final Mingalar Par policy: focus denial is nonfatal.
        owner.granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        // Snapshot all readable streams before any write because OEMs may link streams.
        controlledStreams.forEach { stream ->
            val original = runCatching { audio.getStreamVolume(stream) }.getOrNull()
            if (original != null && original >= 0) owner.originals[stream] = original
        }

        val volumeFixed = runCatching { audio.isVolumeFixed }.getOrDefault(false)
        if (!volumeFixed) {
            owner.originals.forEach { (stream, original) ->
                if (original > 0) {
                    owner.attempted.add(stream)
                    runCatching { audio.setStreamVolume(stream, 0, 0) }
                    if (runCatching { audio.getStreamVolume(stream) == 0 }.getOrDefault(false)) {
                        owner.silenced.add(stream)
                    }
                } else if (original == 0) {
                    owner.silenced.add(stream)
                }
            }
        }

        if (owner.lost || current !== owner) {
            failureReason = "AUDIO_FOCUS_LOST"
            if (current === owner) releaseLocked(owner)
            return@synchronized false
        }

        startGuard(owner)
        failureReason = ""
        true
    }

    /** Stop recording if a call starts or a stream that this lease actually silenced becomes audible. */
    fun verifySilence(leaseId: Long?): Boolean {
        val owner = synchronized(lock) {
            current?.takeIf {
                leaseId != null && it.id == leaseId && !it.lost && !it.releasing
            }
        } ?: return false

        if (runCatching { owner.audio.mode != AudioManager.MODE_NORMAL }.getOrDefault(true)) {
            interrupt(owner.id, "CALL_OR_COMMUNICATION_STARTED")
            return false
        }

        OrderAutoAudioPolicy.refreshRecordingSilence(owner.context)
        val quiet = owner.silenced.all { stream ->
            runCatching { owner.audio.getStreamVolume(stream) == 0 }.getOrDefault(true)
        }
        if (!quiet) interrupt(owner.id, "SILENCE_LOST")
        return quiet
    }

    fun release() = synchronized(lock) { current?.let(::releaseLocked) }

    fun release(leaseId: Long?) = synchronized(lock) {
        if (leaseId != null) current?.takeIf { it.id == leaseId }?.let(::releaseLocked)
    }

    private fun startGuard(owner: Lease) {
        val runnable = object : Runnable {
            override fun run() {
                val active = synchronized(lock) {
                    current === owner && !owner.releasing && !owner.lost
                }
                if (!active) return
                if (verifySilence(owner.id)) main.postDelayed(this, 250L)
            }
        }
        owner.guard = runnable
        main.postDelayed(runnable, 250L)
    }

    private fun interrupt(id: Long, reason: String) {
        val owner = synchronized(lock) {
            val found = current?.takeIf { it.id == id && !it.releasing } ?: return
            if (found.lost) return
            found.lost = true
            failureReason = reason
            found
        }

        val posted = runCatching {
            main.post {
                try {
                    val stillOwner = synchronized(lock) { current === owner && !owner.releasing }
                    if (stillOwner) runCatching { owner.onLost?.invoke() }
                } finally {
                    synchronized(lock) {
                        if (current === owner) releaseLocked(owner)
                    }
                }
            }
        }.getOrDefault(false)

        if (!posted) {
            try {
                val stillOwner = synchronized(lock) { current === owner && !owner.releasing }
                if (stillOwner) runCatching { owner.onLost?.invoke() }
            } finally {
                synchronized(lock) {
                    if (current === owner) releaseLocked(owner)
                }
            }
        }
    }

    private fun releaseLocked(owner: Lease) {
        if (current !== owner || owner.releasing) return
        owner.releasing = true
        owner.guard?.let(main::removeCallbacks)
        owner.guard = null

        val failures = mutableSetOf<Int>()
        val restoreTargets = linkedMapOf<Int, Int>()
        val volumesNow = owner.attempted.associateWith { stream ->
            runCatching { owner.audio.getStreamVolume(stream) }.getOrNull()
        }

        owner.attempted.forEach { stream ->
            // Restore only a verified write owned by this lease; unknown readback is not consent.
            if (stream !in owner.silenced || volumesNow[stream] == null) return@forEach
            val original = owner.originals.getValue(stream)
            // Do not overwrite a nonzero user/other-owner change made during recording.
            if (RecordingSilenceRules.shouldRestore(volumesNow[stream], original)) {
                val maximum = runCatching { owner.audio.getStreamMaxVolume(stream) }.getOrNull()
                val target = if (maximum != null && maximum >= 0) {
                    original.coerceIn(0, maximum)
                } else {
                    original
                }
                restoreTargets[stream] = target
                if (runCatching { owner.audio.setStreamVolume(stream, target, 0) }.isFailure) {
                    failures.add(stream)
                }
            }
        }

        restoreTargets.forEach { (stream, target) ->
            if (!runCatching { owner.audio.getStreamVolume(stream) == target }.getOrDefault(false)) {
                failures.add(stream)
            }
        }

        val request = owner.request
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request is AudioFocusRequest) {
                owner.audio.abandonAudioFocusRequest(request)
            } else {
                @Suppress("DEPRECATION")
                owner.listener?.let { owner.audio.abandonAudioFocus(it) }
            }
        }

        restoreFailures = failures
        current = null
        OrderAutoAudioPolicy.refreshRecordingSilence(owner.context)
    }
}
