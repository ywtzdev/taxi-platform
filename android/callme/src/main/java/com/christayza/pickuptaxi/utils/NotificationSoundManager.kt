package com.christayza.pickuptaxi.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import com.taxi.core.models.UserAccount
import java.security.MessageDigest

/**
 *
 * Local-only, account-scoped notification sound selection.
 * Protected lifecycle/reminder/low-balance sounds are NOT routed through this manager.
 */
enum class NotificationSoundCategory(
    val key: String,
    val englishLabel: String,
    val myanmarLabel: String
) {
    MESSAGE("message", "Message Notification", "Message Notification"),
    ORDER("order", "Order Notification", "Order Notification"),
    SYSTEM("system", "System Notification", "System Notification"),
    FINANCE("finance", "Deposit / Finance Notification", "ငွေသွင်းလွှာ Notification")
}

object NotificationSoundManager {
    private const val PREFS = "callmetaxi_notification_sound_settings_mp3_v1"
    private const val APP_PREFS = "CallMeTaxiPrefs"
    private const val ACTIVE_PHONE = "active_phone"
    private const val ACTIVE_ROLE = "active_role"
    private const val ACTIVE_ENABLED = "active_enabled"
    private const val CHANNEL_PREFIX = "callme_user_sound_"

    private val protectedChatTypes = setOf(
        "customer_contacting",
        "driver_arrived",
        "trip_departed",
        "trip_completed",
        "low_balance_2000"
    )

    fun setActiveAccount(context: Context, account: UserAccount?) {
        val prefs = prefs(context)
        if (account == null || account.phone.isBlank()) {
            prefs.edit()
                .putBoolean(ACTIVE_ENABLED, false)
                .remove(ACTIVE_PHONE)
                .remove(ACTIVE_ROLE)
                .apply()
            return
        }
        prefs.edit()
            .putBoolean(ACTIVE_ENABLED, true)
            .putString(ACTIVE_PHONE, account.phone.trim())
            .putString(ACTIVE_ROLE, normalizeRole(account.role))
            .apply()
    }

    fun categoriesFor(account: UserAccount?): List<NotificationSoundCategory> {
        val base = mutableListOf(
            NotificationSoundCategory.MESSAGE,
            NotificationSoundCategory.ORDER,
            NotificationSoundCategory.SYSTEM
        )
        if (isFinanceRole(account?.role.orEmpty())) base += NotificationSoundCategory.FINANCE
        return base
    }

    fun setSelection(
        context: Context,
        account: UserAccount,
        category: NotificationSoundCategory,
        ringtoneKey: String
    ) {
        require(account.phone.isNotBlank()) { "Account phone is required" }
        require(EmbeddedRingtoneCatalog.byKey(ringtoneKey) != null) { "Unknown embedded ringtone" }
        if (category == NotificationSoundCategory.FINANCE) {
            require(isFinanceRole(account.role)) { "Finance notification sound is Admin/SuperAdmin only" }
        }
        setActiveAccount(context, account)
        val phone = account.phone.trim()
        val prefs = prefs(context)
        val rev = prefs.getInt(revisionKey(phone, category), 0) + 1
        deleteManagedChannels(context, phone, category)
        prefs.edit()
            .putString(selectionKey(phone, category), ringtoneKey)
            .putInt(revisionKey(phone, category), rev)
            .apply()
    }

    fun resetSelection(context: Context, account: UserAccount, category: NotificationSoundCategory) {
        if (account.phone.isBlank()) return
        val phone = account.phone.trim()
        deleteManagedChannels(context, phone, category)
        prefs(context).edit()
            .remove(selectionKey(phone, category))
            .remove(revisionKey(phone, category))
            .apply()
    }

    fun selectedLabel(
        context: Context,
        account: UserAccount,
        category: NotificationSoundCategory
    ): String {
        val key = prefs(context).getString(selectionKey(account.phone.trim(), category), null)
        return EmbeddedRingtoneCatalog.byKey(key.orEmpty())?.displayName ?: "Default (Call Me Taxi)"
    }

