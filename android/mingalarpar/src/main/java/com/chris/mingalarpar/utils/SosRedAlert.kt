package com.chris.mingalarpar.utils

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.MainActivity
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import com.taxi.core.feature.chat.ChatReadPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.util.UUID

/** One native alarm notification for both existing transports. No additional player/service/socket.
 * Uses the exact waiting-alarm resource. Android settings and native repeat semantics still apply.
 */
object SosRedAlert {
    const val CHANNEL_ID = "mingalarpar_sos_red_alarm_v2"
    const val TOKEN_EXTRA = "MINGALARPAR_SOS_ACK_TOKEN_V1"
    const val NOTIFICATION_ID = 71423009
    private const val PREFS = "mingalarpar_sos_red_alert_state_v1"
    data class Alert(val body: String, val token: String, val warning: String? = null)
    private val mutableAlert = MutableStateFlow<Alert?>(null)
    val alert = mutableAlert.asStateFlow()
    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun currentOwner(context: Context): String? {
        SessionEventGate.init(context.applicationContext)
        val stamp = SessionEventGate.snapshot() ?: return null
        val role = context.getSharedPreferences("MingalarParTaxiPrefs", Context.MODE_PRIVATE)
            .getString("USER_ROLE", "").orEmpty()
        if (!ChatReadPolicy.isStaff(role)) return null
        return hash("${stamp.epoch}\n${stamp.phone}\n${stamp.userId}")
    }
    private fun ledger(p: SharedPreferences) = SosAlertLedger(
        p.getString("token", "").orEmpty(), p.getString("seen", "").orEmpty().lines().filter { it.isNotBlank() })
    private fun save(p: SharedPreferences, owner: String, state: SosAlertLedger, body: String) {
        p.edit().putString("owner", owner).putString("token", state.activeToken)
            .putString("seen", state.seenKeys().joinToString("\n"))
            .putString("body", if (state.activeToken.isBlank()) "" else body.take(1600)).apply()
    }
    @Synchronized fun reconcile(context: Context) {
        val p = prefs(context)
        val owner = currentOwner(context)
        if (owner == null || owner != p.getString("owner", "")) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            // Dedicated SOS UI/receipt state only; never authentication or chat caches.
            p.edit().remove("owner").remove("token").remove("body").remove("seen").apply()
            mutableAlert.value = null
            return
        }
        val token = p.getString("token", "").orEmpty()
        mutableAlert.value = if (token.isBlank()) null else Alert(p.getString("body", "").orEmpty(), token, blockedWarning(context))
    }
    private fun soundUri(context: Context): Uri = Uri.parse("android.resource://${context.packageName}/raw/alarm_sound")
    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "SOS Red Alert", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "SOS — waiting-time Red Alert sound"
            setSound(soundUri(context), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 1500L)
            enableLights(true)
            lightColor = android.graphics.Color.RED
        })
    }
    private fun blockedWarning(context: Context): String? {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return "SOS notification permission ကို ဖွင့်ပေးရန်လိုပါသည်။"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            if (channel != null && (channel.importance == NotificationManager.IMPORTANCE_NONE || channel.sound == null))
                return "SOS channel အသံပိတ်ထားပါသည်။ Settings တွင် စစ်ဆေးပါ။"
        }
        return null
    }
    @SuppressLint("MissingPermission")
    @Synchronized fun receive(context: Context, eventKey: String, body: String) {
        val app = context.applicationContext
        reconcile(app)
        val owner = currentOwner(app) ?: return
        val p = prefs(app)
        val state = ledger(p)
        val decision = state.accept(hash(eventKey), UUID.randomUUID().toString())
        if (decision.duplicate) return
        val text = body.ifBlank { "🆘 SOS အသိပေးချက်" }.take(1600)
        save(p, owner, state, text)
        try {
            ensureChannel(app)
            val warning = blockedWarning(app)
            mutableAlert.value = Alert(text, decision.token, warning)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val ackIntent = Intent(app, SosAcknowledgeReceiver::class.java).apply {
                // Token in the data URI keeps older PendingIntents distinct and harmless.
                data = Uri.parse("mingalarpar-sos://ack/${decision.token}")
                putExtra(TOKEN_EXTRA, decision.token)
            }
            val ack = PendingIntent.getBroadcast(app, NOTIFICATION_ID, ackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(app, NOTIFICATION_ID,
                Intent(app, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("FCM_ACTION", "SOS_ALERT")
                }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher).setContentTitle("🆘 Mingalar Par SOS")
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
                .setColor(android.graphics.Color.RED).setContentIntent(open).setDeleteIntent(ack)
                .setAutoCancel(false).setOnlyAlertOnce(false)
                .addAction(0, "သိပြီ", ack)
                .protectOnLockScreen(app, CHANNEL_ID, R.mipmap.ic_launcher)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                builder.setSound(soundUri(app)).setVibrate(longArrayOf(0L, 1500L))
            }
            val notification = builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
            NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
            android.util.Log.i("MPSosProof", "SOS_POSTED sound=alarm_sound repeat=NATIVE warning=${warning != null}")
        } catch (_: Exception) {
            mutableAlert.value = Alert(text, decision.token, "SOS notification မတင်နိုင်ပါ။ ဖုန်း Settings ကို စစ်ဆေးပါ။")
            android.util.Log.w("MPSosProof", "SOS_NOTIFICATION_FAILED")
        }
    }
    @Synchronized fun acknowledge(context: Context, token: String) {
        val p = prefs(context)
        val state = ledger(p)
        if (!state.acknowledge(token)) return
        save(p, p.getString("owner", "").orEmpty(), state, "")
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        mutableAlert.value = null
        android.util.Log.i("MPSosProof", "SOS_ACKNOWLEDGED")
    }
}
