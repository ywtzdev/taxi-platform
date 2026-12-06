package com.chris.mingalarpar.feature.announcement.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.R
import com.taxi.core.feature.announcement.audio.AnnouncementQueuePolicy
import com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator
import com.taxi.core.feature.announcement.model.Announcement
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AnnouncementPlaybackService : Service() {
    companion object {
        private const val ACTION_ENQUEUE = "com.chris.mingalarpar.ANNOUNCEMENT_ENQUEUE"
        private const val ACTION_DELETE = "com.chris.mingalarpar.ANNOUNCEMENT_DELETE"
        private const val ACTION_RECONCILE = "com.chris.mingalarpar.ANNOUNCEMENT_RECONCILE"
        private const val CHANNEL_ID = "mingalar_announcement_playback_v1"
        private const val NOTIFICATION_ID = 91301
        private const val PREFS = "mingalar_announcement_played_v1"
        private const val TAG = "AnnouncementSvc"
        internal val lifecycleGuard =
            com.taxi.core.services.ForegroundServiceLifecycleGuard<AnnouncementPlaybackService>()

        private fun isAlreadyPlayed(context: Context, key: String): Boolean {
            if (key.isBlank()) return false
            val stamp = SessionEventGate.snapshot() ?: return false
            val owner = stamp.userId.ifBlank { stamp.phone }
            return context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("$owner:$key", false)
        }

        fun enqueue(context: Context, announcement: Announcement) {
            val eligible = SessionEventGate.canHearAnnouncements() &&
                announcement.active && announcement.id.isBlank().not() && announcement.audioUrl.isNotBlank() &&
                !isAlreadyPlayed(context, announcement.playbackKey)
            if (lifecycleGuard.beginStart(eligible = eligible, allowWhenAlreadyRunning = true) !=
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StartDecision.LAUNCH_FGS
            ) return
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AnnouncementPlaybackService::class.java).apply {
                action = ACTION_ENQUEUE
                announcement.toIntentMap().forEach { (k, v) -> putExtra(k, v) }
            }
            runCatching { ContextCompat.startForegroundService(appCtx, SessionEventGate.stamp(intent)) }
                .onFailure {
                    lifecycleGuard.onStartLaunchFailed()
                    Log.w(TAG, "Unable to start announcement playback service", it)
                }
        }

        fun stopSafely(context: Context) {
            when (val action = lifecycleGuard.requestStop()) {
                is com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.StopSelf -> {
                    Handler(Looper.getMainLooper()).post {
                        if (lifecycleGuard.shouldExecuteStop(action.service, action.startId)) {
                            runCatching {
                                action.service.pending.clear()
                                action.service.releaseCurrent(false)
                                action.service.stopIfIdle(stopStartId = action.startId)
                            }
                        }
                    }
                }
                // Never call stopService() while startForegroundService() is in flight.
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.DeferUntilPromoted,
                com.taxi.core.services.ForegroundServiceLifecycleGuard.StopAction.NoOp -> Unit
            }
        }

        fun delete(context: Context, announcementId: String) {
            if (announcementId.isBlank()) return
            val running = lifecycleGuard.currentService() ?: return
            Handler(Looper.getMainLooper()).post {
                running.deleteInternal(announcementId)
                running.stopIfIdle()
            }
        }

        fun reconcile(context: Context, activeIds: Set<String>) {
            val running = lifecycleGuard.currentService() ?: return
            Handler(Looper.getMainLooper()).post {
                running.reconcileInternal(activeIds)
                running.stopIfIdle()
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val pending = mutableListOf<Announcement>()
    private var current: Announcement? = null
    private var player: MediaPlayer? = null
    private var progressJob: Job? = null
    private var preparationJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var coordinatorOwnsAudio = false
    private var ownerEpoch = ""
    private var ownerId = ""
    private var preparedPlayer = false
    private var resumeAfterRecording = false
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        // Fulfill startForegroundService() immediately in onCreate() so rapid stop/reclaim
        // transitions on Android 8–16 never throw ForegroundServiceDidNotStartInTimeException.
        val promoted = startAsForegroundSafely()
        lifecycleGuard.onServiceCreated(this, promotedInOnCreate = promoted)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // Android may reuse this instance after an idle stop; onCreate is not called again.
        // Always promote FIRST on every startForegroundService delivery before any early return.
        val decision = lifecycleGuard.onStartCommandPromoteFirst(
            service = this,
            startId = startId,
            promote = { startAsForegroundSafely() },
            isStillEligible = { SessionEventGate.canHearAnnouncements() && SessionEventGate.owns(intent) }
        )
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.STOP_SELF) {
            pending.clear()
            releaseCurrent(false)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (decision == com.taxi.core.services.ForegroundServiceLifecycleGuard.CommandDecision.WAIT_FOR_NEXT_START) {
            return START_NOT_STICKY
        }
        val stamp = SessionEventGate.snapshot() ?: run {
            pending.clear()
            releaseCurrent(false)
            stopIfIdle()
            return START_NOT_STICKY
        }
        if (ownerEpoch.isNotBlank() && ownerEpoch != stamp.epoch) { releaseCurrent(false); pending.clear() }
        ownerEpoch = stamp.epoch; ownerId = stamp.userId.ifBlank { stamp.phone }
        when (intent?.action) {
            ACTION_ENQUEUE -> enqueueInternal(intentAnnouncement(intent))
            ACTION_DELETE -> deleteInternal(intent.getStringExtra("announcementId").orEmpty())
            ACTION_RECONCILE -> reconcileInternal(intent.getStringArrayListExtra("activeIds")?.toSet().orEmpty())
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun stopIfIdle(stopStartId: Int? = null) {
        if (current == null && pending.isEmpty()) {
            GlobalAudioCoordinator.clearAnnouncementState()
            if (coordinatorOwnsAudio) {
                coordinatorOwnsAudio = false
                GlobalAudioCoordinator.finishAllAnnouncements()
            }
            abandonFocus()
            stopWhenIdle(stopStartId)
        }
    }

    private fun enqueueInternal(item: Announcement) {
        if (!item.active || item.id.isBlank() || item.audioUrl.isBlank() || isPlayed(item.playbackKey)) {
            if (current == null && pending.isEmpty()) playNext()
            return
        }
        if (current?.playbackKey == item.playbackKey || pending.any { it.playbackKey == item.playbackKey }) return
        pending += item
        val ordered = AnnouncementQueuePolicy.ordered(pending)
        pending.clear(); pending.addAll(ordered)
        if (current == null) playNext()
    }

    private fun deleteInternal(id: String) {
        if (id.isBlank()) return
        pending.removeAll { it.id == id }
        if (current?.id == id) {
            releaseCurrent(markPlayed = false)
            playNext()
        } else if (current == null) playNext()
    }

    private fun reconcileInternal(activeIds: Set<String>) {
        pending.removeAll { it.id !in activeIds }
        val now = current
        if (now != null && now.id !in activeIds) {
            releaseCurrent(markPlayed = false)
            playNext()
        } else if (current == null) playNext()
    }

    private fun playNext() {
        if (current != null) return
        while (pending.isNotEmpty()) {
            val next = pending.removeAt(0)
            if (isPlayed(next.playbackKey)) continue
            current = next
            if (!coordinatorOwnsAudio) {
                GlobalAudioCoordinator.beginAnnouncement()
                coordinatorOwnsAudio = true
            }
            GlobalAudioCoordinator.updateAnnouncement(next, 0L)
            preparePlayer(next)
            return
        }
        GlobalAudioCoordinator.clearAnnouncementState()
        if (coordinatorOwnsAudio) {
            coordinatorOwnsAudio = false
            GlobalAudioCoordinator.finishAllAnnouncements()
        }
        abandonFocus()
        stopWhenIdle()
    }

    private fun stopWhenIdle(stopStartId: Int? = null) {
        // A newer queued start owns the service. Keep foreground until it is delivered.
        if (lifecycleGuard.hasPendingStart()) return
        val targetStartId = stopStartId ?: latestStartId.takeIf { it > 0 } ?: lifecycleGuard.latestStartId()
        if (targetStartId > 0) {
            lifecycleGuard.markStopping(this)
            if (stopSelfResult(targetStartId)) {
                runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            } else {
                lifecycleGuard.cancelStoppingIfActive(this, targetStartId)
            }
        } else {
            lifecycleGuard.markStopping(this)
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    private fun preparePlayer(item: Announcement) {
        val mp = MediaPlayer()
        player = mp
        preparedPlayer = false
        GlobalAudioCoordinator.setAnnouncementPlayer(mp)
        com.chris.mingalarpar.utils.OrderAutoAudioPolicy.bindRecordedPlayer(this, mp, coordinateAnnouncement = false)
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        mp.setOnPreparedListener {
            runCatching {
                com.chris.mingalarpar.utils.OrderAutoAudioPolicy.applyRecordedPlayer(this, it)
                preparedPlayer = true
                if (!com.chris.mingalarpar.utils.OrderRecordingAudioFocus.isActive() && requestFocus()) it.start()
                else resumeAfterRecording = true
            }.onFailure { releaseCurrent(false); playNext() }
            startProgress(item, it)
        }
        mp.setOnCompletionListener {
            releaseCurrent(markPlayed = true)
            playNext()
        }
        mp.setOnErrorListener { _, _, _ ->
            releaseCurrent(markPlayed = false)
            playNext()
            true
        }
        preparationJob = scope.launch(Dispatchers.IO) {
            var file: java.io.File? = null
            try {
                file = com.chris.mingalarpar.core.backend.BackendMedia.download(this@AnnouncementPlaybackService, item.audioUrl)
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(ownerEpoch)) {
                        pending.clear()
                        releaseCurrent(false)
                        stopIfIdle()
                        return@withContext
                    }
                    if (player !== mp) return@withContext
                    java.io.FileInputStream(file).use { mp.setDataSource(it.fd) }
                    mp.prepareAsync()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    if (player === mp) { releaseCurrent(false); playNext() }
                }
            } finally { file?.delete() }
        }
    }

    private fun startProgress(item: Announcement, mp: MediaPlayer) {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (current?.playbackKey == item.playbackKey) {
                if (!com.chris.mingalarpar.utils.SessionEventGate.isCurrent(ownerEpoch)) {
                    pending.clear()
                    releaseCurrent(false)
                    stopIfIdle()
                    return@launch
                }
                if (com.chris.mingalarpar.utils.OrderRecordingAudioFocus.isActive()) {
                    if (runCatching { mp.isPlaying }.getOrDefault(false)) {
                        if (runCatching { mp.pause() }.isSuccess) {
                            resumeAfterRecording = true
                        }
                    }
                    abandonFocus()
                } else if (preparedPlayer && (resumeAfterRecording || GlobalAudioCoordinator.takeRecordingPause()) && requestFocus()) {
                    runCatching { mp.start() }; resumeAfterRecording = false
                }
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                GlobalAudioCoordinator.updateAnnouncement(item, pos)
                delay(250L)
            }
        }
    }

    private fun releaseCurrent(markPlayed: Boolean) {
        preparationJob?.cancel(); preparationJob = null
        progressJob?.cancel(); progressJob = null
        val item = current
        current = null
        val mp = player
        player = null
        preparedPlayer = false; resumeAfterRecording = false
        GlobalAudioCoordinator.setAnnouncementPlayer(null)
        runCatching { mp?.setOnPreparedListener(null) }
        runCatching { mp?.setOnCompletionListener(null) }
        runCatching { mp?.setOnErrorListener(null) }
        runCatching { if (mp?.isPlaying == true) mp.stop() }
        mp?.let(com.chris.mingalarpar.utils.OrderAutoAudioPolicy::unbindRecordedPlayer)
        runCatching { mp?.release() }
        if (markPlayed && item != null) markPlayed(item.playbackKey)
    }

    private fun intentAnnouncement(intent: Intent): Announcement = Announcement.fromStringMap(
        listOf(
            "announcementId","audioFileId","audioUrl","audioDurationMs","audioMimeType","audioSha256","text",
            "createdById","createdByName","createdByRole","createdAt","broadcastRevision","broadcastSequence",
            "lastBroadcastAt","repeatCount","status","deletedAt"
        ).associateWith { intent.getStringExtra(it).orEmpty() }
    )

    private fun isPlayed(key: String): Boolean =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("$ownerId:$key", false)

    private fun markPlayed(key: String) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("$ownerId:$key", true).apply()
    }

    internal fun startAsForegroundSafely(): Boolean =
        com.taxi.core.services.ForegroundStartContract.promoteOrSatisfy(
            service = this,
            notificationId = NOTIFICATION_ID,
            channelId = CHANNEL_ID,
            smallIconRes = R.mipmap.ic_launcher,
            channelName = "အသိပေးချက်",
            buildNotification = {
                ensureChannel()
                NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("အသိပေးချက် ကြေညာခြင်း")
                    .setSilent(true)
                    .setOngoing(true)
                    .build()
            },
            promotePrimary = { notification ->
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
            },
            onFailureLog = { message, error ->
                if (error != null) Log.e(TAG, message, error)
            }
        )

    // shortService fallback only lives until stopSelf(); stop at once if the system times it out.
    override fun onTimeout(startId: Int) {
        lifecycleGuard.markStopping(this)
        stopSelf(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        lifecycleGuard.markStopping(this)
        stopSelf(startId)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "အသိပေးချက်", NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null); enableVibration(false)
                }
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun requestFocus(): Boolean {
        if (com.chris.mingalarpar.utils.OrderRecordingAudioFocus.isActive()) return false
        val audio = getSystemService(AudioManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build()
            focusRequest = request
            return audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else return audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        val audio = getSystemService(AudioManager::class.java) ?: run {
            focusRequest = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focusRequest?.let(audio::abandonAudioFocusRequest)
        else audio.abandonAudioFocus(null)
        focusRequest = null
    }

    override fun onDestroy() {
        lifecycleGuard.onServiceDestroyed(this)
        releaseCurrent(markPlayed = false)
        pending.clear()
        GlobalAudioCoordinator.clearAnnouncementState()
        if (coordinatorOwnsAudio) GlobalAudioCoordinator.finishAllAnnouncements()
        coordinatorOwnsAudio = false
        abandonFocus()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}