    fun preview(context: Context, ringtone: EmbeddedRingtone) {
        AppAudioRegistry.playRaw(context.applicationContext, ringtone.resId)
    }

    fun playMessage(context: Context) {
        if (playSelected(context, NotificationSoundCategory.MESSAGE)) return
        playRawByName(context, "message_sound")
    }

    fun playOrder(context: Context) {
        if (playSelected(context, NotificationSoundCategory.ORDER)) return
        AppAudioRegistry.playNotification(context.applicationContext)
    }

    fun playSystem(context: Context) {
        if (playSelected(context, NotificationSoundCategory.SYSTEM)) return
        AppAudioRegistry.playNotification(context.applicationContext)
    }

    fun playFinance(context: Context, text: String = "") {
        if (isDepositNotice(text)) {
            if (playSelected(context, NotificationSoundCategory.FINANCE)) return
            // Preserve the locked new-deposit default (money.wav / R.raw.money).
            playRawByName(context, "money")
            return
        }
        // Other legacy money events keep their historical money_sound fallback.
        playRawByName(context, "money_sound")
    }

    fun playAdminMessage(context: Context) = playMessage(context)

    fun hasSelected(context: Context, category: NotificationSoundCategory?): Boolean {
        if (category == null) return false
        return selectedForActiveAccount(context, category) != null
    }

    fun hasSelectedForPush(
        context: Context,
        action: String,
        chatMessageType: String,
        chatCategory: String,
        body: String,
        isLowBalance: Boolean,
        isNewOrder: Boolean
    ): Boolean {
        val category = categoryForPush(
            action = action,
            chatMessageType = chatMessageType,
            chatCategory = chatCategory,
            body = body,
            isLowBalance = isLowBalance,
            isNewOrder = isNewOrder
        ) ?: return false
        return selectedForActiveAccount(context, category) != null
    }

    fun categoryForPush(
        action: String,
        chatMessageType: String,
        chatCategory: String,
        body: String,
        isLowBalance: Boolean,
        isNewOrder: Boolean
    ): NotificationSoundCategory? {
        val actionKey = action.trim().uppercase()
        val typeKey = chatMessageType.trim().lowercase()
        val categoryKey = chatCategory.trim().lowercase()

        // Hard lock: these are owned by existing dedicated audio mappings/channels.
        if (isLowBalance || typeKey in protectedChatTypes) return null
        if (actionKey == "SCHEDULED_ORDER_T30" || actionKey == "SCHEDULED_ORDER_T20") return null

        if (isNewOrder || actionKey == "TEST_ORDER_NEW_V1") return NotificationSoundCategory.ORDER
        if (typeKey == "money_sound" && isDepositNotice(body)) return NotificationSoundCategory.FINANCE
        if (actionKey == "WALLET_EVENT" && isDepositNotice(body)) return NotificationSoundCategory.FINANCE
        if (categoryKey == "system_notifications") return NotificationSoundCategory.SYSTEM
        if (actionKey == "CHAT_MESSAGE") return NotificationSoundCategory.MESSAGE
        return NotificationSoundCategory.SYSTEM
    }

