package com.christayza.pickuptaxi.utils

import com.taxi.core.core.domain.AccountRole
import com.taxi.core.core.notification.NotificationIdentity
import com.taxi.core.core.notification.NotificationRoutingPolicy
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.content.Context
import android.net.Uri
import android.util.Log
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import com.taxi.core.utils.CustomerNotificationScope

/**
 *
 * Keeps an in-app notification history for the currently signed-in account.
 * Remote system notifications are loaded from ChatMessage/system_notifications;
 * FCM data messages are mirrored into a small local history so a notification
 * remains visible after the Android notification has been dismissed.
 *
 * Read state is intentionally per signed-in account and per device. A global
 * ChatMessage.isRead flag cannot be used because one global notice is read by
 * many different users independently.
 */
data class AppNotificationItem(
    val id: String,
    val title: String,
    val body: String,
    val timestamp: Long,
    val isRead: Boolean = false,
    val route: String = "",
    val orderId: String = "",
    val requestId: String = "",
    val groupKey: String = id,
    val source: String = "remote",
    val driverLocationUrl: String = "",
    val chatCategory: String = "",
    val chatChannelId: String = "",
    val chatDocumentId: String = "",
    val chatCustomId: String = "",
    val chatTimestamp: Long = 0L,
    val chatMessageType: String = "",
    val customerRelevant: Boolean = false
)

object AppNotificationCenter {
    private const val TAG = "AppNotificationCenter"
    private const val PREFS_NAME = "CallMeTaxiNotificationCenterV22"
    private const val LOCAL_PUSH_KEY = "local_push_history"
    private const val MAX_LOCAL_ITEMS = 200
    private const val MAX_REMOTE_ITEMS = 500

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
    private val syncObserverStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val _items = MutableStateFlow<List<AppNotificationItem>>(emptyList())
    val items = _items.asStateFlow()

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount = _unreadCount.asStateFlow()

    private var appContext: Context? = null
    private var currentUserId = ""
    private var currentPhone = ""
    private var currentRole = ""
    private var accountKey = ""
    private var sessionGeneration = 0L
    private var remoteItems: List<AppNotificationItem> = emptyList()
    private var localItems: List<AppNotificationItem> = emptyList()
    private var customerOwnedOrderIds: Set<String> = emptySet()

    @Synchronized
    fun updateCustomerOrderScope(phone: String, orderIds: Set<String>) {
        val owner = SessionEventGate.snapshot() ?: return
        if (owner.phone != phone || currentPhone != phone || !currentRole.equals("Customer", ignoreCase = true)) return
        customerOwnedOrderIds = orderIds
        scope.launch { loadLocalItems() }
    }

    @Synchronized
    fun start(context: Context, userId: String, phone: String, role: String) {
        val owner = SessionEventGate.snapshot() ?: return
        if (owner.phone != phone) return
        val normalizedUserId = userId.trim()
        val normalizedPhone = phone.trim()
        val normalizedRole = role.trim()
        val newKey = (normalizedUserId.ifBlank { normalizedPhone }).ifBlank { "anonymous" }

        appContext = context.applicationContext
        val roleChanged = !currentRole.equals(normalizedRole, ignoreCase = true)
        currentUserId = normalizedUserId
        currentPhone = normalizedPhone
        currentRole = normalizedRole

        if (normalizedPhone.isBlank() && normalizedUserId.isBlank()) {
            stop(clearItems = true)
            return
        }

        val identityChanged = accountKey != newKey || roleChanged
        accountKey = newKey
        sessionGeneration += 1L

        ensureSyncObserver()

        if (identityChanged) {
            customerOwnedOrderIds = emptySet()
            remoteItems = emptyList()
            localItems = emptyList()
            publishItems()
        }
        scope.launch {
            loadLocalItems()
            loadRemoteItems()
        }
    }

