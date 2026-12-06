package com.christayza.pickuptaxi.utils

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

data class SharedBannerEvent(
    val id: Long,
    val epoch: String,
    val message: String,
    val isChat: Boolean,
    val expiresAtElapsedMs: Long
)

object GlobalChatListener {
    var currentBannerMessage = mutableStateOf<String?>(null)
    var currentBannerEpoch = mutableStateOf("")
    var currentBannerIsChat = mutableStateOf(false)
    var shouldPlaySound = mutableStateOf(true)
    private val nextSharedBannerId = AtomicLong(1L)
    private val _bannerEvents = MutableSharedFlow<SharedBannerEvent>(
        replay = BannerStackPolicy.MAX_VISIBLE,
        extraBufferCapacity = 32
    )
    val bannerEvents: SharedFlow<SharedBannerEvent> = _bannerEvents.asSharedFlow()
    private var subscription: AppRealtimeHub.Subscription? = null

    var currentUserPhoneGlobal: String = ""
    var currentUserRoleGlobal: String = "Driver"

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
                    val category = (payload["chatCategory"] as? String).orEmpty()
                    val parsed = com.christayza.pickuptaxi.feature.chat.ChatStreams.message(payload,
                        (payload["\$id"] as? String).orEmpty())
                    if (com.taxi.core.feature.chat.ChatReadState.isRead(currentUserPhoneGlobal,
                        category, chanId, parsed, com.taxi.core.feature.chat.ChatReadPolicy.isStaff(currentUserRoleGlobal))) return@subscribe

                    if (senderId != currentUserId && (chanId == currentUserPhoneGlobal || chanId == "global")) {

                        val senderName = com.taxi.core.utils.AppVisibilityPolicy.publicSenderName(
                            payload["senderName"] as? String ?: "Unknown",
                            payload["senderRole"] as? String ?: ""
                        )
                        val text = payload["text"] as? String ?: ""

                    if (currentUserRoleGlobal.equals("Customer", ignoreCase = true)) {
                        if (chanId != currentUserPhoneGlobal ||
                            category !in setOf("private_messages", "support_chats") ||
                            senderId == "system" ||
                            (payload["senderRole"] as? String).orEmpty().equals("System", ignoreCase = true)) return@subscribe
                    }
                        val chatCategory = payload["chatCategory"] as? String ?: ""

                        if (text.startsWith("FREEZE_NOTI|")) {
                            val parts = text.split("|")
                            if (parts.size >= 3) {
                                val orderVisId = parts[1]
                                val creatorPhone = parts[2]

                                val frozenId = OrderDisplayId.fromLegacyEventToken(orderVisId)
                                val displayMsg = if (currentUserPhoneGlobal == creatorPhone) {
                                    "❌ သင့် $frozenId ဖျက်သိမ်းလိုက်ပါပြီ။"
                                } else {
                                    "❌ $frozenId ဖျက်သိမ်းလိုက်ပါပြီ။"
                                }
                                showBanner(displayMsg, false)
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

                            showBanner("💬 $senderName: $displayMsg", true, isChat = true)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GlobalChatListener", "Appwrite Realtime Error: ${e.message}")
        }
    }

    private fun showBanner(message: String, playSound: Boolean, isChat: Boolean = false) {
        if (currentUserRoleGlobal.equals("Customer", ignoreCase = true) && !isChat) return
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        val event = SharedBannerEvent(
            id = nextSharedBannerId.getAndIncrement(),
            epoch = epoch,
            message = trimmed,
            isChat = isChat,
            expiresAtElapsedMs = SystemClock.elapsedRealtime() + com.christayza.pickuptaxi.utils.AppBannerDurations.VISIBLE_MS
        )
        _bannerEvents.tryEmit(event)
        CoroutineScope(Dispatchers.Main + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            if (!SessionEventGate.isCurrent(epoch)) return@launch
            currentBannerEpoch.value = epoch
            currentBannerIsChat.value = isChat
            shouldPlaySound.value = playSound
            currentBannerMessage.value = trimmed
            delay(com.christayza.pickuptaxi.utils.AppBannerDurations.VISIBLE_MS)
            if (SessionEventGate.isCurrent(epoch) && currentBannerMessage.value == trimmed) {
                currentBannerMessage.value = null
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun clearBanners() {
        _bannerEvents.resetReplayCache()
        currentBannerMessage.value = null
        currentBannerEpoch.value = ""
        currentBannerIsChat.value = false
    }

    /**
     * Routes a service-originated order message through the exact same Compose
     * banner state used by real accepted orders. Presentation therefore stays
     * owned by BannerOverlay instead of a second WindowManager implementation.
     */
    fun showNormalOrderBanner(message: String, playSound: Boolean = false) {
        if (message.isBlank()) return
        showBanner(message, playSound)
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
