package com.taxi.core.core.security

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat

/**
 * Keeps the full notification visible after unlock while replacing sensitive
 * order/chat/location content with a generic message on a secure lock screen.
 */
fun NotificationCompat.Builder.protectOnLockScreen(
    context: Context,
    channelId: String,
    @DrawableRes smallIcon: Int,
    publicTitle: String = com.taxi.core.brand.Brand.config.notificationPublicTitle,
    publicText: String = "အသိပေးချက်အသစ်ရှိပါသည်"
): NotificationCompat.Builder {
    val publicVersion = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(smallIcon)
        .setContentTitle(publicTitle)
        .setContentText(publicText)
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOnlyAlertOnce(true)
        .build()

    return setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion)
}
