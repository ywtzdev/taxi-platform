package com.taxi.core.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import com.taxi.core.brand.Brand

object NotificationChannels {
    const val GENERAL = "callmetaxi_general_v2"
    // Channel settings are immutable after creation. New IDs guarantee the
    // required high importance, lock-screen visibility and sound on upgrades.
    const val ORDER = "new_order_popup_v4"
    const val REGISTRATION = "registration_alerts_v3"
    const val CHAT = "chat_alerts_v2"
    const val WALLET = "wallet_alerts_v2"
    const val APP_UPDATE = "app_update_alerts_v1"
    const val OVERLAY_SERVICE = "callmetaxi_overlay_service_v1"

    fun ensure(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val cfg = Brand.config
        val manager = context.getSystemService(NotificationManager::class.java)
        createHigh(manager, context, GENERAL, cfg.generalChannelName, null)
        createHigh(manager, context, ORDER, "New Order Popup & Sound", cfg.orderSoundRes)
        createHigh(manager, context, REGISTRATION, "Registration Requests", cfg.orderSoundRes)
        createHigh(manager, context, CHAT, "Chat Messages", cfg.messageSoundRes)
        createHigh(manager, context, WALLET, "Wallet Alerts", cfg.walletSoundRes)
        createHigh(manager, context, APP_UPDATE, "App Updates", null)
        if (manager.getNotificationChannel(OVERLAY_SERVICE) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    OVERLAY_SERVICE,
                    "Floating trip display",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active trip floating distance and fare display"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createHigh(
        manager: NotificationManager,
        context: Context,
        id: String,
        name: String,
        soundResource: Int?
    ) {
        if (manager.getNotificationChannel(id) != null) return
        val channel = NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
            description = name
            enableVibration(true)
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
            val sound = soundResource?.let {
                Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/$it")
            } ?: Settings.System.DEFAULT_NOTIFICATION_URI
            setSound(
                sound,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
        manager.createNotificationChannel(channel)
    }

    fun channelFor(action: String, requested: String?): String = when (action) {
        "NEW_ORDER", "SYNC_ORDER", "ORDER_ACCEPTED", "ORDER_FROZEN", "ORDER_CANCELLED" -> ORDER
        "SCHEDULED_ORDER_T30", "SCHEDULED_ORDER_T20" -> GENERAL
        "REGISTRATION_PENDING", "REGISTRATION_APPROVED" -> REGISTRATION
        "CUSTOMER_ACCOUNT_CREATED" ->
            if (Brand.config.registrationChannelForCustomerCreated) REGISTRATION
            else requested?.takeIf { it.isNotBlank() } ?: GENERAL
        "CHAT_MESSAGE" -> CHAT
        "WALLET_EVENT" -> WALLET
        "APP_UPDATE_AVAILABLE" -> APP_UPDATE
        else -> requested?.takeIf { it.isNotBlank() } ?: GENERAL
    }
}
