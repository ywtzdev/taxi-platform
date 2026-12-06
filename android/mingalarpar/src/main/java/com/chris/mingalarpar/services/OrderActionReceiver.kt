package com.chris.mingalarpar.services

import android.Manifest
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chris.mingalarpar.R
import com.taxi.core.core.security.protectOnLockScreen
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.taxi.core.utils.NotificationChannels
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class OrderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_ACCEPT && action != ACTION_DECLINE) return
        val orderId = intent.getStringExtra(EXTRA_ORDER_ID).orEmpty()
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        SessionEventGate.init(context.applicationContext)
        if (!SessionEventGate.isActive() || !SessionEventGate.owns(intent)) {
            if (notificationId != 0) {
                runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
            }
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            try {
                val completed = withTimeoutOrNull(8_000L) {
                    val result = if (action == ACTION_ACCEPT) {
                        BackgroundOrderAcceptor.accept(context.applicationContext, orderId)
                    } else {
                        BackgroundOrderDecliner.decline(context.applicationContext, orderId)
                    }
                    AppSyncCoordinator.markPendingSync(orderId)
                    AppSyncCoordinator.requestOrderRefresh(
                        orderId,
                        if (action == ACTION_ACCEPT) "BACKGROUND_ACCEPT_V11" else "BACKGROUND_DECLINE_V11"
                    )
                    // One action dismisses only its own Order popup/audio. Other
                    // active Order overlays must remain visible and actionable.
                    if (result.isSuccess) {
                        IncomingOrderOverlayService.dismiss(context, orderId)
                    }
                    if (notificationId != 0) {
                        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
                    }
                    val fallback = if (action == ACTION_ACCEPT) "Order လက်ခံ၍မရပါ။" else "Order ငြင်း၍မရပါ။"
                    showResult(context, result.getOrElse { it.message ?: fallback }, result.isSuccess, action)
                    true
                }
                if (completed == null) {
                    val timeoutMessage = if (action == ACTION_ACCEPT) {
                        "အင်တာနက်နှေးနေပါသည်။ App ထဲဝင်၍ Order ကို စစ်ဆေးပါ။"
                    } else {
                        "Order ငြင်းမှု အချိန်ကျော်လွန်သွားပါသည်။ App ထဲဝင်၍ စစ်ဆေးပါ။"
                    }
                    showResult(context, timeoutMessage, false, action)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showResult(context: Context, message: String, success: Boolean, action: String?) {
        NotificationChannels.ensure(context)
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val notification = NotificationCompat.Builder(context, NotificationChannels.ORDER)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(
                when {
                    !success -> if (action == ACTION_ACCEPT) "Order လက်ခံ၍မရပါ" else "Order ငြင်း၍မရပါ"
                    action == ACTION_ACCEPT -> "Order လက်ခံပြီးပါပြီ"
                    else -> "Order ကို ငြင်းပြီးပါပြီ"
                }
            )
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .protectOnLockScreen(context, NotificationChannels.ORDER, R.mipmap.ic_launcher)
            .setAutoCancel(true)
            .apply {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) setDefaults(Notification.DEFAULT_ALL)
            }
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(("accept:$message").hashCode(), notification)
        }
    }

    companion object {
        const val ACTION_ACCEPT = "com.chris.mingalarpar.ACCEPT_ORDER_FROM_NOTIFICATION"
        const val ACTION_DECLINE = "com.chris.mingalarpar.DECLINE_ORDER_FROM_NOTIFICATION"
        const val EXTRA_ORDER_ID = "ORDER_ID"
        const val EXTRA_NOTIFICATION_ID = "NOTIFICATION_ID"
    }
}
