package com.chris.mingalarpar.utils

import android.content.Context
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import java.util.Collections
import java.util.WeakHashMap

/**
 * Tracks only short app-owned notification players. Long-lived order audio remains
 * owned by IncomingOrderOverlayService and is dismissed separately on explicit
 * logout/task removal.
 */
object AppAudioRegistry {
    @Volatile
    private var appContext: Context? = null

    private val players = Collections.newSetFromMap(WeakHashMap<MediaPlayer, Boolean>())

    @Volatile
    private var ringtone: Ringtone? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun playRaw(context: Context, resId: Int) {
        val epoch = SessionEventGate.generation()
        if (com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            if (SessionEventGate.generation() == epoch) playRaw(context, resId)
        }) return
        if (OrderRecordingAudioFocus.isActive()) return
        init(context)
        if (resId == 0 || !startRaw(context.applicationContext, resId)) {
            playDefaultRingtone(context.applicationContext)
        }
    }

    /** Customer lifecycle assets never fall back to a selected/default device tone. */
    fun playRawOnly(context: Context, resId: Int, expectedEpoch: String): Boolean {
        val app = context.applicationContext
        if (com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.isAnnouncementActive() ||
            resId == 0 || !SessionEventGate.isCurrent(expectedEpoch) ||
            OrderRecordingAudioFocus.isActive() || OrderAutoAudioPolicy.isSilent(app)) return false
        init(app)
        var candidate: MediaPlayer? = null
        val played = runCatching {
            val player = MediaPlayer.create(app, resId) ?: return@runCatching false
            candidate = player
            synchronized(players) { players.add(player) }
            OrderAutoAudioPolicy.bindRecordedPlayer(app, player)
            player.setOnCompletionListener { releasePlayer(it) }
            player.setOnErrorListener { failed, _, _ -> releasePlayer(failed); true }
            if (!SessionEventGate.isCurrent(expectedEpoch) || OrderRecordingAudioFocus.isActive() ||
                OrderAutoAudioPolicy.isSilent(app)) return@runCatching false
            player.start()
            true
        }.getOrDefault(false)
        if (!played) candidate?.let(::releasePlayer)
        return played
    }

    fun playNotification(context: Context) {
        val epoch = SessionEventGate.generation()
        if (com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive {
            if (SessionEventGate.generation() == epoch) playNotification(context)
        }) return
        if (OrderRecordingAudioFocus.isActive()) return
        init(context)
        val app = context.applicationContext
        val customRes = sequenceOf("noti_sound", "notification_sound")
            .map { name -> app.resources.getIdentifier(name, "raw", app.packageName) }
            .firstOrNull { it != 0 }
            ?: 0

        if (customRes == 0 || !startRaw(app, customRes)) {
            playDefaultRingtone(app)
        }
    }

    private fun startRaw(context: Context, resId: Int): Boolean = runCatching {
        val player = MediaPlayer.create(context, resId) ?: return@runCatching false
        synchronized(players) { players.add(player) }
        player.setOnCompletionListener { releasePlayer(it) }
        player.setOnErrorListener { mp, _, _ ->
            releasePlayer(mp)
            true
        }
        player.start()
        true
    }.getOrDefault(false)

    private fun playDefaultRingtone(context: Context) {
        runCatching {
            stopRingtone()
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringtone = RingtoneManager.getRingtone(context, uri)?.also { it.play() }
        }
    }

    private fun releasePlayer(player: MediaPlayer) {
        OrderAutoAudioPolicy.unbindRecordedPlayer(player)
        synchronized(players) { players.remove(player) }
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.release() }
    }

    private fun stopRingtone() {
        val current = ringtone
        ringtone = null
        runCatching { current?.stop() }
    }

    fun stopShortAudio() {
        LifecycleSoundPlayer.onRecordingStarted() // retains the interrupted lifecycle event
        val snapshot = synchronized(players) {
            players.toList().also { players.clear() }
        }
        snapshot.forEach { player ->
            OrderAutoAudioPolicy.unbindRecordedPlayer(player)
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
        stopRingtone()
    }

    /** MINGALARPAR_AUDIO_RECORDING_RESUME_V110: transient, never marks owner logged out. */
    fun stopForRecording(context: Context) {
        com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.pauseAnnouncementForRecording()
        init(context)
        stopShortAudio() // Keeps interrupted lifecycle event pending without persistent pause.
        runCatching {
            com.chris.mingalarpar.services.IncomingOrderOverlayService.dismissAll(context.applicationContext)
        }
    }

    fun stopAllAppAudio() {
        LifecycleSoundPlayer.stopForTaskOrLogout()
        stopShortAudio()
        appContext?.let { context ->
            runCatching {
                com.chris.mingalarpar.services.IncomingOrderOverlayService.dismissAll(context)
            }
        }
    }
}
