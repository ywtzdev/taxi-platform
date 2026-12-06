package com.chris.mingalarpar.utils

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.chris.mingalarpar.utils.AppRealtimeHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object GlobalChatListener {
    var currentBannerMessage = mutableStateOf<String?>(null)
    var shouldPlaySound = mutableStateOf(true)
    private var subscription: AppRealtimeHub.Subscription? = null
    private val freezeBannerSeenAt = mutableMapOf<String, Long>()

    private fun shouldShowFreezeBanner(orderKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val scopedKey = "${currentUserPhoneGlobal}|$orderKey"
        synchronized(freezeBannerSeenAt) {
            val cutoff = nowMs - SubagentGoPolicy.FREEZE_BANNER_DEDUPE_MS
            freezeBannerSeenAt.entries.removeAll { it.value < cutoff }
            val previous = freezeBannerSeenAt[scopedKey]
            if (previous != null && nowMs - previous < SubagentGoPolicy.FREEZE_BANNER_DEDUPE_MS) return false
            freezeBannerSeenAt[scopedKey] = nowMs
            return true
        }
    }

    var currentUserPhoneGlobal: String = ""
    var currentUserRoleGlobal: String = "Driver"

    // Shared entry point for both legacy FREEZE_NOTI chat events and the
    // authoritative RideOrder realtime transition observer.
    fun showFreezeBanner(orderDisplayId: String, creatorPhone: String) {
        val frozenId = OrderDisplayId.fromLegacyEventToken(orderDisplayId)
        val displayMsg = if (currentUserPhoneGlobal == creatorPhone) {
            "❄️ သင့် $frozenId ရေခဲသွားပါပြီ။"
        } else {
            "❄️ $frozenId ရေခဲသွားပါပြီ။"
        }
        if (shouldShowFreezeBanner(frozenId)) {
            showBanner(displayMsg, false)
        }
    }

    fun startListening(currentUserId: String) {
        if (currentUserPhoneGlobal.isEmpty()) return

        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_CHATS}.documents"
        stopListening()

        try {
            subscription = AppRealtimeHub.subscribe(channel) { event ->
                if (event.events.any { it.contains(".create") }) {
                    @Suppress("UNCHECKED_CAST")
                    val payload = event.payload as? Map<String, Any> ?: return@subscribe

                    val senderId = payload["senderId"] as? String ?: ""
                    val chanId = payload["channelId"] as? String ?: ""

                    if (senderId != currentUserId && (chanId == currentUserPhoneGlobal || chanId == "global")) {

                        val senderName = payload["senderName"] as? String ?: "Unknown"
                        val text = payload["text"] as? String ?: ""
                        val chatCategory = payload["chatCategory"] as? String ?: ""
                        if (!TakenNoticePolicy.allowedText(currentUserRoleGlobal, currentUserId, currentUserPhoneGlobal, text)) return@subscribe

                        if (text.startsWith("FREEZE_NOTI|")) {
                            val parts = text.split("|")
                            if (parts.size >= 3) {
                                val orderVisId = parts[1]
                                val creatorPhone = parts[2]

                                showFreezeBanner(
                                    orderDisplayId = orderVisId,
                                    creatorPhone = creatorPhone
                                )
                            }
                            return@subscribe
                        }

                        if (text.startsWith("ACCEPT_NOTI_V4|")) {
                            val parts = text.split("|")
                            if (parts.size >= 6) {
                                val orderDisplayId = parts[1]
                                val acceptedUserId = parts[2]
                                val acceptedPhone = parts[3]
                                val isAcceptingUser = currentUserId == acceptedUserId || currentUserPhoneGlobal == acceptedPhone
                                if (!isAcceptingUser) {
                                    showBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", false)
                                }
                            }
                            return@subscribe
                        }

                        if (text.startsWith("ACCEPT_NOTI_V3|")) {
                            val parts = text.split("|")
                            if (parts.size >= 4) {
                                val orderDisplayId = parts[1]
                                val acceptedUserId = parts[2]
                                val acceptedPhone = parts[3]
                                val isAcceptingUser = currentUserId == acceptedUserId || currentUserPhoneGlobal == acceptedPhone
                                if (!isAcceptingUser) {
                                    showBanner("${OrderDisplayId.fromLegacyEventToken(orderDisplayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", false)
                                }
                            }
                            return@subscribe
                        }

                        if (text.startsWith("ACCEPT_NOTI_V2|")) {
                            val parts = text.split("|")
                            if (parts.size >= 3) {
                                val acceptedUserId = parts[2]
                                if (currentUserId != acceptedUserId) {
                                    showBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။", false)
                                }
                            }
                            return@subscribe
                        }

                        if (text.startsWith("ACCEPT_NOTI|")) {
                            val parts = text.split("|")
                            if (parts.size >= 4) {
                                val userIdFallback = parts[3]
                                if (currentUserId != userIdFallback) {
                                    showBanner("${OrderDisplayId.fromLegacyEventToken(parts[1])} ကို User ID $userIdFallback မှ ကောက်ယူသွားပါပြီ။", false)
                                }
                            }
                            return@subscribe
                        }

                        if (text.startsWith("CANCEL_NOTI|")) {
                            val parts = text.split("|")
                            if (parts.size >= 4) {
                                val orderVisId = parts[1]
                                val cancelerName = parts[2]
                                val driverPhone = parts[3]

                                if (currentUserPhoneGlobal == driverPhone || currentUserRoleGlobal == "Admin" || currentUserRoleGlobal == "SuperAdmin" || currentUserRoleGlobal == "Monitor") {
                                    val displayMsg = "❌ ${OrderDisplayId.fromLegacyEventToken(orderVisId)} ကို $cancelerName မှ ပယ်ဖျက်လိုက်ပါသည်။"
                                    showBanner(displayMsg, false)
                                }
                            }
                            return@subscribe
                        }

                        if (chatCategory == "private_messages" || chatCategory == "support_chats") {
                            val imageBase64 = payload["imageBase64"] as? String ?: ""
                            val audioBase64 = payload["audioBase64"] as? String ?: ""
                            val hasImage = imageBase64.isNotEmpty()
                            val hasAudio = audioBase64.isNotEmpty()

                            val displayMsg = when {
                                text.isNotEmpty() -> text
                                hasImage -> "📸 ဓာတ်ပုံ ပေးပို့ထားပါသည်။"
                                hasAudio -> "🎵 အသံဖိုင် ပေးပို့ထားပါသည်။"
                                else -> "မက်ဆေ့ချ် အသစ်ဝင်လာပါသည်။"
                            }

                            showBanner("💬 $senderName: $displayMsg", true)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GlobalChatListener", "Appwrite Realtime Error: ${e.message}")
        }
    }

    private fun showBanner(message: String, playSound: Boolean) {
        val expectedPhone = currentUserPhoneGlobal
        val expectedRole = currentUserRoleGlobal
        CoroutineScope(Dispatchers.Main + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            if (expectedPhone != currentUserPhoneGlobal || expectedRole != currentUserRoleGlobal) return@launch
            shouldPlaySound.value = playSound
            currentBannerMessage.value = message
            delay(3000)
            currentBannerMessage.value = null
        }
    }

    fun stopListening() {
        try {
            subscription?.close()
            subscription = null
        } catch (e: Exception) {
            Log.e("GlobalChatListener", "Unsubscribe Error: ${e.message}")
        }
    }
}