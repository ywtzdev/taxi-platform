package com.chris.mingalarpar.feature.announcement.audio

import android.media.MediaPlayer
import com.taxi.core.feature.announcement.model.Announcement
import com.chris.mingalarpar.utils.AppAudioRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.WeakHashMap

object GlobalAudioCoordinator {
    data class PlaybackState(val announcement: Announcement, val progressMs: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val registered = WeakHashMap<MediaPlayer, Long>()
    private val held = LinkedHashMap<MediaPlayer, Long>()
    private data class DeferredAction(val action: () -> Unit, val fallbackMs: Long = 5_000L)
    private val deferred = ArrayDeque<DeferredAction>()
    private var announcementPlayer: MediaPlayer? = null
    private var recordingPause = false
    @Synchronized fun setAnnouncementPlayer(player: MediaPlayer?) { announcementPlayer = player; recordingPause = false }
    @Synchronized fun pauseAnnouncementForRecording() {
        announcementPlayer?.let { if (runCatching { it.isPlaying }.getOrDefault(false)) { runCatching { it.pause() }; recordingPause = true } }
    }
    @Synchronized fun takeRecordingPause(): Boolean { val paused = recordingPause; recordingPause = false; return paused }
    private var serial = 0L
    private var resumedPlayer: MediaPlayer? = null
    private var resumeToken = 0L

    @Volatile private var announcementActive = false
    private val _playback = MutableStateFlow<PlaybackState?>(null)
    val playback = _playback.asStateFlow()

    @Synchronized fun isAnnouncementActive(): Boolean = announcementActive
    @Synchronized fun isHeldByAnnouncement(player: MediaPlayer): Boolean = held.containsKey(player)

    @Synchronized fun registerPlayer(player: MediaPlayer) {
        if (!registered.containsKey(player)) registered[player] = ++serial
        if (announcementActive && runCatching { player.isPlaying }.getOrDefault(false)) {
            runCatching { player.pause() }
            held.putIfAbsent(player, registered[player] ?: ++serial)
        }
    }

    @Synchronized fun unregisterPlayer(player: MediaPlayer) {
        registered.remove(player)
        held.remove(player)
        if (resumedPlayer === player) {
            resumedPlayer = null
            resumeToken++
            if (!announcementActive) scheduleResumeNextLocked()
        }
    }

    fun startOrHold(player: MediaPlayer, start: () -> Unit): Boolean {
        synchronized(this) {
            if (!registered.containsKey(player)) registered[player] = ++serial
            if (announcementActive) {
                held.putIfAbsent(player, registered[player] ?: ++serial)
                return true
            }
        }
        return runCatching { start(); true }.getOrDefault(false)
    }

    fun deferIfAnnouncementActive(action: () -> Unit): Boolean = synchronized(this) {
        if (!announcementActive) return false
        deferred.add(DeferredAction(action))
        true
    }

    @Synchronized fun beginAnnouncement() {
        if (announcementActive) return
        announcementActive = true
        // Short notification/ringtone audio has no meaningful resume position; stop it now.
        // New short sounds are queued at their current call sites and replay after Announcement.
        AppAudioRegistry.stopShortAudio()
        resumeToken++
        resumedPlayer = null
        registered.entries.sortedBy { it.value }.forEach { (player, seq) ->
            if (runCatching { player.isPlaying }.getOrDefault(false)) {
                runCatching { player.pause() }
                held.putIfAbsent(player, seq)
            }
        }
    }

    @Synchronized fun finishAllAnnouncements() {
        if (!announcementActive) return
        announcementActive = false
        _playback.value = null
        scheduleResumeNextLocked()
        com.chris.mingalarpar.utils.LifecycleSoundPlayer.onRecordingReleased()
    }

    fun updateAnnouncement(announcement: Announcement, progressMs: Long) {
        _playback.value = PlaybackState(announcement, progressMs.coerceAtLeast(0L))
    }

    fun clearAnnouncementState() { _playback.value = null }

    @Synchronized fun reset() {
        announcementActive = false
        _playback.value = null
        registered.clear()
        announcementPlayer = null; recordingPause = false
        held.clear()
        deferred.clear()
        resumedPlayer = null
        resumeToken++
    }

    @Synchronized private fun scheduleResumeNextLocked() {
        if (announcementActive || resumedPlayer != null) return
        val next = held.entries.minByOrNull { it.value }
        if (next != null) {
            held.remove(next.key)
            resumedPlayer = next.key
            val token = ++resumeToken
            scope.launch {
                while (com.chris.mingalarpar.utils.OrderRecordingAudioFocus.isActive()) delay(100L)
                if (token != synchronized(this@GlobalAudioCoordinator) { resumeToken } || announcementActive) return@launch
                val started = runCatching { next.key.start(); true }.getOrDefault(false)
                if (!started) {
                    synchronized(this@GlobalAudioCoordinator) {
                        if (resumedPlayer === next.key) resumedPlayer = null
                        if (!announcementActive) scheduleResumeNextLocked()
                    }
                    return@launch
                }
                // Completion normally calls OrderAutoAudioPolicy.unbindRecordedPlayer().
                // This monitor is a fail-safe for players whose owner releases without unbind.
                var seenPlaying = false
                repeat(7_200) { // 2 hours at 1-second checks; no app audio-duration cap.
                    delay(1_000L)
                    if (token != synchronized(this@GlobalAudioCoordinator) { resumeToken }) return@launch
                    val playing = runCatching { next.key.isPlaying }.getOrDefault(false)
                    if (playing) seenPlaying = true
                    if (seenPlaying && !playing) {
                        synchronized(this@GlobalAudioCoordinator) {
                            if (resumedPlayer === next.key) resumedPlayer = null
                            if (!announcementActive) scheduleResumeNextLocked()
                        }
                        return@launch
                    }
                }
            }
            return
        }
        val item = deferred.removeFirstOrNull() ?: return
        val beforeSerial = serial
        scope.launch {
            runCatching { item.action() }
            delay(100L)
            val boundPlayer = synchronized(this@GlobalAudioCoordinator) {
                registered.entries
                    .filter { entry -> entry.value > beforeSerial && runCatching { entry.key.isPlaying }.getOrDefault(false) }
                    .minByOrNull { it.value }?.key
            }
            if (boundPlayer != null) {
                synchronized(this@GlobalAudioCoordinator) {
                    if (!announcementActive && resumedPlayer == null) {
                        resumedPlayer = boundPlayer
                        val seq = registered[boundPlayer] ?: ++serial
                        held.remove(boundPlayer)
                        resumeToken++
                    }
                }
                var played = true
                while (played) {
                    delay(250L)
                    played = runCatching { boundPlayer.isPlaying }.getOrDefault(false)
                }
                synchronized(this@GlobalAudioCoordinator) {
                    if (resumedPlayer === boundPlayer) resumedPlayer = null
                    if (!announcementActive) scheduleResumeNextLocked()
                }
            } else {
                delay(item.fallbackMs)
                synchronized(this@GlobalAudioCoordinator) {
                    if (!announcementActive && resumedPlayer == null) scheduleResumeNextLocked()
                }
            }
        }
    }
}