    fun ensureSelectedBackgroundChannel(
        context: Context,
        category: NotificationSoundCategory?,
        fallbackChannelId: String
    ): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || category == null) return fallbackChannelId
        val active = activeAccount(context) ?: return fallbackChannelId
        if (category == NotificationSoundCategory.FINANCE && !isFinanceRole(active.role)) return fallbackChannelId
        val ringtone = selectedForPhone(context, active.phone, category) ?: return fallbackChannelId
        val revision = prefs(context).getInt(revisionKey(active.phone, category), 1).coerceAtLeast(1)
        val prefix = channelPrefix(active.phone, category)
        val channelId = prefix + shortHash("${ringtone.key}:$revision")
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(channelId) == null) {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val channel = NotificationChannel(
                channelId,
                "Call Me Taxi • ${category.englishLabel} • ${ringtone.displayName}",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "User-selected Call Me Taxi notification sound"
                setSound(resourceUri(context, ringtone.resId), attributes)
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
        return channelId
    }

    fun selectedSoundUriForPush(
        context: Context,
        category: NotificationSoundCategory?
    ): Uri? {
        if (category == null) return null
        val active = activeAccount(context) ?: return null
        if (category == NotificationSoundCategory.FINANCE && !isFinanceRole(active.role)) return null
        val ringtone = selectedForPhone(context, active.phone, category) ?: return null
        return resourceUri(context, ringtone.resId)
    }

    fun isDepositNotice(value: String): Boolean {
        val compact = value.filterNot { it.isWhitespace() }
        val lower = value.lowercase()
        return compact.contains("ငွေသွင်းလွှာအသစ်") ||
            lower.contains("new deposit") ||
            lower.contains("deposit receipt")
    }

    private fun playSelected(context: Context, category: NotificationSoundCategory): Boolean {
        val ringtone = selectedForActiveAccount(context, category) ?: return false
        AppAudioRegistry.playRaw(context.applicationContext, ringtone.resId)
        return true
    }

    private fun playRawByName(context: Context, name: String) {
        val app = context.applicationContext
        val resId = app.resources.getIdentifier(name, "raw", app.packageName)
        AppAudioRegistry.playRaw(app, resId)
    }

    private data class ActiveAccount(val phone: String, val role: String)

    private fun activeAccount(context: Context): ActiveAccount? {
        val own = prefs(context)
        if (!own.getBoolean(ACTIVE_ENABLED, false)) return null
        val appPrefs = context.getSharedPreferences(APP_PREFS, Context.MODE_PRIVATE)
        val livePhone = appPrefs.getString("LOGGED_IN_PHONE", "").orEmpty().trim()
            .ifBlank { appPrefs.getString("USER_PHONE", "").orEmpty().trim() }
            .ifBlank { appPrefs.getString("phone", "").orEmpty().trim() }
        // Never fall back to a stale manager-owned identity after logout.
        if (livePhone.isBlank()) return null
        val storedPhone = own.getString(ACTIVE_PHONE, "").orEmpty().trim()
        if (storedPhone.isNotBlank() && storedPhone != livePhone) return null
        return ActiveAccount(livePhone, own.getString(ACTIVE_ROLE, "driver").orEmpty())
    }

    private fun selectedForActiveAccount(
        context: Context,
        category: NotificationSoundCategory
    ): EmbeddedRingtone? {
        val active = activeAccount(context) ?: return null
        if (category == NotificationSoundCategory.FINANCE && !isFinanceRole(active.role)) return null
        return selectedForPhone(context, active.phone, category)
    }

    private fun selectedForPhone(
        context: Context,
        phone: String,
        category: NotificationSoundCategory
    ): EmbeddedRingtone? {
        val key = prefs(context).getString(selectionKey(phone, category), null).orEmpty()
        return EmbeddedRingtoneCatalog.byKey(key)
    }

    private fun selectionKey(phone: String, category: NotificationSoundCategory) =
        "selection:${shortHash(phone.trim())}:${category.key}"

    private fun revisionKey(phone: String, category: NotificationSoundCategory) =
        "revision:${shortHash(phone.trim())}:${category.key}"

    private fun channelPrefix(phone: String, category: NotificationSoundCategory) =
        "$CHANNEL_PREFIX${category.key}_${shortHash(phone.trim())}_"

    private fun deleteManagedChannels(
        context: Context,
        phone: String,
        category: NotificationSoundCategory
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val prefix = channelPrefix(phone, category)
        manager.notificationChannels
            .filter { it.id.startsWith(prefix) }
            .forEach { manager.deleteNotificationChannel(it.id) }
    }

    private fun resourceUri(context: Context, resId: Int): Uri =
        Uri.parse("android.resource://${context.packageName}/$resId")

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun normalizeRole(role: String) = role
        .replace(" ", "")
        .replace("_", "")
        .lowercase()

    private fun isFinanceRole(role: String): Boolean =
        normalizeRole(role) in setOf("admin", "superadmin")

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
