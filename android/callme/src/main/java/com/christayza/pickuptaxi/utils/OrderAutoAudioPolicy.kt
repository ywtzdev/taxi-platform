package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator

/** CALLME_ALL_AUDIO_SILENT_SESSION_V1. Muting keeps Audio + 3 second timing unchanged. */
object OrderAutoAudioPolicy {
    private const val PREFS = "callmetaxi_order_auto_audio_policy_v1"
    private const val KEY_SILENT = "recorded_order_auto_audio_silent"
    private val players = java.util.IdentityHashMap<MediaPlayer, String>()
    private val _silent = MutableStateFlow(false)
    val silent = _silent.asStateFlow()
    fun init(context: Context) { _silent.value = preferredSilent(context) }
    fun isSilent(context: Context): Boolean =
        CallMeRecordingAudioFocus.isActive() || preferredSilent(context)
    private fun preferredSilent(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SILENT, false)
    fun setSilent(context: Context, silent: Boolean) = synchronized(SessionEventGate) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SILENT, silent).commit()
        _silent.value = silent
        val snapshot = synchronized(players) { players.toMap() }
        snapshot.forEach { (player, generation) ->
            volume(player, silent || CallMeRecordingAudioFocus.isActive() || !SessionEventGate.isCurrent(generation))
        }
        if (silent) AppAudioRegistry.stopRingtoneForSilent()
    }
    /** Temporary recording silence never changes the user's saved silent setting or playback clocks. */
    fun refreshRecordingSilence(context: Context) = synchronized(SessionEventGate) {
        val snapshot = synchronized(players) { players.toMap() }
        snapshot.forEach { (player, generation) ->
            volume(player, isSilent(context) || !SessionEventGate.isCurrent(generation))
        }
    }
    fun bindRecordedPlayer(context: Context, player: MediaPlayer, coordinateAnnouncement: Boolean = true) = synchronized(SessionEventGate) {
        val generation = SessionEventGate.snapshot()?.epoch.orEmpty()
        synchronized(players) { players[player] = generation }
        if (coordinateAnnouncement) GlobalAudioCoordinator.registerPlayer(player)
        volume(player, isSilent(context) || !SessionEventGate.isCurrent(generation))
    }
    fun unbindRecordedPlayer(player: MediaPlayer) {
        synchronized(players) { players.remove(player) }
        GlobalAudioCoordinator.unregisterPlayer(player)
    }
    fun applyRecordedPlayer(context: Context, player: MediaPlayer) = synchronized(SessionEventGate) {
        val generation = synchronized(players) { players[player] }
        volume(player, isSilent(context) || !SessionEventGate.isCurrent(generation))
    }
    fun startIfCurrent(context: Context, player: MediaPlayer): Boolean {
        val generation = synchronized(players) { players[player] }
        return SessionEventGate.runIfCurrent(generation) {
            volume(player, isSilent(context))
            if (!GlobalAudioCoordinator.startOrHold(player) {
                    volume(player, isSilent(context) || !SessionEventGate.isCurrent(generation))
                    player.start()
                }) {
                throw IllegalStateException("Automatic audio start failed")
            }
        }
    }
    fun stopAll() {
        val snapshot = synchronized(players) { players.keys.toList().also { players.clear() } }
        snapshot.forEach { player ->
            GlobalAudioCoordinator.unregisterPlayer(player)
            volume(player, true)
            runCatching { player.setOnPreparedListener(null) }
            runCatching { player.setOnCompletionListener(null) }
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
    }
    private fun volume(player: MediaPlayer, silent: Boolean) {
        val value = if (silent) 0f else 1f
        runCatching { player.setVolume(value, value) }
    }
}
