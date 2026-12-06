package com.chris.mingalarpar.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.taxi.core.models.ChatMessage
import com.chris.mingalarpar.repository.ChatRepository
import com.chris.mingalarpar.utils.AppwriteClient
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
import com.chris.mingalarpar.feature.chat.*
import com.chris.mingalarpar.utils.SessionEventGate
import com.chris.mingalarpar.utils.AppSyncCoordinator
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
    @Volatile private var cachedOrdersById: Map<String, com.taxi.core.models.RideOrder> = emptyMap()

    fun clearSession() {
        feedJobs.forEach { it.cancel() }; feedJobs.clear()
        _allMessages.value = emptyList(); _adminMessages.value = emptyList()
        _privateMessages.value = emptyMap(); _supportMessages.value = emptyMap(); _unreadCount.value = 0
        currentUserId = ""; currentUserRole = ""; currentUserPhone = ""; initializedEpoch = ""
        activePrivateChannels = emptyList()
        cachedOrdersById = emptyMap()
    }

    fun initialize(userId: String, role: String, phone: String) {
        val stamp = SessionEventGate.snapshot()
        if (stamp == null || stamp.phone != phone.trim() || stamp.userId != userId.trim()) {
            clearSession()
            return
        }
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

        if (!role.equals("Customer", ignoreCase = true)) {
            feedJobs += viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                repository.getMessagesFlow("group_chat") { cat, chan, newMsg ->
                    triggerNotification(cat, chan, newMsg)
                }.collect { _allMessages.value = it }
            }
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

    fun updateCachedOrders(orders: List<com.taxi.core.models.RideOrder>) {
        cachedOrdersById = orders.associateBy { it.id }
    }

    private fun triggerNotification(category: String, channelId: String, msg: ChatMessage) {
        val notificationEpoch = initializedEpoch
        val normalizedType = msg.type.trim().lowercase()
        val isBell = normalizedType == "chat_bell"
        val isAdminConnectRequest = normalizedType == "admin_connect_request"
        val isCustomerMode = currentUserRole.equals("Customer", ignoreCase = true)
        if (isCustomerMode && category !in setOf("private_messages", "support_chats")) return
        if (!SessionEventGate.isCurrent(initializedEpoch) || msg.senderId == currentUserId || currentUserId.isEmpty()) return
        // An emergency is not a staff reply/read receipt.
        if (category == "support_chats" && normalizedType == "sos") {
            if (ChatReadPolicy.isStaff(currentUserRole)) _incomingNotification.tryEmit(msg.copy(
                message = msg.text.ifBlank { msg.message }.ifBlank { "🆘 SOS အသိပေးချက်" }
            ))
            return
        }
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
                val cachedOrder = cachedOrdersById[channelId]
                val isEscalatedChannelNow = currentIsStaff &&
                    _privateMessages.value[channelId].orEmpty().any {
                        it.type.trim().equals("admin_connect_request", ignoreCase = true)
                    }
                if (cachedOrder != null) {
                    if (isCustomerMode) {
                        if (normalizedType == "customer_contact_required_warning") return
                        if (!isBell && (msg.senderId == "system" || msg.senderRole.equals("System", ignoreCase = true))) return
                        val ownsOrder = cachedOrder.createdBy.trim() == currentUserPhone.trim() ||
                            (currentUserId.isNotBlank() && cachedOrder.creatorId.trim() == currentUserId.trim())
                        if (ownsOrder && !com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.cancelled(cachedOrder.status)) {
                            val modifiedMsg = msg.copy(
                                message = "[Private-${channelId}] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "စာတစ်စောင်ရောက်ရှိနေပါသည်။"}"
                            )
                            _incomingNotification.tryEmit(modifiedMsg)
                            if (!isBell) _unreadCount.value += 1
                        }
                        return
                    }
                    val shouldNotifyCached = com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.allow(
                        status = cachedOrder.status,
                        frozen = cachedOrder.iceOrder,
                        type = msg.type,
                        phone = currentUserPhone,
                        driverPhone = cachedOrder.acceptedBy,
                        creatorPhone = cachedOrder.createdBy,
                        customerPhone = cachedOrder.customerPhone,
                        transferCreatorPhone = cachedOrder.transferCreatorPhone,
                        transferDriverPhone = cachedOrder.transferDriverPhone,
                        role = if (isEscalatedChannelNow) currentUserRole else "",
                        userId = currentUserId,
                        creatorId = cachedOrder.creatorId,
                        driverId = cachedOrder.acceptedById
                    )
                    if (shouldNotifyCached) {
                        val notificationType = com.chris.mingalarpar.utils.TripLifecycleAudioPolicy.forRecipient(
                            msg.type, currentUserId, currentUserPhone,
                            cachedOrder.acceptedById, cachedOrder.acceptedBy
                        )
                        val modifiedMsg = msg.copy(
                            type = notificationType,
                            message = "[Private-${channelId}] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "စာတစ်စောင်ရောက်ရှိနေပါသည်။"}"
                        )
                        _incomingNotification.tryEmit(modifiedMsg)
                        if (!isBell) _unreadCount.value += 1
                    }
                    return
                }
                if (activePrivateChannels.isNotEmpty() && channelId !in activePrivateChannels && !isEscalatedChannelNow) {
                    return
                }
                viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                    try {
                        if (isCustomerMode) {
                            if (normalizedType == "customer_contact_required_warning") return@launch
                            if (!isBell && (msg.senderId == "system" || msg.senderRole.equals("System", ignoreCase = true))) return@launch
                            val state = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                                action = "CUSTOMER_DRIVER_TRACKING",
                                payload = org.json.JSONObject()
                                    .put("orderId", channelId)
                                    .put("includeRoute", false)
                                    .put("includeDriverInfo", false),
                                expectedSessionEpoch = notificationEpoch
                            )
                            if (!SessionEventGate.isCurrent(notificationEpoch)) return@launch
                            if (!isBell && ChatReadState.isRead(currentUserPhone, category, channelId, msg, false)) return@launch
                            val allowed = state.optString("orderId") == channelId &&
                                !com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.cancelled(state.optString("status"))
                            if (allowed) {
                                val modifiedMsg = msg.copy(
                                    message = "[Private-${channelId}] ${msg.senderName}: ${if (msg.text.isNotEmpty()) msg.text else "စာတစ်စောင်ရောက်ရှိနေပါသည်။"}"
                                )
                                _incomingNotification.tryEmit(modifiedMsg)
                                if (!isBell) _unreadCount.value += 1
                            }
                            return@launch
                        }

                        val order = AppwriteClient.databases.getDocument(
                            AppwriteClient.DATABASE_ID,
                            AppwriteClient.COL_ORDERS,
                            channelId
                        )
                        val customerPhone = order.data["customerPhone"] as? String ?: ""
                        val creatorPhone = order.data["createdBy"] as? String ?: ""
                        val driverPhone = order.data["acceptedBy"] as? String ?: ""
                        val transferCreatorPhone = order.data["transferCreatorPhone"] as? String ?: ""
                        val transferDriverPhone = order.data["transferDriverPhone"] as? String ?: ""
                        val creatorId = order.data["creatorId"] as? String ?: ""
                        val driverId = order.data["acceptedById"] as? String ?: ""

                        if (!SessionEventGate.isCurrent(notificationEpoch)) return@launch
                        if (!isBell && ChatReadState.isRead(currentUserPhone, category, channelId, msg, ChatReadPolicy.isStaff(currentUserRole))) return@launch
                        val isEscalatedChannel = currentIsStaff &&
                            _privateMessages.value[channelId].orEmpty().any {
                                it.type.trim().equals("admin_connect_request", ignoreCase = true)
                            }
                        // The persisted private-chat event remains shared history, but the
                        // customer-contacting alert itself belongs only to the OrderCreator.
                        val shouldNotifyCurrentAccount = com.chris.mingalarpar.utils.PrivateOrderNotificationPolicy.allow(
                            status = order.data["status"]?.toString().orEmpty(),
                            frozen = order.data["iceOrder"] == true,
                            type = msg.type,
                            phone = currentUserPhone,
                            driverPhone = driverPhone,
                            creatorPhone = creatorPhone,
                            customerPhone = customerPhone,
                            transferCreatorPhone = transferCreatorPhone,
                            transferDriverPhone = transferDriverPhone,
                            role = if (isEscalatedChannel) currentUserRole else "",
                            userId = currentUserId,
                            creatorId = creatorId,
                            driverId = driverId
                        )
                        if (shouldNotifyCurrentAccount) {
                            val notificationType = com.chris.mingalarpar.utils.TripLifecycleAudioPolicy.forRecipient(
                                msg.type, currentUserId, currentUserPhone,
                                driverId, driverPhone)
                            val modifiedMsg = msg.copy(
                                type = notificationType,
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
