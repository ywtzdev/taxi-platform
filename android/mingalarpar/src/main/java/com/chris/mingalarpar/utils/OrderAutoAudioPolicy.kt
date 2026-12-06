package com.chris.mingalarpar.utils

import android.content.Context
import android.media.MediaPlayer
import java.util.WeakHashMap

object OrderAutoAudioPolicy {
    private const val PREFS = "mingalarpar_order_auto_audio_policy_v1"
    private const val KEY_SILENT = "recorded_order_auto_audio_silent"

    private val recordedAutoPlayers = WeakHashMap<MediaPlayer, Unit>()

    fun isSilent(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SILENT, false)

    @Synchronized
    fun setSilent(context: Context, silent: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SILENT, silent)
            .apply()

        recordedAutoPlayers.keys.toList().forEach { player ->
            applyVolume(player, silent)
        }
    }

    fun bindRecordedPlayer(context: Context, player: MediaPlayer, coordinateAnnouncement: Boolean = true) {
        synchronized(this) { recordedAutoPlayers[player] = Unit; applyVolume(player, isSilent(context)) }
        if (coordinateAnnouncement) com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.registerPlayer(player)
    }

    fun unbindRecordedPlayer(player: MediaPlayer) {
        synchronized(this) { recordedAutoPlayers.remove(player) }
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.unregisterPlayer(player)
    }

    fun startRecordedPlayer(context: Context, player: MediaPlayer): Boolean {
        if (OrderRecordingAudioFocus.isActive()) return false
        applyRecordedPlayer(context, player)
        return com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.startOrHold(player) { player.start() }
    }

    fun applyRecordedPlayer(context: Context, player: MediaPlayer) {
        applyVolume(player, isSilent(context))
    }

    private fun applyVolume(player: MediaPlayer, silent: Boolean) {
        val volume = if (silent) 0f else 1f
        runCatching { player.setVolume(volume, volume) }
    }
}
