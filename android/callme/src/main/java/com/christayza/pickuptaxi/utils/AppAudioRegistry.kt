package com.christayza.pickuptaxi.utils

import android.content.Context
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import java.util.Collections

/**
 * Tracks only short app-owned notification players. Long-lived order audio remains
 * owned by IncomingOrderOverlayService and is dismissed separately on explicit
 * logout/task removal.
 */
object AppAudioRegistry {
    @Volatile
    private var appContext: Context? = null

    private val players = Collections.newSetFromMap(java.util.IdentityHashMap<MediaPlayer, Boolean>())

    @Volatile
    private var ringtone: Ringtone? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun playRaw(context: Context, resId: Int) {
        if (!SessionEventGate.isActive() || OrderAutoAudioPolicy.isSilent(context)) return
        init(context)
        if (resId == 0 || !startRaw(context.applicationContext, resId)) {
            playDefaultRingtone(context.applicationContext)
        }
    }

    // Lifecycle/reminder contracts that own a bundled raw asset must never fall
    // through to the device/default notification ringtone if playback cannot start.
    fun playRawOnly(context: Context, resId: Int): Boolean {
        if (!SessionEventGate.isActive() || OrderAutoAudioPolicy.isSilent(context)) return false
        init(context)
        if (resId == 0) return false
        return startRaw(context.applicationContext, resId)
    }

    fun playNotification(context: Context) {
        if (!SessionEventGate.isActive() || OrderAutoAudioPolicy.isSilent(context)) return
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
        OrderAutoAudioPolicy.bindRecordedPlayer(context, player)
        player.setOnCompletionListener { releasePlayer(it) }
        player.setOnErrorListener { mp, _, _ ->
            releasePlayer(mp)
            true
        }
        OrderAutoAudioPolicy.startIfCurrent(context, player)
        true
    }.getOrDefault(false)

    private fun playDefaultRingtone(context: Context) {
        if (com.christayza.pickuptaxi.feature.announcement.audio.GlobalAudioCoordinator.deferIfAnnouncementActive { playDefaultRingtone(context) }) return
        if (!SessionEventGate.isActive() || OrderAutoAudioPolicy.isSilent(context)) return
        runCatching {
            stopRingtone()
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val epoch = SessionEventGate.snapshot()?.epoch
            SessionEventGate.runIfCurrent(epoch) {
                if (!OrderAutoAudioPolicy.isSilent(context)) {
                    ringtone = RingtoneManager.getRingtone(context, uri)?.also { it.play() }
                }
            }
        }
    }

    private fun releasePlayer(player: MediaPlayer) {
        OrderAutoAudioPolicy.unbindRecordedPlayer(player)
        synchronized(players) { players.remove(player) }
        runCatching { if (player.isPlaying) player.stop() }
        runCatching { player.release() }
    }

    fun stopRingtoneForSilent() = stopRingtone()

    private fun stopRingtone() {
        val current = ringtone
        ringtone = null
        runCatching { current?.stop() }
    }

    fun stopShortAudio() {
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

    fun stopAllAppAudio() {
        OrderAutoAudioPolicy.stopAll()
        IncomingOrderIntroPlayer.cancelAll()
        ScheduledReminderAudio.stopAll()
        stopAlarmSound()
        stopShortAudio()
        appContext?.let { context ->
            runCatching {
                com.christayza.pickuptaxi.services.IncomingOrderOverlayService.dismissAll(context)
            }
        }
    }
}
