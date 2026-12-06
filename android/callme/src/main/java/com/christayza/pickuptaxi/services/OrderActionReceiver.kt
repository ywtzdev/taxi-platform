package com.christayza.pickuptaxi.services

import com.christayza.pickuptaxi.utils.OrderAutoAudioPolicy

import com.christayza.pickuptaxi.utils.SessionEventGate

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
import com.christayza.pickuptaxi.R
import com.taxi.core.core.security.protectOnLockScreen
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.taxi.core.utils.NotificationChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class OrderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!SessionEventGate.owns(intent)) return
        val epoch = intent.getStringExtra(SessionEventGate.INTENT_EPOCH)
        val action = intent.action
        if (action != ACTION_ACCEPT && action != ACTION_DECLINE) return
        val orderId = intent.getStringExtra(EXTRA_ORDER_ID).orEmpty()
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            try {
                if (!SessionEventGate.isCurrent(epoch)) return@launch
                val result = if (action == ACTION_ACCEPT) {
                    BackgroundOrderAcceptor.accept(context.applicationContext, orderId)
                } else {
                    BackgroundOrderDecliner.decline(context.applicationContext, orderId)
                }
                if (!SessionEventGate.isCurrent(epoch)) return@launch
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
                    NotificationManagerCompat.from(context).cancel(notificationId)
                }
                val fallback = if (action == ACTION_ACCEPT) "Order လက်ခံ၍မရပါ။" else "Order ငြင်း၍မရပါ။"
                SessionEventGate.runIfCurrent(epoch) {
                    showResult(context, result.getOrElse { it.message ?: fallback }, result.isSuccess, action)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showResult(context: Context, message: String, success: Boolean, action: String?) {
        if (!SessionEventGate.isActive()) return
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
            .setSilent(OrderAutoAudioPolicy.isSilent(context))
            .build()
        NotificationManagerCompat.from(context).notify(("accept:$message").hashCode(), notification)
    }

    companion object {
        const val ACTION_ACCEPT = "com.christayza.pickuptaxi.ACCEPT_ORDER_FROM_NOTIFICATION"
        const val ACTION_DECLINE = "com.christayza.pickuptaxi.DECLINE_ORDER_FROM_NOTIFICATION"
        const val EXTRA_ORDER_ID = "ORDER_ID"
        const val EXTRA_NOTIFICATION_ID = "NOTIFICATION_ID"
    }
}