    private fun ensureSyncObserver() {
        if (!syncObserverStarted.compareAndSet(false, true)) return
        scope.launch {
            var lastVersion = AppSyncCoordinator.refreshVersion.value
            AppSyncCoordinator.refreshVersion.collect { version ->
                if (version != lastVersion) {
                    lastVersion = version
                    if (accountKey.isNotBlank() && SessionEventGate.isActive()) {
                        loadLocalItems()
                        loadRemoteItems()
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop(clearItems: Boolean = true) {
        sessionGeneration += 1L
        currentUserId = ""
        currentPhone = ""
        currentRole = ""
        customerOwnedOrderIds = emptySet()
        accountKey = ""
        remoteItems = emptyList()
        localItems = emptyList()
        if (clearItems) publishItems()
    }

    fun refresh() {
        if (accountKey.isBlank()) return
        scope.launch {
            loadLocalItems()
            loadRemoteItems()
        }
    }

    fun markRead(notificationId: String) {
        if (notificationId.isBlank()) return
        val prefs = prefs() ?: return
        val item = _items.value.firstOrNull { it.id == notificationId } ?: return
        val token = readToken(item)
        val set = readIds().toMutableSet()
        if (set.add(token)) {
            prefs.edit().putStringSet(readKey(), set).apply()
            publishItems()
        }
    }

    fun markAllRead() {
        val prefs = prefs() ?: return
        val tokens = _items.value.mapTo(mutableSetOf(), ::readToken)
        if (tokens.isEmpty()) return
        val set = readIds().toMutableSet().apply { addAll(tokens) }
        prefs.edit().putStringSet(readKey(), set).apply()
        publishItems()
    }

    /** Called by FcmService for every delivered data message that is relevant. */
    fun recordPush(
        context: Context,
        data: Map<String, String>,
        title: String,
        body: String
    ) {
        val owner = SessionEventGate.snapshot() ?: return
        val app = context.applicationContext
        val action = data["action"].orEmpty()
        val eventId = data["eventId"].orEmpty()
        val orderId = data["orderId"].orEmpty()
        val requestId = data["requestId"].orEmpty()
        val timestamp = System.currentTimeMillis()
        val stablePart = eventId.ifBlank {
            "${action}|${orderId}|${requestId}|${title}|${body}".hashCode().toString()
        }
        val id = "push_$stablePart"

        synchronized(this) {
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = runCatching {
                JSONArray(prefs.getString(LOCAL_PUSH_KEY, "[]") ?: "[]")
            }.getOrElse { JSONArray() }

            val retained = mutableListOf<JSONObject>()
            for (index in 0 until existing.length()) {
                val obj = existing.optJSONObject(index) ?: continue
                if (obj.optString("id") != id) retained += obj
            }
            if (!SessionEventGate.isCurrent(owner.epoch)) return
            val ownerPhone = owner.phone
            val item = JSONObject()
                .put("id", id)
                .put("title", title)
                .put("body", body)
                .put("timestamp", timestamp)
                .put("action", action)
                .put("orderId", orderId)
                .put("requestId", requestId)
                .put("ownerPhone", ownerPhone)
                .put("chatCategory", data["chatCategory"].orEmpty())
                .put("chatChannelId", data["chatChannelId"].orEmpty())
                .put("chatDocumentId", data["chatDocumentId"].orEmpty())
                .put("chatCustomId", data["chatCustomId"].orEmpty())
                .put("chatTimestamp", data["chatTimestamp"]?.toLongOrNull() ?: 0L)
                .put("chatMessageType", data["chatMessageType"].orEmpty())
                .put("creatorPhone", data["creatorPhone"].orEmpty())
                .put("creatorId", data["creatorId"].orEmpty())
                .put("acceptedPhone", data["acceptedPhone"].orEmpty())
                .put("acceptedId", data["acceptedId"].orEmpty())
                .put("displayOrderId", data["displayOrderId"].orEmpty())
                .put("dispatchType", data["dispatchType"].orEmpty())
            retained.add(0, item)

            val output = JSONArray()
            retained.take(MAX_LOCAL_ITEMS).forEach { output.put(it) }
            prefs.edit().putString(LOCAL_PUSH_KEY, output.toString()).apply()
        }

        if (appContext != null) {
            scope.launch { loadLocalItems() }
        }
    }

    private suspend fun loadRemoteItems() {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        if (accountKey.isBlank()) return
        try {
            val result = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_CHATS,
                queries = listOf(
                    Query.equal("chatCategory", "system_notifications"),
                    Query.orderDesc("timestamp"),
                    Query.limit(MAX_REMOTE_ITEMS)
                )
            )
            val loaded = result.documents.mapNotNull { document ->
                val payload = document.data.toMutableMap()
                payload["\$id"] = document.id
                runCatching { parseRemote(payload)?.copy(customerRelevant = currentRole.equals("Customer", ignoreCase = true)) }.getOrNull()
            }
            synchronized(this) {
                if (!SessionEventGate.isCurrent(epoch)) return
                remoteItems = loaded
                publishItems()
            }
        } catch (error: Exception) {
            Log.w(TAG, "Could not load remote notifications", error)
        }
    }

    /**
     * Existing AppNavigatorEffects owns the only foreground ChatMessage realtime
     * subscription. Feeding its payload here avoids a second websocket listener
     * racing with Compose state during accept/start operations.
     */
    fun recordRemotePayload(payload: Map<String, Any>) {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        if (accountKey.isBlank()) return
        scope.launch {
            val parsed = runCatching { parseRemote(payload)?.copy(customerRelevant = currentRole.equals("Customer", ignoreCase = true)) }.getOrNull() ?: return@launch
            synchronized(this@AppNotificationCenter) {
                if (!SessionEventGate.isCurrent(epoch)) return@launch
                remoteItems = (listOf(parsed) + remoteItems.filterNot { it.id == parsed.id })
                    .take(MAX_REMOTE_ITEMS)
                publishItems()
            }
        }
    }

    private const val TEST_ORDER_PREFS = "CallMeTaxiGlobalTestOrderNotificationV1"
    private const val TEST_ORDER_HISTORY_KEY = "accepted_history"
    private const val TEST_ORDER_HISTORY_MAX = 50
    private const val TEST_ORDER_HISTORY_TTL_MS = 7L * 24L * 60L * 60L * 1_000L

    fun recordPersistentTestOrderAccepted(
        context: Context,
        payload: Map<String, String>
    ) {
        if (!SessionEventGate.isActive()) return
        if (payload["testDisclosure"] != "TEST") return
        val eventId = payload["eventId"].orEmpty()
        val displayId = payload["displayId"].orEmpty()
        val acceptedUserId = payload["acceptedUserId"].orEmpty()
        val locationLink = validatedTestGoogleMapsLink(payload["locationLink"].orEmpty())
        val latitude = payload["latitude"]?.toDoubleOrNull()
        val longitude = payload["longitude"]?.toDoubleOrNull()
        if (!eventId.startsWith("test-order-")) return
        if (!displayId.matches(Regex("""App-M\d{3}"""))) return
        if (!acceptedUserId.matches(Regex("""\d{4}"""))) return
        val coordinatesPresent =
            latitude != null &&
                longitude != null &&
                latitude in -90.0..90.0 &&
                longitude in -180.0..180.0 &&
                (latitude != 0.0 || longitude != 0.0)
        if (locationLink == null && !coordinatesPresent) return

        val timestamp = payload["timestamp"]?.toLongOrNull()
            ?.takeIf { it > 0L }
            ?: System.currentTimeMillis()
        val stored = JSONObject()
            .put("eventId", eventId)
            .put("displayId", displayId)
            .put("acceptedUserId", acceptedUserId)
            .put("acceptedName", payload["acceptedName"].orEmpty())
            .put("acceptedPhone", payload["acceptedPhone"].orEmpty())
            .put("timestamp", timestamp)
        if (locationLink != null) {
            stored.put("locationLink", locationLink)
        }
        if (coordinatesPresent) {
            stored
                .put("latitude", latitude)
                .put("longitude", longitude)
        }
        val prefs = context.applicationContext.getSharedPreferences(
            TEST_ORDER_PREFS,
            Context.MODE_PRIVATE
        )
        val existing = runCatching {
            JSONArray(prefs.getString(TEST_ORDER_HISTORY_KEY, "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val output = JSONArray().put(stored)
        val seen = mutableSetOf(eventId)
        for (index in 0 until existing.length()) {
            val item = existing.optJSONObject(index) ?: continue
            val id = item.optString("eventId")
            val at = item.optLong("timestamp", 0L)
            if (id.isBlank() || id in seen) continue
            if (System.currentTimeMillis() - at > TEST_ORDER_HISTORY_TTL_MS) continue
            seen += id
            output.put(item)
            if (output.length() >= TEST_ORDER_HISTORY_MAX) break
        }
        prefs.edit().putString(TEST_ORDER_HISTORY_KEY, output.toString()).apply()

        scope.launch {
            synchronized(this@AppNotificationCenter) {
                localItems = (loadPersistentTestOrderItems(context.applicationContext) + localItems)
                    .distinctBy { it.id }
                    .take(MAX_REMOTE_ITEMS)
                publishItems()
            }
        }
    }

    private fun loadPersistentTestOrderItems(
        context: Context? = appContext
    ): List<AppNotificationItem> {
        val safeContext = context ?: return emptyList()
        val prefs = safeContext.getSharedPreferences(TEST_ORDER_PREFS, Context.MODE_PRIVATE)
        val array = runCatching {
            JSONArray(prefs.getString(TEST_ORDER_HISTORY_KEY, "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val now = System.currentTimeMillis()
        val items = mutableListOf<AppNotificationItem>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val eventId = item.optString("eventId")
            val displayId = item.optString("displayId")
            val acceptedUserId = item.optString("acceptedUserId")
            val locationLink = validatedTestGoogleMapsLink(item.optString("locationLink"))
            val latitude = item.optDouble("latitude", Double.NaN)
            val longitude = item.optDouble("longitude", Double.NaN)
            val timestamp = item.optLong("timestamp", 0L)
            if (!eventId.startsWith("test-order-")) continue
            if (!displayId.matches(Regex("""App-M\d{3}"""))) continue
            if (!acceptedUserId.matches(Regex("""\d{4}"""))) continue
            // Fake Order accepter IDs are presentation-only. Even when the entered
            // digits equal a real account ID, the system worker—not that account—is
            // the winner, so every recipient keeps the accepted history record.
            val coordinatesPresent =
                latitude.isFinite() &&
                    longitude.isFinite() &&
                    latitude in -90.0..90.0 &&
                    longitude in -180.0..180.0 &&
                    (latitude != 0.0 || longitude != 0.0)
            if (locationLink == null && !coordinatesPresent) continue
            if (timestamp <= 0L || now - timestamp > TEST_ORDER_HISTORY_TTL_MS) continue
            items += AppNotificationItem(
                id = eventId,
                title = "Order ID $displayId ကို user ID $acceptedUserId က လက်ခံလိုက်ပါပြီ",
                body = "",
                timestamp = timestamp,
                route = homeRouteForRole(currentRole),
                orderId = eventId,
                groupKey = "test_order_accept:$eventId",
                source = "test_order_v1",
                driverLocationUrl = locationLink
                    ?: "https://www.google.com/maps/search/?api=1&query=$latitude,$longitude"
            )
        }
        return items.sortedByDescending { it.timestamp }
    }

    private fun validatedTestGoogleMapsLink(value: String): String? {
        val link = value.trim()
        if (link.length !in 8..1_000) return null
        val uri = runCatching { Uri.parse(link) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host.orEmpty().lowercase().trimEnd('.')
        val path = uri.path.orEmpty()
        val allowed = host == "maps.app.goo.gl" ||
            (host == "goo.gl" && path.startsWith("/maps")) ||
            host == "maps.google.com" ||
            ((host == "google.com" || host.endsWith(".google.com")) &&
                path.startsWith("/maps")) ||
            (Regex("""(?:^|\.)google\.[a-z]{2,3}(?:\.[a-z]{2})?$""").matches(host) &&
                path.startsWith("/maps"))
        return link.takeIf { allowed }
    }

    private fun parseRemote(payload: Map<String, Any>): AppNotificationItem? {
        val category = payload["chatCategory"]?.toString().orEmpty()
        if (category != "system_notifications") return null

        val id = payload["\$id"]?.toString().orEmpty()
            .ifBlank { payload["customId"]?.toString().orEmpty() }
            .ifBlank { "remote_${payload.hashCode()}" }
        val channelId = payload["channelId"]?.toString().orEmpty()
        val text = payload["text"]?.toString().orEmpty()
            .ifBlank { payload["message"]?.toString().orEmpty() }
        val type = payload["type"]?.toString().orEmpty()
        val timestamp = (payload["timestamp"] as? Number)?.toLong() ?: System.currentTimeMillis()
        val homeRoute = homeRouteForRole(currentRole)
        val staff = isStaff(currentRole)

        if (currentRole.equals("Customer", ignoreCase = true)) {
            val customerOwnRemoteOrder = CustomerNotificationScope.remoteRelevant(
                text, channelId, currentPhone, currentUserId
            )
            if (!customerOwnRemoteOrder) return null
        }

        if (text.startsWith("ADMIN_CHAT_REQ|")) {
            return parseAdminChatRequest(
                id = id,
                text = text,
                timestamp = timestamp,
                role = currentRole
            )
        }

        if (text.startsWith("ACCEPT_NOTI_V4|")) {
            val parts = text.split("|")
            if (parts.size < 6) return null
            val displayId = parts[1]
            val acceptedUserId = parts[2]
            val acceptedPhone = parts[3]
            val orderId = parts[4]
            val creatorPhone = parts[5]
            if (currentUserId == acceptedUserId || currentPhone == acceptedPhone) return null
            val route = when {
                currentPhone == creatorPhone -> "CUSTOMER_ORDERS_SCREEN"
                staff -> "ADMIN_HISTORY_ORDERS"
                else -> homeRoute
            }
            val driverLocationUrl = run {
                val locationParts = text.split("|")
                val lat = locationParts.getOrNull(6)?.toDoubleOrNull()
                val lng = locationParts.getOrNull(7)?.toDoubleOrNull()
                if (
                    lat != null &&
                    lng != null &&
                    lat in -90.0..90.0 &&
                    lng in -180.0..180.0 &&
                    (lat != 0.0 || lng != 0.0)
                ) {
                    "https://www.google.com/maps/search/?api=1&query=$lat,$lng"
                } else ""
            }
            return AppNotificationItem(
                id = id,
                title = "Order ID ${OrderDisplayId.fromLegacyEventToken(displayId)} ကို user ID $acceptedUserId က လက်ခံလိုက်ပါပြီ",
                body = "",
                timestamp = timestamp,
                route = route,
                orderId = orderId,
                groupKey = "order_accept:$orderId",
                source = "appwrite",
                driverLocationUrl = driverLocationUrl
)
        }

        if (text.startsWith("ACCEPT_NOTI_V3|")) {
            val parts = text.split("|")
            if (parts.size < 4) return null
            val displayId = parts[1]
            val acceptedUserId = parts[2]
            val acceptedPhone = parts[3]
            if (currentUserId == acceptedUserId || currentPhone == acceptedPhone) return null
            return AppNotificationItem(
                id = id,
                title = "Order ကောက်ယူပြီးပါပြီ",
                body = "${OrderDisplayId.fromLegacyEventToken(displayId)} ကို User ID $acceptedUserId မှ ကောက်ယူသွားပါပြီ။",
                timestamp = timestamp,
                route = homeRoute,
                groupKey = "order_accept:$displayId",
                source = "appwrite"
            )
        }

        if (text.startsWith("FREEZE_NOTI|")) {
            val parts = text.split("|")
            if (parts.size < 3) return null
            val displayId = parts[1]
            val creatorPhone = parts[2]
            return AppNotificationItem(
                id = id,
                title = "Order ဖျက်သိမ်းလိုက်ပါပြီ",
                body = if (currentPhone == creatorPhone) {
                    "သင့် ${OrderDisplayId.fromLegacyEventToken(displayId)} ဖျက်သိမ်းလိုက်ပါပြီ။"
                } else {
                    "${OrderDisplayId.fromLegacyEventToken(displayId)} ဖျက်သိမ်းလိုက်ပါပြီ။"
                },
                timestamp = timestamp,
                route = if (currentPhone == creatorPhone) "CUSTOMER_ORDERS_SCREEN" else if (staff) "ICE_ORDERS" else homeRoute,
                groupKey = "order_frozen:$displayId",
                source = "appwrite"
            )
        }

        if (text.startsWith("CANCEL_NOTI|")) {
            val parts = text.split("|")
            if (parts.size < 4) return null
            val displayId = parts[1]
            val cancelerName = parts[2]
            val driverPhone = parts[3]
            if (!staff && currentPhone != driverPhone) return null
            return AppNotificationItem(
                id = id,
                title = "Order ပယ်ဖျက်လိုက်ပါပြီ",
                body = "${OrderDisplayId.fromLegacyEventToken(displayId)} ကို $cancelerName မှ ပယ်ဖျက်လိုက်ပါသည်။",
                timestamp = timestamp,
                route = if (staff) "ADMIN_HISTORY_ORDERS" else homeRoute,
                groupKey = "order_cancel:$displayId",
                source = "appwrite"
            )
        }

        val isDirect = channelId == currentPhone || channelId == currentUserId
        val isGlobalForStaff = channelId == "global" && staff
        if (!isDirect && !isGlobalForStaff) return null
        if (text.isBlank()) return null

        val route = when {
            type == "money_sound" -> "CASH_WALLET_SCREEN"
            text.contains("Register", ignoreCase = true) && staff -> manageUsersRouteForRole(currentRole)
            isGlobalForStaff -> "ADMIN_GROUP_CHAT"
            else -> "CHAT_SCREEN"
        }
        return AppNotificationItem(
            id = id,
            title = com.taxi.core.utils.AppVisibilityPolicy.publicSenderName(
                payload["senderName"]?.toString().orEmpty(),
                payload["senderRole"]?.toString().orEmpty()
            ).ifBlank { "Call Me Taxi အသိပေးချက်" },
            body = text,
            timestamp = timestamp,
            route = route,
            groupKey = "system:$id",
            source = "appwrite"
        )
    }

    private fun loadLocalItems() {
        val epoch = SessionEventGate.snapshot()?.epoch ?: return
        val generation = sessionGeneration
        val prefs = prefs() ?: return
        val array = runCatching {
            JSONArray(prefs.getString(LOCAL_PUSH_KEY, "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val parsed = mutableListOf<AppNotificationItem>()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            parseLocalPush(obj)?.let(parsed::add)
        }
        synchronized(this) {
            if (!SessionEventGate.isCurrent(epoch) || generation != sessionGeneration) return
            localItems = (loadPersistentTestOrderItems() + parsed)
                .distinctBy { it.id }
                .take(MAX_REMOTE_ITEMS)
            publishItems()
        }
    }

    private fun parseLocalPush(obj: JSONObject): AppNotificationItem? {
        val id = obj.optString("id")
        if (id.isBlank()) return null
        val action = obj.optString("action")
        val title = obj.optString("title").ifBlank { "Call Me Taxi အသိပေးချက်" }
        val body = obj.optString("body").ifBlank { "အသိပေးချက်အသစ် ရောက်ရှိပါသည်။" }
        val orderId = obj.optString("orderId")
        val requestId = obj.optString("requestId")
        val ownerPhone = obj.optString("ownerPhone")
        val creatorPhone = obj.optString("creatorPhone")

        if (currentRole.equals("Customer", ignoreCase = true)) {
            if (!CustomerNotificationScope.localRelevant(
                    action, obj.optString("chatCategory"), ownerPhone, creatorPhone,
                    currentPhone, obj.optString("chatChannelId"), orderId in customerOwnedOrderIds
                )) return null
        }
        val acceptedPhone = obj.optString("acceptedPhone")
        val acceptedId = obj.optString("acceptedId")
        val timestamp = obj.optLong("timestamp", System.currentTimeMillis())
        val identity = NotificationIdentity(
            userId = currentUserId,
            phone = currentPhone,
            role = currentRole
        )

        // Never leak a previous signed-in account's local notification history.
        if (NotificationRoutingPolicy.shouldHidePreviousAccountItem(ownerPhone, identity)) return null
        if (action == "ORDER_ACCEPTED" && NotificationRoutingPolicy.shouldSuppressAcceptedForTaker(
                identity = identity,
                acceptedUserId = acceptedId,
                acceptedPhone = acceptedPhone
            )
        ) return null

        val chatCategory = obj.optString("chatCategory")
        val chatChannelId = obj.optString("chatChannelId")
        val chatMessageType = obj.optString("chatMessageType").trim().lowercase()
        val isAdminConnectReq = chatMessageType == "admin_connect_request"
        if (isAdminConnectReq && !isAdminEscalationStaff(currentRole)) return null

        val route = when {
            isAdminConnectReq && chatChannelId.isNotBlank() ->
                "PRIVATE_CHAT_SCREEN_WITH_ID/${encodeRouteSegment(chatChannelId)}"
            action == "CHAT_MESSAGE" && chatCategory == "private_messages" && chatChannelId.isNotBlank() ->
                "PRIVATE_CHAT_SCREEN_WITH_ID/${encodeRouteSegment(chatChannelId)}"
            action == "CHAT_MESSAGE" && chatCategory == "support_chats" && chatChannelId.isNotBlank() ->
                if (isStaff(currentRole)) "ADMIN_SUPPORT_CHAT_SCREEN/${encodeRouteSegment(chatChannelId)}" else "CHAT_SCREEN"
            else -> NotificationRoutingPolicy.localPushRoute(
                action = action,
                orderId = orderId,
                creatorPhone = creatorPhone,
                identity = identity
            )
        }
        val groupKey = when {
            isAdminConnectReq && chatChannelId.isNotBlank() -> "admin_chat_req:$chatChannelId"
            action == "ORDER_ACCEPTED" -> "order_accept:$orderId"
            action == "ORDER_FROZEN" -> "order_frozen:$orderId"
            action == "ORDER_CANCELLED" -> "order_cancel:$orderId"
            else -> "push:$id"
        }
        return AppNotificationItem(
            id = id,
            title = title,
            body = body,
            timestamp = timestamp,
            route = route,
            orderId = orderId,
            requestId = requestId,
            groupKey = groupKey,
            source = "fcm",
            chatCategory = chatCategory,
            chatChannelId = chatChannelId,
            chatDocumentId = obj.optString("chatDocumentId"),
            chatCustomId = obj.optString("chatCustomId"),
            chatTimestamp = obj.optLong("chatTimestamp", 0L),
            chatMessageType = chatMessageType,
            customerRelevant = currentRole.equals("Customer", ignoreCase = true)
        )
    }

    // Local notification badges follow known message receipts, without marking anything read on list-open.
    @Synchronized
    fun refreshChatReadState() { publishItems() }

    @Synchronized
    fun markChatChannelOpened(category: String, channelId: String) {
        val cleanCategory = category.trim()
        val cleanChannel = channelId.trim()
        if (cleanCategory.isBlank() || cleanChannel.isBlank() || accountKey.isBlank()) return
        val prefs = prefs() ?: return
        val now = System.currentTimeMillis()
        val editor = prefs.edit().putLong(channelOpenedKey(cleanCategory, cleanChannel), now)
        if (cleanCategory == "private_messages") {
            val set = readIds().toMutableSet()
            if (set.add("admin_chat_req:$cleanChannel")) {
                editor.putStringSet(readKey(), set)
            }
        }
        editor.apply()
        publishItems()
    }

    private fun chatWasRead(item: AppNotificationItem): Boolean {
        if (item.chatCategory.isBlank() || item.chatChannelId.isBlank()) return false
        if (isChatBellItem(item)) {
            val openedAt = channelOpenedAt(item.chatCategory, item.chatChannelId)
            return openedAt > 0L && item.timestamp <= openedAt
        }
        val message = com.taxi.core.models.ChatMessage(
            id = item.chatCustomId.ifBlank { item.chatDocumentId }, documentId = item.chatDocumentId,
            timestamp = item.chatTimestamp)
        return com.taxi.core.feature.chat.ChatReadState.isRead(currentPhone,
            item.chatCategory, item.chatChannelId, message, isStaff(currentRole))
    }

    internal fun isAdminEscalationStaff(role: String): Boolean =
        role.trim().lowercase().replace(" ", "").replace("_", "").replace("-", "") in
            setOf("admin", "superadmin", "monitor")

    internal fun encodeRouteSegment(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    internal fun parseAdminChatRequest(
        id: String,
        text: String,
        timestamp: Long,
        role: String
    ): AppNotificationItem? {
        if (!text.startsWith("ADMIN_CHAT_REQ|")) return null
        if (!isAdminEscalationStaff(role)) return null
        val parts = text.split("|")
        if (parts.size < 6) return null
        val orderId = parts[1].trim()
        if (orderId.isBlank()) return null
        val displayId = parts[2].trim().ifBlank { orderId.takeLast(8) }
        val requesterId = parts[3].trim()
        val requesterName = parts[4].trim().ifBlank { requesterId.ifBlank { "User" } }
        val requesterRole = parts[5].trim().ifBlank { "User" }
        return AppNotificationItem(
            id = id,
            title = "🔔 Admin ချိတ်ဆက်မှု ($displayId)",
            body = "$requesterName ($requesterRole) မှ Private Chat ($displayId) ထဲသို့ ဝင်ရောက်ဖြေရှင်းပေးရန် တောင်းဆိုထားပါသည်",
            timestamp = timestamp,
            route = "PRIVATE_CHAT_SCREEN_WITH_ID/${encodeRouteSegment(orderId)}",
            orderId = orderId,
            groupKey = "admin_chat_req:$orderId",
            source = "appwrite",
            chatMessageType = "admin_connect_request"
        )
    }

    internal fun isHiddenLifecyclePush(item: AppNotificationItem): Boolean {
        val text = "${item.title}\n${item.body}"
        return item.source != "appwrite" && (
            text.contains("ရောက်ရှိစောင့်ဆိုင်း") ||
            text.contains("ရောက်ရှိစောင့်ဆိုင်း") ||
            text.contains("စတင်ထွက်ခွာ") ||
            text.contains("ခရီးစဉ်ပြီးဆုံး") ||
            text.contains("Customer နှင့် ချိတ်ဆက်") ||
            text.contains("Customer နှင့် ချိတ်ဆက်")
        )
    }

    internal fun isChatBellItem(item: AppNotificationItem): Boolean =
        item.chatMessageType.trim().equals("chat_bell", ignoreCase = true) ||
            (item.source == "fcm" &&
                item.body.trim() == "Message တစ်ခုအသစ်ဝင်ရောက်နေပါပြီ" &&
                item.chatCategory in setOf("support_chats", "private_messages"))

    internal fun computePublishedNotifications(
        rawItems: List<AppNotificationItem>,
        isCustomer: Boolean,
        isReadLookup: (AppNotificationItem) -> Boolean
    ): List<AppNotificationItem> {
        val candidates = rawItems
            .filter { !isCustomer || it.customerRelevant }
            .filterNot(::isHiddenLifecyclePush)
            .map { item -> item.copy(isRead = isReadLookup(item)) }

        return candidates
            .groupBy { item -> item.groupKey.ifBlank { item.id } }
            .values
            .mapNotNull { group ->
                if (group.isEmpty()) return@mapNotNull null
                val acceptedGroup = group.any {
                    it.groupKey.startsWith("order_accept:") || it.id.startsWith("accepted_")
                }
                if (acceptedGroup) {
                    group.maxWithOrNull(
                        compareBy<AppNotificationItem> {
                            if (it.driverLocationUrl.isNotBlank()) 1 else 0
                        }.thenBy { it.timestamp }
                    )
                } else {
                    group.maxByOrNull { it.timestamp }
                }
            }
            .sortedByDescending { it.timestamp }
            .take(MAX_REMOTE_ITEMS)
    }

    @Synchronized
    private fun publishItems() {
        if (!SessionEventGate.isActive() || accountKey.isBlank()) {
            _items.value = emptyList()
            _unreadCount.value = 0
            return
        }
        val read = readIds()
        val merged = computePublishedNotifications(
            rawItems = remoteItems + localItems,
            isCustomer = currentRole.equals("Customer", ignoreCase = true),
            isReadLookup = { item -> readToken(item) in read || chatWasRead(item) }
        )

        _items.value = merged
        _unreadCount.value = merged.count { !it.isRead }
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readKey(): String = "read_${accountKey.hashCode()}"

    private fun channelOpenedKey(category: String, channelId: String): String =
        "opened_${accountKey.hashCode()}_${category.hashCode()}_${channelId.hashCode()}"

    private fun channelOpenedAt(category: String, channelId: String): Long =
        prefs()?.getLong(channelOpenedKey(category, channelId), 0L) ?: 0L

    private fun readToken(item: AppNotificationItem): String =
        item.groupKey.ifBlank { item.id }

    private fun readIds(): Set<String> =
        prefs()?.getStringSet(readKey(), emptySet())?.toSet().orEmpty()

    private fun isStaff(role: String): Boolean =
        AccountRole.fromWire(role).receivesStaffNotifications

    private fun manageUsersRouteForRole(role: String): String =
        AccountRole.fromWire(role).manageUsersRoute ?: "ADMIN_MANAGE_USERS"

    private fun homeRouteForRole(role: String): String =
        AccountRole.fromWire(role).homeRoute
}
