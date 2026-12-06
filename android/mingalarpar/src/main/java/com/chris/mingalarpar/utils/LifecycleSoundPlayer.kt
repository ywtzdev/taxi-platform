package com.chris.mingalarpar.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Durable account-scoped lifecycle sounds. No database, fare or trip-state writes. */
object LifecycleSoundPlayer {
    private const val TAG = "MPLifecycleSound"
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var app: Context? = null
    private var outbox: LifecycleSoundOutbox? = null
    private var failedStorage = false
    private var player: MediaPlayer? = null // main looper only
    private var audio: AudioManager? = null
    private var focusRequest: Any? = null
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var active: LifecycleSoundOutbox.Event? = null
    private var playbackToken = 0L
    private val walletScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private var walletVerificationJob: Job? = null
    private var walletVerificationSerial = 0L
    private var walletVerifiedEventId = ""
    private var walletVerifiedUntil = 0L
    private var paused = false
    private val drainTask = Runnable { drain() }
    private val watchdog = Runnable { finish(playbackToken, completed = false) }

    private fun walletWarning(type: String): Boolean = LifecycleSoundOutbox.isLowWallet(type) ||
        LifecycleSoundOutbox.soundName(type) in setOf("low", "balance2000")
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun phone(context: Context): String {
        val p = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
        return sequenceOf("LOGGED_IN_PHONE", "USER_PHONE", "phone")
            .map { p.getString(it, "").orEmpty().trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
    }
    private fun owner(context: Context): String? {
        val stamp = SessionEventGate.snapshot() ?: return null
        val currentPhone = phone(context)
        return currentPhone.takeIf {
            it.isNotBlank() && it == stamp.phone && SessionEventGate.isCurrent(stamp.epoch)
        }?.let(::digest)
    }
    private fun prefs(context: Context) = context.getSharedPreferences("MingalarparLifecycleOutboxV1", Context.MODE_PRIVATE)

    // Must be called under lock. A corrupt outbox is NOT silently discarded or overwritten.
    private fun load(context: Context): LifecycleSoundOutbox? {
        app = context.applicationContext
        if (outbox != null || failedStorage) return outbox
        try {
            val raw = prefs(context).getString("state", null)
            if (raw == null) { outbox = LifecycleSoundOutbox(); return outbox }
            require(raw.length <= 2_097_152) { "OUTBOX_TOO_LARGE" }
            val state = JSONObject(raw)
            require(state.getInt("version") == 1) { "OUTBOX_VERSION" }
            val events = state.getJSONArray("pending")
            val receipts = state.getJSONArray("receipts")
            val pending = (0 until events.length()).map { i ->
                val e = events.getJSONObject(i)
                LifecycleSoundOutbox.Event(e.getString("id"), e.getString("type"), e.getString("owner"),
                    e.getLong("createdAt"), e.getInt("attempts"), e.getLong("retryAt"))
            }
            val done = (0 until receipts.length()).map { i ->
                val r = receipts.getJSONObject(i)
                LifecycleSoundOutbox.Receipt(r.getString("id"), r.getString("owner"), r.getLong("at"))
            }
            // Coalesce the old repeated low-wallet queue on upgrade; preserve every trip/chat sound.
            val lowOwners = mutableSetOf<String>()
            val coalesced = pending.filter { !walletWarning(it.type) || lowOwners.add(it.owner) }
            outbox = LifecycleSoundOutbox.restore(coalesced, done, System.currentTimeMillis())
            if (coalesced.size != pending.size) outbox?.let { persist(context, it) }
        } catch (_: Exception) {
            failedStorage = true
            Log.e(TAG, "OUTBOX_UNREADABLE_PRESERVED; notification remains visible; no false audio acknowledgement")
        }
        return outbox
    }
    private fun persist(context: Context, q: LifecycleSoundOutbox): Boolean {
        return try {
            val p = JSONArray(); val r = JSONArray()
            q.pending.forEach { p.put(JSONObject().put("id", it.id).put("type", it.type).put("owner", it.owner)
                .put("createdAt", it.createdAt).put("attempts", it.attempts).put("retryAt", it.retryAt)) }
            q.receipts.forEach { r.put(JSONObject().put("id", it.id).put("owner", it.owner).put("at", it.at)) }
            prefs(context).edit().putString("state", JSONObject().put("version", 1)
                .put("pending", p).put("receipts", r).toString()).apply()
            true
        } catch (_: Exception) { failedStorage = true; false }
    }

    /** Returns true for a handled lifecycle event, including a retained event awaiting its audio asset. */
    fun enqueue(context: Context, type: String, eventId: String, channelId: String, text: String): Boolean {
        if (LifecycleSoundOutbox.soundName(type) == null) return false
        val contextApp = context.applicationContext
        val mandatoryWallet = walletWarning(type)
        val account = owner(contextApp) ?: return !mandatoryWallet
        // Server chat document ID is shared by FCM and realtime. Legacy fallback is deterministic.
        val canonicalType = type.trim().lowercase(java.util.Locale.ROOT)
        val identityType = TripLifecycleAudioPolicy.baseType(canonicalType)
        val key = digest(if (eventId.isNotBlank()) "message:$eventId:$identityType" else "legacy:$channelId:$identityType:$text")
        synchronized(lock) {
            val q = load(contextApp) ?: return !mandatoryWallet
            if (mandatoryWallet && q.pending.any { it.owner == account && walletWarning(it.type) }) {
                handler.post { if (!paused) drain() }
                return true
            }
            when (q.offer(LifecycleSoundOutbox.Event(key, canonicalType, account, System.currentTimeMillis()), System.currentTimeMillis())) {
                LifecycleSoundOutbox.Offer.ADDED -> if (!persist(contextApp, q)) return !mandatoryWallet
                LifecycleSoundOutbox.Offer.FULL -> { Log.e(TAG, "OUTBOX_FULL_NOT_EVICTED; event notification remains visible"); return !mandatoryWallet }
                LifecycleSoundOutbox.Offer.INVALID -> { Log.e(TAG, "OUTBOX_EVENT_INVALID"); return !mandatoryWallet }
                LifecycleSoundOutbox.Offer.DUPLICATE -> Unit
            }
        }
        handler.post { if (prefs(contextApp).getString("blockedOwner", "") != account) { paused = false; drain() } }
        return true
    }

    /** Resume only the currently signed-in account. Other accounts' events never play. */
    fun onSession(context: Context, expectedPhone: String) {
        val expected = SessionEventGate.snapshot()?.takeIf { it.phone == expectedPhone.trim() } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Retire the old immutable channel which could play low.wav independently of account validation.
            context.getSystemService(android.app.NotificationManager::class.java)
                ?.deleteNotificationChannel("support_wallet_low_v19")
        }
        synchronized(lock) { load(context.applicationContext) }
        handler.post {
            if (!SessionEventGate.isCurrent(expected.epoch) ||
                phone(context).isBlank() || phone(context) != expectedPhone.trim()) return@post
            if (active?.owner != owner(context)) stopPlayback()
            prefs(context).edit().putString("blockedOwner", "").apply()
            paused = false; drain()
        }
    }
    fun onSessionStopped() { onMain {
        walletVerificationSerial++
        walletVerificationJob?.cancel(); walletVerificationJob = null
        walletVerifiedEventId = ""; walletVerifiedUntil = 0L
        paused = true; handler.removeCallbacks(drainTask); stopPlayback()
        app?.let { context ->
            val blocked = owner(context).orEmpty()
            prefs(context).edit().putString("blockedOwner", blocked).apply()
        }
    } }
    fun onRecordingStarted() { onMain { handler.removeCallbacks(drainTask); stopPlayback() } }
    fun onRecordingReleased() { handler.post { if (!paused) drain() } }
    fun stopForTaskOrLogout() = onSessionStopped()
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post { block() }
    }

    fun onWalletRecovered(context: Context, phone: String) { onMain {
        val account = digest(phone.trim())
        walletVerificationSerial++
        walletVerificationJob?.cancel(); walletVerificationJob = null
        walletVerifiedEventId = ""; walletVerifiedUntil = 0L
        if (active?.let { it.owner == account && walletWarning(it.type) } == true) stopPlayback()
        discardLowWalletRequests(context.applicationContext, account)
        if (!paused) handler.post(drainTask)
    } }

    private fun discardLowWalletRequests(context: Context, account: String) {
        synchronized(lock) {
            val q = load(context) ?: return@synchronized
            val retained = q.pending.filterNot { it.owner == account && walletWarning(it.type) }
            if (retained.size != q.pending.size) {
                // Cancel obsolete warnings; do not record them as successfully played.
                val next = LifecycleSoundOutbox.restore(retained, q.receipts, System.currentTimeMillis())
                outbox = next; persist(context, next)
            }
        }
    }

    private fun drain() {
        handler.removeCallbacks(drainTask)
        val context = app ?: return
        if (paused || failedStorage || OrderRecordingAudioFocus.isActive() || com.chris.mingalarpar.feature.announcement.audio.GlobalAudioCoordinator.isAnnouncementActive()) return
        val account = owner(context) ?: run { stopPlayback(); return }
        if (prefs(context).getString("blockedOwner", "") == account) { stopPlayback(); return }
        val now = System.currentTimeMillis()
        val playing = active
        if (playing != null) {
            if (playing.owner == account) {
                val priority = synchronized(lock) { load(context)?.next(account, now, recording = false) }
                // Do not interrupt a low warning with another low, or skip retries/call/recording guards.
                if (walletWarning(playing.type) ||
                    priority == null || !walletWarning(priority.type)) return
                // No ack/failure: replay the interrupted
                // ordinary event after the low warning; old callbacks are fenced by playbackToken.
                stopPlayback()
            } else {
                stopPlayback()
            }
        }
        val event = synchronized(lock) { load(context)?.next(account, now, recording = false) }
        if (event == null) {
            val wait = synchronized(lock) { outbox?.pending?.filter { it.owner == account }?.minOfOrNull { it.retryAt } }
            if (wait != null) handler.postDelayed(drainTask, (wait - now).coerceIn(250L, 60_000L))
            return
        }
        if (walletWarning(event.type) &&
            (walletVerifiedEventId != event.id || android.os.SystemClock.elapsedRealtime() > walletVerifiedUntil)) {
            if (walletVerificationJob?.isActive == true) return
            val stamp = SessionEventGate.snapshot() ?: return
            val serial = ++walletVerificationSerial
            walletVerificationJob = walletScope.launch {
                val confirmedLow = LowWalletAlerts.verifyLowWalletForPlayback(context, stamp.epoch)
                withContext(Dispatchers.Main) {
                    if (serial != walletVerificationSerial) return@withContext
                    walletVerificationJob = null
                    if (!SessionEventGate.isCurrent(stamp.epoch) || owner(context) != account) return@withContext
                    if (confirmedLow == null) {
                        // Retain a silent request with the existing retry/backoff, never play on an unknown balance.
                        synchronized(lock) { outbox?.let { q -> q.failed(account, event.id, System.currentTimeMillis()); persist(context, q) } }
                        if (!paused) handler.post(drainTask)
                    } else if (!confirmedLow) {
                        walletVerifiedEventId = ""; walletVerifiedUntil = 0L
                        discardLowWalletRequests(context, account)
                        if (!paused) handler.post(drainTask)
                    } else {
                        walletVerifiedEventId = event.id
                        walletVerifiedUntil = android.os.SystemClock.elapsedRealtime() + 2_000L
                        drain()
                    }
                }
            }
            return
        }
        val name = LifecycleSoundOutbox.soundName(event.type) ?: return
        val resId = context.resources.getIdentifier(name, "raw", context.packageName)
        val ordinaryNotification = name == TripLifecycleAudioPolicy.NORMAL_NOTIFICATION
        if (!ordinaryNotification && resId == 0) {
            Log.w(TAG, "MISSING_LIFECYCLE_ASSET:$name; event retained, no substitute recording fabricated")
            if (event.attempts == 0 && event.type != "wallet_low_local_v19") AppAudioRegistry.playNotification(context)
            synchronized(lock) { outbox?.let { q -> q.failed(account, event.id, now); persist(context, q) } }
            handler.postDelayed(drainTask, 2_000L)
            return
        }
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (manager == null || manager.mode != AudioManager.MODE_NORMAL) {
            synchronized(lock) { outbox?.let { q -> q.failed(account, event.id, now); persist(context, q) } }
            handler.postDelayed(drainTask, 2_000L); return
        }
        active = event; val token = ++playbackToken; audio = manager
        try {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                if (change < 0) handler.post {
                    if (token == playbackToken) {
                        if (OrderRecordingAudioFocus.isActive()) stopPlayback() else finish(token, false)
                    }
                }
            }
            focusListener = listener
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attributes).setOnAudioFocusChangeListener(listener, handler).build()
                focusRequest = request; manager.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(listener, AudioManager.STREAM_NOTIFICATION, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
            if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED || OrderRecordingAudioFocus.isActive() || owner(context) != account) {
                if (OrderRecordingAudioFocus.isActive()) stopPlayback() else finish(token, false)
                return
            }
            val next = if (ordinaryNotification) {
                // Keep the same durable account queue/focus/recording guard, using the device's ordinary notification tone.
                val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
                if (uri == null) { finish(token, false); return }
                MediaPlayer.create(context, uri, null, attributes, 0)
            } else MediaPlayer.create(context, resId, attributes, 0)
            if (next == null) { finish(token, false); return }
            player = next
            next.setOnCompletionListener { finish(token, true) }
            next.setOnErrorListener { _, _, _ -> finish(token, false); true }
            // Never acknowledge a player that failed to start or was interrupted.
            if (walletWarning(event.type) &&
                (walletVerifiedEventId != event.id || android.os.SystemClock.elapsedRealtime() > walletVerifiedUntil)) {
                finish(token, false); return
            }
            next.start()
            handler.postDelayed(watchdog, 120_000L)
        } catch (_: Exception) { finish(token, false) }
    }
    private fun finish(token: Long, completed: Boolean) {
        if (token != playbackToken) return
        val event = active ?: return
        val context = app ?: return
        stopPlayback()
        synchronized(lock) {
            val q = outbox ?: return@synchronized
            if (completed && owner(context) == event.owner) q.ack(event.owner, event.id, System.currentTimeMillis())
            else q.failed(event.owner, event.id, System.currentTimeMillis())
            persist(context, q)
        }
        if (!paused) handler.post(drainTask)
    }
    private fun stopPlayback() {
        ++playbackToken
        handler.removeCallbacks(watchdog)
        val old = player; player = null; active = null
        runCatching { old?.setOnCompletionListener(null); old?.setOnErrorListener(null); old?.stop() }
        runCatching { old?.release() }
        val manager = audio; audio = null
        val req = focusRequest; focusRequest = null
        val listener = focusListener; focusListener = null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req is AudioFocusRequest) manager?.abandonAudioFocusRequest(req)
            else if (listener != null) {
                @Suppress("DEPRECATION")
                manager?.abandonAudioFocus(listener)
            }
            Unit
        }
    }
}
