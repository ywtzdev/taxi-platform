package com.christayza.pickuptaxi.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.repository.ChatRepository
import com.christayza.pickuptaxi.utils.AppwriteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import com.christayza.pickuptaxi.feature.chat.*
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.taxi.core.feature.chat.ChatReadPolicy
import com.taxi.core.feature.chat.ChatReadCoordinator
import com.taxi.core.feature.chat.ChatReadState

class ChatViewModel(private val repository: ChatRepository = ChatRepository()) : ViewModel() {

    private val _allMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val allMessages = _allMessages.asStateFlow()

    private val _adminMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val adminMessages = _adminMessages.asStateFlow()

    private val _privateMessages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val privateMessages = _privateMessages.asStateFlow()

    private val _supportMessages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val supportMessages = _supportMessages.asStateFlow()

    private val _incomingNotification = MutableSharedFlow<ChatMessage>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val incomingNotification = _incomingNotification.asSharedFlow()

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount = _unreadCount.asStateFlow()

    private var currentUserId: String = ""
    private var currentUserRole: String = ""
    private var currentUserPhone: String = ""

    private val feedJobs = mutableListOf<Job>()
    private var initializedEpoch = ""

    private var activePrivateChannels: List<String> = emptyList()

    fun initialize(userId: String, role: String, phone: String) {
        val stamp = SessionEventGate.snapshot() ?: return
        if (currentUserId == userId && currentUserPhone == phone && currentUserRole == role && initializedEpoch == stamp.epoch) return
        feedJobs.forEach { it.cancel() }; feedJobs.clear()
        _allMessages.value = emptyList(); _adminMessages.value = emptyList()
        _privateMessages.value = emptyMap(); _supportMessages.value = emptyMap(); _unreadCount.value = 0
        initializedEpoch = stamp.epoch
        runCatching { ChatReadState.migrateLegacy(phone) }
            .onFailure { Log.e("ChatViewModel", "Read history import failed", it) }
        currentUserId = userId
        currentUserRole = role
        currentUserPhone = phone

        feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            repository.getMessagesFlow("group_chat") { cat, chan, newMsg ->
                triggerNotification(cat, chan, newMsg)
            }.collect { _allMessages.value = it }
        }
        // The Admin feed is consumed only by staff.
        // Preserve all staff roles recognized by the existing read policy.
        if (ChatReadPolicy.isStaff(role)) {
            feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                repository.getMessagesFlow("admin_group_chat") { cat, chan, newMsg ->
                    triggerNotification(cat, chan, newMsg)
                }.collect { _adminMessages.value = it }
            }
        }
        feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            repository.getGroupedMessagesFlow("private_messages", onNewMessage = { cat, chan, newMsg ->
                triggerNotification(cat, chan, newMsg)
            }).collect { _privateMessages.value = it }
        }
        feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            repository.getGroupedMessagesFlow("support_chats", onNewMessage = { cat, chan, newMsg ->
                triggerNotification(cat, chan, newMsg)
            }, onlyChannel = if (ChatReadPolicy.isStaff(role)) null else phone).collect { _supportMessages.value = it }
        }
        feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            combine(AppSyncCoordinator.isForeground, AppSyncCoordinator.refreshVersion, SessionEventGate.sessionEpoch)
                { fg, _, ep -> fg to ep }.collectLatest { (fg, ep) ->
                    if (ep != initializedEpoch) {
                        _allMessages.value = emptyList(); _adminMessages.value = emptyList()
                        _privateMessages.value = emptyMap(); _supportMessages.value = emptyMap(); _unreadCount.value = 0
                    } else if (fg) kotlinx.coroutines.withContext(Dispatchers.IO) { ChatReadCoordinator.flushPending() }
                }
        }
    }

    fun updateActivePrivateChannels(orderIds: List<String>) {
        activePrivateChannels = orderIds
    }

    private fun triggerNotification(category: String, channelId: String, msg: ChatMessage) {
        val notificationEpoch = initializedEpoch
        val normalizedType = msg.type.trim().lowercase()
        val isBell = normalizedType == "chat_bell"
        val isAdminConnectRequest = normalizedType == "admin_connect_request"
        if (currentUserRole.equals("Customer", ignoreCase = true) &&
            (category !in setOf("private_messages", "support_chats") ||
             msg.senderId == "system" || msg.senderRole.equals("System", ignoreCase = true))) return
        if (!SessionEventGate.isCurrent(initializedEpoch) || msg.senderId == currentUserId || currentUserId.isEmpty()) return
        if (!isBell && !isAdminConnectRequest &&
            ChatReadState.isRead(currentUserPhone, category, channelId, msg, ChatReadPolicy.isStaff(currentUserRole))) return

        fun isStaffRole(value: String): Boolean =
            value.replace(" ", "").replace("_", "").lowercase() in
                setOf("admin", "superadmin", "monitor", "moderator")

        val currentIsStaff = isStaffRole(currentUserRole)
        val senderIsStaff = ChatReadPolicy.isStaffSender(msg)

        when (category) {
            "group_chat" -> {
                val modifiedMsg = msg.copy(
                    message = "[Group] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "စာတစ်စောင်ပေးပို့ထားသည်"}"
                )
                _incomingNotification.tryEmit(modifiedMsg)
                if (!isBell) _unreadCount.value += 1
            }

            "admin_group_chat" -> {
                if (currentIsStaff) {
                    val modifiedMsg = msg.copy(
                        message = "[Admin Group] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "ဓာတ်ပုံ/အသံဖိုင်"}"
                    )
                    _incomingNotification.tryEmit(modifiedMsg)
                    if (!isBell) _unreadCount.value += 1
                }
            }

            "private_messages" -> {
                if (isAdminConnectRequest) {
                    if (currentIsStaff) {
                        val body = msg.text.ifBlank { msg.message.ifBlank { "Admin နှင့်ချိတ်ဆက်ရန် တောင်းဆိုထားပါသည်" } }
                        val modifiedMsg = msg.copy(message = "[Private-${channelId}] $body")
                        _incomingNotification.tryEmit(modifiedMsg)
                    }
                    return
                }
                viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                    try {
                        val order = AppwriteClient.databases.getDocument(
                            AppwriteClient.DATABASE_ID,
                            AppwriteClient.COL_ORDERS,
                            channelId
                        )

                        if (!SessionEventGate.isCurrent(notificationEpoch)) return@launch
                        if (!isBell && ChatReadState.isRead(currentUserPhone, category, channelId, msg, ChatReadPolicy.isStaff(currentUserRole))) return@launch
                        val shouldNotifyCurrentAccount = PrivateChatNotificationMatcher.shouldNotify(
                            messageType = msg.type,
                            currentPhone = currentUserPhone,
                            currentUserId = currentUserId,
                            isStaff = currentIsStaff,
                            orderData = order.data
                        )
                        if (shouldNotifyCurrentAccount) {
                            val modifiedMsg = msg.copy(
                                message = "[Private-${channelId}] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "စာတစ်စောင်ရောက်ရှိနေပါသည်။"}"
                            )
                            _incomingNotification.tryEmit(modifiedMsg)
                            if (!isBell) _unreadCount.value += 1
                        }
                    } catch (e: Exception) {
                        com.taxi.core.core.logging.AppLog.w("ChatViewModel", "Handled exception: " + e.javaClass.simpleName, e)
                    }
                }
            }

            "support_chats" -> {
                when {
                    // System support notices are private to the target user.
                    msg.senderId == "system" -> {
                        if (!currentIsStaff && channelId == currentUserPhone) {
                            val modifiedMsg = msg.copy(
                                message = "⚠️  System: ${if (msg.text.isNotEmpty()) msg.text else "အသိပေးချက်"}"
                            )
                            _incomingNotification.tryEmit(modifiedMsg)
                            if (!isBell) _unreadCount.value += 1
                        }
                    }

                    // Human staff replies are delivered to the target user. Staff-to-staff visibility
                    // is owned by the shared Support stream/Push fanout; it must not inflate
                    // customer-origin Support unread counters.
                    senderIsStaff -> {
                        if (!currentIsStaff && channelId == currentUserPhone) {
                            val modifiedMsg = msg.copy(
                                message = "[Support-${channelId}] Admin/Monitor: ${if (msg.text.isNotEmpty()) msg.text else "စာပြန်ထားပါသည်"}"
                            )
                            _incomingNotification.tryEmit(modifiedMsg)
                            if (!isBell) _unreadCount.value += 1
                        }
                    }

                    // User/Driver -> support: all staff roles receive it, sender is already excluded above.
                    else -> {
                        if (currentIsStaff) {
                            val modifiedMsg = msg.copy(
                                message = "[Support-${channelId}] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "Support သို့ ဆက်သွယ်လာပါသည်"}"
                            )
                            _incomingNotification.tryEmit(modifiedMsg)
                            if (!isBell) _unreadCount.value += 1
                        }
                    }
                }
            }
        }
    }

    fun sendMessage(category: String, channelId: String, msg: ChatMessage, onResult: (Boolean) -> Unit = {}) {
        repository.sendChatMessage(category, channelId, msg, onResult)
    }

    fun markAsRead(category: String, channelId: String = "") = Unit

    fun clearOldMessages() {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) { repository.clearOldMessages() }
    }
}

