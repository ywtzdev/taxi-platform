package com.chris.mingalarpar.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.taxi.core.session.SessionStamp as Stamp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** CALLME_SESSION_EVENT_FENCE_V1. Device-local fence, not a substitute for server authorization. */
object SessionEventGate {
    const val INTENT_EPOCH = "CALLME_SESSION_EPOCH_V1"
    internal const val PUSH_CLOCK_SKEW_TOLERANCE_MS = 15_000L
    private const val PREFS = "callme_session_event_fence_v1"
    private var context: Context? = null
    @Volatile private var prefsOverrideForTest: ((String) -> SharedPreferences)? = null
    @Volatile private var current: Stamp? = null
    @Volatile private var epoch = UUID.randomUUID().toString()
    private val _sessionEpoch = MutableStateFlow("")
    val sessionEpoch = _sessionEpoch.asStateFlow()

    @Synchronized fun init(value: Context) {
        if (context != null) return
        val app = value.applicationContext
        context = app
        // Cached identity is not authentication. Re-open only after server login.
        current = null
        epoch = UUID.randomUUID().toString()
        persist()
        _sessionEpoch.value = if (current == null) "" else epoch
    }
    fun appContext(): Context? = context
    fun generation(): String = epoch
    fun snapshot(): Stamp? = current
    fun isActive(): Boolean = current != null
    fun isCurrent(expected: String?): Boolean =
        expected != null && expected.isNotBlank() && current?.epoch == expected

    @Synchronized fun activate(phone: String, userId: String, expected: String, restoredStartedAt: Long? = null, role: String = ""): Boolean {
        if (epoch != expected || phone.isBlank()) return false
        epoch = UUID.randomUUID().toString()
        val now = ServerClock.now()
        current = Stamp(epoch, phone.trim(), userId.trim(), restoredStartedAt?.takeIf { it in 1..now } ?: now, role.trim())
        stopAnnouncementPlayback()
        persist()
        _sessionEpoch.value = epoch
        return true
    }
    /** Called only after the existing account login succeeds; never a server-auth replacement. */
    @Synchronized fun bindAuthenticated(phone: String, userId: String, expected: String, role: String = "", restoredStartedAt: Long? = null): Boolean {
        if (epoch != expected || phone.isBlank() || userId.isBlank()) return false
        // Publish the authenticated role mirror before opening reader feeds. LoginScreen
        // otherwise writes USER_ROLE after its callback, too late for the first staff feed.
        if (role.isNotBlank()) {
            context?.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
                ?.edit()?.putString("USER_ROLE", role.trim())?.apply()
        }
        val active = current
        if (active?.phone == phone.trim() && active.userId == userId.trim()) {
            if (role.isNotBlank() && active.role != role.trim()) {
                current = active.copy(role = role.trim())
                persist()
            }
            return true
        }
        return activate(phone, userId, expected, restoredStartedAt, role)
    }
    @Synchronized fun close(): Stamp? {
        val old = current
        current = null
        stopAnnouncementPlayback()
        epoch = UUID.randomUUID().toString()
        // Separate prefs survive legacy prefs.clear(), process death and offline logout.
        persist()
        _sessionEpoch.value = ""
        return old
    }
    @Synchronized fun runIfCurrent(expected: String?, block: () -> Unit): Boolean {
        if (!isCurrent(expected)) return false
        block()
        return true
    }
    fun requireCurrent(expected: String?) {
        check(isCurrent(expected)) { "Login ပြန်ဝင်ရန်လိုပါသည်။ (SESSION_CLOSED)" }
    }
    fun stamp(intent: Intent): Intent = intent.putExtra(INTENT_EPOCH, current?.epoch.orEmpty())
    fun owns(intent: Intent?): Boolean = isCurrent(intent?.getStringExtra(INTENT_EPOCH))
    internal fun isPushWithinSessionWindow(sentAt: Long, startedAt: Long): Boolean =
        sentAt <= 0L || startedAt <= 0L || sentAt + PUSH_CLOCK_SKEW_TOLERANCE_MS >= startedAt

    fun acceptsPush(data: Map<String, String>, sentAt: Long): Boolean {
        val owner = current ?: return false
        val phone = data["recipientPhone"].orEmpty()
        val id = data["recipientUserId"].orEmpty()
        // The VPS binds every push to its canonical current account. Unscoped legacy
        // payloads cannot be replayed after a shared phone changes account.
        if (phone.isBlank() || id.isBlank() || phone != owner.phone || id != owner.userId) return false
        // Drop messages queued well before this login while tolerating bounded phone-vs-FCM skew.
        if (!isPushWithinSessionWindow(sentAt, owner.startedAt)) return false
        return isCurrent(owner.epoch)
    }
    fun canHearAnnouncements(): Boolean {
        val owner = current ?: return false
        val role = owner.role.takeIf { it.isNotBlank() }
            ?: context?.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
                ?.getString("USER_ROLE", "").orEmpty()
        return role.trim().lowercase().replace(" ", "") in
            setOf("driver", "admin", "superadmin", "monitor")
    }
    private fun stopAnnouncementPlayback() {
        context?.let {
            runCatching {
                com.chris.mingalarpar.feature.announcement.service.AnnouncementPlaybackService.stopSafely(it)
            }
        }
    }
    private fun persist() {
        val prefs = prefsOverrideForTest?.invoke(PREFS)
            ?: context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?: return
        prefs.edit().putString("epoch", epoch).putBoolean("active", current != null)
            .putString("phone", current?.phone.orEmpty()).putString("userId", current?.userId.orEmpty())
            .putLong("startedAt", current?.startedAt ?: 0L).putString("role", current?.role.orEmpty()).commit()
    }

    @VisibleForTesting
    @Synchronized
    internal fun resetForTest(prefsOverride: ((String) -> SharedPreferences)? = null) {
        prefsOverrideForTest = prefsOverride
        context = null
        current = null
        epoch = UUID.randomUUID().toString()
        _sessionEpoch.value = ""
    }
}
