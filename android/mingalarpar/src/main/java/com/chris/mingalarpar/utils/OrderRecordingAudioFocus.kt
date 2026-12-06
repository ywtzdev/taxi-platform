package com.chris.mingalarpar.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * REVIEW CANDIDATE — not an Android/device-validated release.
 * One recording owns one lease. Old callbacks/cleanup cannot release a newer lease.
 * Unknown/unmodifiable system streams are best-effort only and must never block microphone recording.
 * Mingalarpar audio is stopped, audio focus is requested, and every readable controllable stream is muted when Android permits it.
 * This is not an OS-wide silence guarantee; no DND policy or active-call stream is changed.
 * Callers must stop/release the recorder before releasing their lease.
 */
object OrderRecordingAudioFocus {
    private class Lease(
        val id: Long,
        val audio: AudioManager,
        val onLost: (() -> Unit)?
    ) {
        var request: Any? = null
        var listener: AudioManager.OnAudioFocusChangeListener? = null
        var granted = false
        var lost = false
        var releasing = false
        val originals = linkedMapOf<Int, Int>()
        val attempted = linkedSetOf<Int>()
        val silenced = linkedSetOf<Int>()
    }

    private val lock = Any()
    private var nextId = 0L
    private var current: Lease? = null
    private var restoreFailures = emptySet<Int>()
    private var failureReason = ""
    fun lastFailureReason(): String = synchronized(lock) { failureReason }
    private val controlledStreams = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_SYSTEM, AudioManager.STREAM_RING, AudioManager.STREAM_ALARM)

    /** Call during a recording; if another app changes volume, stop rather than fight it. */
    fun verifySilence(leaseId: Long?): Boolean = synchronized(lock) {
        val owner = current?.takeIf { leaseId != null && it.id == leaseId && !it.lost && !it.releasing }
            ?: return@synchronized false
        if (runCatching { owner.audio.mode != AudioManager.MODE_NORMAL }.getOrDefault(true)) {
            failureReason = "CALL_OR_COMMUNICATION_STARTED"
            focusLost(owner.id)
            return@synchronized false
        }
        // Only streams that Android actually let this lease silence are guarded.
        // Restricted/linked OEM streams are best-effort and must not abort a valid microphone recording.
        val quiet = owner.silenced.all { stream ->
            runCatching { owner.audio.getStreamVolume(stream) == 0 }.getOrDefault(true)
        }
        if (!quiet) {
            failureReason = "SILENCE_LOST"
            focusLost(owner.id)
        }
        quiet
    }

    fun isActive(): Boolean = synchronized(lock) { current != null }
    fun currentLeaseId(): Long? = synchronized(lock) { current?.id }
    fun lastRestoreFailures(): Set<Int> = synchronized(lock) { restoreFailures.toSet() }

    fun acquireExclusive(context: Context, onFocusLost: (() -> Unit)? = null): Boolean = synchronized(lock) {
        // A second recorder must not silently take ownership from the first recorder.
        if (current != null) { failureReason = "RECORDING_ALREADY_ACTIVE"; return@synchronized false }
        failureReason = ""
        val audio = runCatching {
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull() ?: run {
            failureReason = "AUDIO_SERVICE_UNAVAILABLE"
            return@synchronized false
        }
        if (runCatching { audio.mode != AudioManager.MODE_NORMAL }.getOrDefault(true)) {
            failureReason = "CALL_OR_COMMUNICATION_ACTIVE"
            return@synchronized false
        }
        val owner = Lease(++nextId, audio, onFocusLost)
        current = owner // Blocks Mingalarpar short players during focus acquisition too.
        // Stop Mingalarpar-owned short audio first. A cleanup failure must not make the microphone unusable.
        runCatching { AppAudioRegistry.stopForRecording(context) }
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                focusLost(owner.id)
            }
        }
        owner.listener = listener
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                owner.request = request
                audio.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            }
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (current !== owner || owner.lost) {
            failureReason = "AUDIO_FOCUS_LOST"
            if (current === owner) releaseLocked(owner)
            return@synchronized false
        }
        // Audio focus improves isolation, but Android can legally deny it.
        // Recording still proceeds while Mingalarpar-owned audio stays blocked by the active lease.
        owner.granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        // Snapshot ALL streams before the first write (ring/notification can be linked).
        val streams = controlledStreams
        streams.forEach { stream ->
            val original = runCatching { audio.getStreamVolume(stream) }.getOrNull()
            if (original != null && original >= 0) owner.originals[stream] = original
        }
        val volumeFixed = runCatching { audio.isVolumeFixed }.getOrDefault(false)
        if (!volumeFixed) {
            owner.originals.forEach { (stream, original) ->
                if (original > 0) {
                    // Record before calling: a platform call may apply then throw.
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
            releaseLocked(owner)
            return@synchronized false
        }
        // Success means recording may start. Silence is best-effort, not a microphone gate.
        failureReason = ""
        true
    }

    private fun focusLost(id: Long) = synchronized(lock) {
        val owner = current?.takeIf { it.id == id && !it.releasing } ?: return@synchronized
        if (owner.lost) return@synchronized
        owner.lost = true
        val posted = runCatching {
            Handler(Looper.getMainLooper()).post {
                synchronized(lock) {
                    if (current === owner && !owner.releasing) {
                        // Stop the recorder before unmuting; always clean up if callback throws.
                        try { runCatching { owner.onLost?.invoke() } }
                        finally { if (current === owner) releaseLocked(owner) }
                    }
                }
            }
        }.getOrDefault(false)
        if (!posted && current === owner) {
            // Even if main-loop posting fails, release the recorder before unmuting.
            try { runCatching { owner.onLost?.invoke() } }
            finally { if (current === owner) releaseLocked(owner) }
        }
    }

    /** Compatibility for existing callers; new recorder cleanup should use its lease id. */
    fun release() = synchronized(lock) { current?.let(::releaseLocked) }

    /** A null/stale owner cannot release someone else's recording. */
    fun release(leaseId: Long?) = synchronized(lock) {
        if (leaseId != null) current?.takeIf { it.id == leaseId }?.let(::releaseLocked)
    }

    private fun releaseLocked(owner: Lease) {
        if (current !== owner || owner.releasing) return
        owner.releasing = true
        val failures = mutableSetOf<Int>()
        val restoreTargets = linkedMapOf<Int, Int>()
        // Snapshot before restoring: restoring a linked stream may change another stream.
        val volumesNow = owner.attempted.associateWith { stream ->
            runCatching { owner.audio.getStreamVolume(stream) }.getOrNull()
        }
        owner.attempted.forEach { stream ->
            val original = owner.originals.getValue(stream)
            // Preserve a nonzero value deliberately changed by the user/another owner.
            if (volumesNow[stream] == null || volumesNow[stream] == 0) {
                val maximum = runCatching { owner.audio.getStreamMaxVolume(stream) }.getOrNull()
                val target = if (maximum != null && maximum >= 0) original.coerceIn(0, maximum) else original
                restoreTargets[stream] = target
                if (runCatching { owner.audio.setStreamVolume(stream, target, 0) }.isFailure) failures.add(stream)
            }
        }
        // Some devices silently ignore writes; record this instead of claiming restore success.
        restoreTargets.forEach { (stream, target) ->
            if (runCatching { owner.audio.getStreamVolume(stream) == target }.getOrDefault(false).not()) {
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
        LifecycleSoundPlayer.onRecordingReleased() // post only; never call player while holding the lease lock
    }
}