internal object PrivateChatNotificationMatcher {
    private val knownTenants = setOf("callme", "mingalarpar")

    fun stripTenant(value: String?): String {
        val trimmed = value.orEmpty().trim()
        val prefix = trimmed.substringBefore(':').lowercase()
        return if (prefix in knownTenants) trimmed.substringAfter(':').trim() else trimmed
    }

    fun shouldNotify(
        messageType: String,
        currentPhone: String,
        currentUserId: String,
        isStaff: Boolean,
        orderData: Map<String, Any?>
    ): Boolean {
        val normalizedType = messageType.trim().lowercase()
        if (normalizedType == "admin_connect_request") {
            return isStaff
        }
        val myPhone = stripTenant(currentPhone)
        val myUserId = stripTenant(currentUserId)

        val customerPhone = stripTenant(orderData["customerPhone"] as? String)
        val creatorPhone = stripTenant(orderData["createdBy"] as? String)
        val driverPhone = stripTenant(orderData["acceptedBy"] as? String)
        val transferCreatorPhone = stripTenant(orderData["transferCreatorPhone"] as? String)
        val transferDriverPhone = stripTenant(orderData["transferDriverPhone"] as? String)
        val creatorId = stripTenant(orderData["creatorId"] as? String)
        val acceptedById = stripTenant(orderData["acceptedById"] as? String)

        if (normalizedType == "customer_contacting") {
            val creatorPhoneMatch = myPhone.isNotBlank() &&
                (myPhone == creatorPhone || myPhone == transferCreatorPhone)
            val creatorIdMatch = myUserId.isNotBlank() && myUserId == creatorId
            return creatorPhoneMatch || creatorIdMatch
        }

        val phoneMatch = myPhone.isNotBlank() && myPhone in setOf(
            customerPhone,
            creatorPhone,
            driverPhone,
            transferCreatorPhone,
            transferDriverPhone
        )
        val idMatch = myUserId.isNotBlank() && myUserId in setOf(creatorId, acceptedById)
        return phoneMatch || idMatch
    }
}
