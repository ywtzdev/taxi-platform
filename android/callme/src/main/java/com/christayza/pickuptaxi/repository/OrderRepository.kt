package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.feature.orders.domain.OrderWalletPolicy

import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.core.logging.AppLog
import com.taxi.core.core.error.toUserMessage
import com.christayza.pickuptaxi.feature.orders.domain.AcceptOrderCommand
import com.christayza.pickuptaxi.feature.orders.domain.OrderActionResult
import com.christayza.pickuptaxi.feature.orders.domain.OrderMutationGateway
import com.taxi.core.core.domain.orderStatus

import android.util.Log
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.taxi.core.utils.OrderEventBus
import com.christayza.pickuptaxi.utils.PrivateChatSystemEventCoordinator
import io.appwrite.Query
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class OrderRepository : OrderMutationGateway {

    private val repoScope = AppCoroutineScopes.io
    // Status strings remain on the wire; decisions use the typed boundary.

    private fun mapToRideOrder(data: Map<String, Any>, docId: String): RideOrder =
        OrderDocumentMapper.fromWire(data, docId)

    suspend fun getOrderByIdExact(orderId: String): RideOrder? = withContext(Dispatchers.IO) {
        val exactId = orderId.trim()
        if (exactId.isEmpty()) return@withContext null
        runCatching {
            val document = AppwriteClient.databases.getDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ORDERS,
                documentId = exactId
            )
            mapToRideOrder(document.data, document.id)
        }.getOrNull()
    }

    // 🚀 FIXED: Update data safely based on Object Comparison, NOT Timestamp!
    private fun safeUpdate(
        data: Map<String, Any>,
        docId: String,
        currentOrders: ConcurrentHashMap<String, RideOrder>,
        onUpdated: () -> Unit
    ) {
        val newOrder = mapToRideOrder(data, docId)
        val existingOrder = currentOrders[docId]

        if (existingOrder != newOrder) {
            // Prevent backwards status update if it was already completed/cancelled
            if (existingOrder != null && existingOrder.orderStatus.isTerminal && !newOrder.orderStatus.isTerminal) {
                return
            }
            currentOrders[docId] = newOrder
            onUpdated()
        }
    }

    fun getOrdersFlow(): Flow<List<RideOrder>> = callbackFlow {
        val currentOrders = ConcurrentHashMap<String, RideOrder>()
        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_ORDERS}.documents"
        val snapshotMutex = Mutex()
        val subscriptionLock = Any()
        var realtimeSubscription: AppRealtimeHub.Subscription? = null
        var lastFullSnapshotAt = 0L
        var deltaCursor: String? = null

        fun emitData() {
            trySend(currentOrders.values.sortedByDescending { it.timestamp }).isSuccess
        }

        fun closeRealtime() {
            synchronized(subscriptionLock) {
                try { realtimeSubscription?.close() } catch (_: Exception) {}
                realtimeSubscription = null
            }
        }

        fun attachRealtime(force: Boolean): Boolean {
            if (!AppSyncCoordinator.isForeground.value) return false
            synchronized(subscriptionLock) {
                if (realtimeSubscription != null) {
                    if (!force) return true
                    try { realtimeSubscription?.close() } catch (_: Exception) {}
                    realtimeSubscription = null
                }

                return try {
                    realtimeSubscription = AppRealtimeHub.subscribe(channel) { event ->
                        @Suppress("UNCHECKED_CAST")
                        val data = event.payload as? Map<String, Any> ?: return@subscribe
                        val docId = data["\$id"] as? String ?: return@subscribe

                        when {
                            event.events.any { it.contains(".create") || it.contains(".update") } -> {
                                safeUpdate(data, docId, currentOrders, ::emitData)
                            }
                            event.events.any { it.contains(".delete") } -> {
                                currentOrders.remove(docId)
                                emitData()
                            }
                        }
                    }
                    com.christayza.pickuptaxi.TaxiApp.setSocketStatus(true)
                    true
                } catch (e: Exception) {
                    Log.e("OrderRepo", "Realtime attach failed", e)
                    com.christayza.pickuptaxi.TaxiApp.setSocketStatus(false)
                    false
                }
            }
        }

        suspend fun performFullSnapshot(): Boolean {
            return try {
                val twoDaysAgo = System.currentTimeMillis() - (48 * 60 * 60 * 1000L)
                val result = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    queries = listOf(
                        Query.greaterThan("timestamp", twoDaysAgo),
                        Query.orderDesc("timestamp"),
                        Query.limit(200)
                    )
                )

                val serverIds = result.documents.mapTo(HashSet()) { it.id }
                result.documents.forEach { doc ->
                    safeUpdate(doc.data, doc.id, currentOrders) {}
                }
                // A capped recent page does not prove that a missing active order was deleted.
                currentOrders.entries.removeIf { entry ->
                    entry.key !in serverIds && !OrderSnapshotRetention.keepMissing(
                        entry.value.orderStatus.isTerminal, entry.value.timestamp, twoDaysAgo)
                }
                emitData()

                // Server-owned cursor only. Realtime never advances it.
                deltaCursor = result.documents.mapNotNull { it.updatedAt }.maxOrNull()
                lastFullSnapshotAt = System.currentTimeMillis()
                true
            } catch (e: Exception) {
                Log.e("OrderRepo", "Full snapshot refresh failed", e)
                false
            }
        }

        suspend fun syncFullSnapshot(force: Boolean = false): Boolean = snapshotMutex.withLock {
            if (!AppSyncCoordinator.isForeground.value) return@withLock false
            if (!force &&
                currentOrders.isNotEmpty() &&
                System.currentTimeMillis() - lastFullSnapshotAt < 300_000L
            ) return@withLock true

            performFullSnapshot()
        }

        suspend fun syncRecoveryDelta(): Boolean = snapshotMutex.withLock {
            if (!AppSyncCoordinator.isForeground.value) return@withLock false

            val cursor = deltaCursor
            if (cursor.isNullOrBlank() || currentOrders.isEmpty()) {
                return@withLock performFullSnapshot()
            }
            val recoveryCursor: String = requireNotNull(cursor)

            return@withLock try {
                val result = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    queries = listOf(
                        Query.greaterThan("\$updatedAt", recoveryCursor),
                        Query.orderAsc("\$updatedAt"),
                        Query.limit(100)
                    )
                )

                if (result.documents.size >= 100) {
                    Log.i("OrderRepo", "Recovery delta reached cap; using bounded full snapshot")
                    return@withLock performFullSnapshot()
                }

                val twoDaysAgo = System.currentTimeMillis() - (48 * 60 * 60 * 1000L)
                var changed = false
                var newestCursor = recoveryCursor

                result.documents.forEach { doc ->
                    doc.updatedAt?.let { updatedAt ->
                        if (updatedAt > newestCursor) newestCursor = updatedAt
                    }
                    val timestamp = (doc.data["timestamp"] as? Number)?.toLong() ?: 0L

                    if (timestamp > twoDaysAgo || !mapToRideOrder(doc.data, doc.id).orderStatus.isTerminal) {
                        val before = currentOrders[doc.id]
                        safeUpdate(doc.data, doc.id, currentOrders) {}
                        if (currentOrders[doc.id] != before) changed = true
                    } else if (currentOrders.remove(doc.id) != null) {
                        changed = true
                    }
                }

                deltaCursor = newestCursor
                if (changed) emitData()
                true
            } catch (e: Exception) {
                Log.e("OrderRepo", "Recovery delta failed", e)
                false
            }
        }

        suspend fun connectAndSync(forceRealtime: Boolean, forceSnapshot: Boolean = false) {
            var retryDelay = 1_500L
            repeat(3) { attempt ->
                if (!AppSyncCoordinator.isForeground.value) return
                val attached = attachRealtime(force = forceRealtime || attempt > 0)
                val synced = if (forceSnapshot) {
                    syncFullSnapshot(force = true)
                } else {
                    syncRecoveryDelta()
                }
                if (attached && synced) return
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(6_000L)
            }
        }

        val singleRefreshJobs = ConcurrentHashMap<String, Job>()

        fun cancelSingleRefreshes() {
            singleRefreshJobs.values.forEach { it.cancel() }
            singleRefreshJobs.clear()
        }

        suspend fun refreshSingle(orderId: String) {
            if (!AppSyncCoordinator.isForeground.value || orderId.isBlank()) return
            for (attempt in 0..1) {
                if (!AppSyncCoordinator.isForeground.value) return
                if (attempt > 0) delay(1_200L)
                try {
                    val doc = AppwriteClient.databases.getDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ORDERS,
                        documentId = orderId
                    )
                    safeUpdate(doc.data, doc.id, currentOrders, ::emitData)
                    return
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    val msg = e.message.orEmpty()
                    if (msg.contains("not found", ignoreCase = true) || msg.contains("404")) {
                        currentOrders.remove(orderId)
                        emitData()
                        return
                    }
                    if (attempt == 0) {
                        Log.w("OrderRepo", "Single order refresh failed (retrying): $orderId", e)
                    } else {
                        Log.w("OrderRepo", "Single order refresh failed after retry: $orderId", e)
                    }
                }
            }
        }

        fun launchSingleRefresh(orderId: String) {
            if (orderId.isBlank()) return
            val existing = singleRefreshJobs[orderId]
            if (existing?.isActive == true) return
            val job = launch(Dispatchers.IO) {
                try {
                    refreshSingle(orderId)
                } finally {
                    singleRefreshJobs.remove(orderId, coroutineContext[Job])
                }
            }
            singleRefreshJobs[orderId] = job
        }

        val sessionResetJob = launch(Dispatchers.IO) {
            SessionEventGate.sessionEpoch.collect { epoch ->
                if (epoch.isBlank()) {
                    cancelSingleRefreshes()
                    closeRealtime()
                    snapshotMutex.withLock {
                        currentOrders.clear()
                        deltaCursor = null
                        lastFullSnapshotAt = 0L
                    }
                    emitData()
                }
            }
        }

        val lifecycleJob = launch(Dispatchers.IO) {
            var wasForeground = false
            combine(
                AppSyncCoordinator.isForeground,
                AppSyncCoordinator.refreshVersion
            ) { foreground, version -> foreground to version }
                .distinctUntilChanged()
                .collectLatest { (foreground, _) ->
                    val enteredForeground = foreground && !wasForeground
                    wasForeground = foreground

                    if (!foreground) {
                        cancelSingleRefreshes()
                        closeRealtime()
                        com.christayza.pickuptaxi.TaxiApp.setSocketStatus(false)
                        return@collectLatest
                    }

                    val request = AppSyncCoordinator.lastRequest.value
                    val targetOrderId = request.orderId.orEmpty()
                    if (targetOrderId.isNotBlank() && request.refreshOrders && !enteredForeground) {
                        if (realtimeSubscription == null) attachRealtime(force = false)
                        launchSingleRefresh(targetOrderId)
                    } else if (enteredForeground || request.refreshOrders) {
                        val forceSnapshot = currentOrders.isEmpty() ||
                            request.reason == "MANUAL_REFRESH" || request.reason == "AUTH_READY"
                        connectAndSync(
                            forceRealtime = enteredForeground || request.reconnectRealtime,
                            forceSnapshot = forceSnapshot
                        )
                    } else if (realtimeSubscription == null) {
                        attachRealtime(force = false)
                    }
                }
        }

        val eventJob = launch(Dispatchers.IO) {
            OrderEventBus.syncEvents.collect { event ->
                if (AppSyncCoordinator.isForeground.value) launchSingleRefresh(event.orderId)
                else AppSyncCoordinator.markPendingSync(event.orderId)
            }
        }

        val optimisticJob = launch(Dispatchers.IO) {
            OrderEventBus.optimisticOrders.collect { newOrder ->
                currentOrders[newOrder.id] = newOrder
                emitData()
            }
        }

        val safetyJob = launch(Dispatchers.IO) {
            while (isActive) {
                val realtimeHealthy = realtimeSubscription != null && AppRealtimeHub.hasActiveUpstream(channel)
                val delayMs = if (!realtimeHealthy) 120_000L else 1_800_000L
                delay(delayMs)
                if (AppSyncCoordinator.isForeground.value) {
                    val stillHealthy = realtimeSubscription != null && AppRealtimeHub.hasActiveUpstream(channel)
                    syncFullSnapshot(force = !stillHealthy)
                }
            }
        }

        awaitClose {
            cancelSingleRefreshes()
            sessionResetJob.cancel()
            lifecycleJob.cancel()
            eventJob.cancel()
            optimisticJob.cancel()
            safetyJob.cancel()
            closeRealtime()
        }
    }.flowOn(Dispatchers.IO)

    fun updateOrderStatus(orderId: String, newStatus: String) {
        repoScope.launch {
            if (OrderStatus.fromWire(newStatus) == OrderStatus.CANCELLED) {
                cancelWithFees(orderId)
            } else {
                updateStatus(orderId, newStatus)
            }
        }
    }

    override suspend fun updateStatus(orderId: String, newStatus: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "SET_ORDER_STATUS_AUTHORIZED",
                    payload = org.json.JSONObject()
                        .put("orderId", orderId)
                        .put("status", newStatus)
                )
                OrderEventBus.triggerOrderSync(orderId, "LOCAL_UPDATE")
            }.onFailure {
                AppLog.e("OrderRepository", "Order status update failed", it)
            }.isSuccess
        }

    fun acceptOrder(
        orderId: String,
        driverPhone: String,
        driverId: String,
        driverName: String,
        carNo: String,
        isBanned: Boolean = false,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val epoch = SessionEventGate.snapshot()?.epoch
        if (!SessionEventGate.isCurrent(epoch)) {
            onComplete(false, "Login ပြန်ဝင်ရန်လိုပါသည်။")
            return
        }
        repoScope.launch {
            if (!SessionEventGate.isCurrent(epoch)) {
                withContext(Dispatchers.Main.immediate) { onComplete(false, "SESSION_CLOSED") }
                return@launch
            }
            val result = accept(
                AcceptOrderCommand(
                    orderId = orderId,
                    driverPhone = driverPhone,
                    driverId = driverId,
                    driverName = driverName,
                    carNo = carNo,
                    isBanned = isBanned
                )
            )
            withContext(Dispatchers.Main.immediate) {
                if (!SessionEventGate.runIfCurrent(epoch) { onComplete(result.success, result.message) }) {
                    onComplete(false, "SESSION_CLOSED")
                }
            }
        }
    }

    override suspend fun accept(command: AcceptOrderCommand): OrderActionResult =
        withContext(Dispatchers.IO) {
            val owner = SessionEventGate.snapshot()
                ?: return@withContext OrderActionResult(false, "Login ပြန်ဝင်ရန်လိုပါသည်။")
            if (owner.phone != command.driverPhone ||
                (owner.userId.isNotBlank() && owner.userId != command.driverId)) {
                return@withContext OrderActionResult(false, "SESSION_IDENTITY_CHANGED")
            }
            if (command.isBanned) {
                return@withContext OrderActionResult(
                    false,
                    "သင်သည် Admin ထံမှ ဒဏ်ရိုက်ခံထားရသဖြင့် Order လက်ခံခွင့်မရှိပါ။"
                )
            }

            val acceptStartedAt = android.os.SystemClock.elapsedRealtime()
            fun trace(stage: String) = android.util.Log.i("CallmeAccept", "$stage elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - acceptStartedAt))
            trace("ACCEPT_BEGIN")
            try {
                trace("ACCOUNT_READ_BEGIN")
                val users = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_USERS,
                    queries = listOf(
                        Query.equal("userId", command.driverId),
                        Query.limit(1),
                        Query.select(listOf("bannedUntil", "balance", "role"))
                    )
                )
                val userObj = users.documents.firstOrNull()
                    ?: return@withContext OrderActionResult(false, "အကောင့်အချက်အလက် ရှာမတွေ့ပါ။")

                val bannedUntil = (userObj.data["bannedUntil"] as? Number)?.toLong() ?: 0L
                if (bannedUntil > System.currentTimeMillis()) {
                    return@withContext OrderActionResult(
                        false,
                        "သင့်အကောင့်သည် ယာယီပိတ်ပင်ခံထားရသဖြင့် Order ယူခွင့်မရှိပါ။"
                    )
                }

                val currentBalance = (userObj.data["balance"] as? Number)?.toInt() ?: 0
                if (!OrderWalletPolicy.canCreateOrAccept(currentBalance)) {
                    return@withContext OrderActionResult(
                        false,
                        "ငွေလက်ကျန် ၂၀၀၀ အောက်နည်းနေပါသဖြင့် ငွေထပ်မံဖြည့်သွင်းပေးပါ။"
                    )
                }

                trace("ORDER_READ_BEGIN")
                val orderDoc = AppwriteClient.databases.getDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    documentId = command.orderId
                )
                val currentStatus = OrderStatus.fromWire(orderDoc.data["status"] as? String)
                val iceOrder = orderDoc.data["iceOrder"] as? Boolean ?: false
                val isLocked = orderDoc.data["isLocked"] as? Boolean ?: false
                if (isLocked) {
                    return@withContext OrderActionResult(
                        false,
                        "Order Creator မှ Lock ထားပါသည်။ Unlock လုပ်မှ လက်ခံနိုင်ပါမည်။"
                    )
                }
                if (!currentStatus.canBeAccepted || iceOrder) {
                    return@withContext OrderActionResult(
                        false,
                        "ဤအော်ဒါကို အခြားသူ ယူသွားပါပြီ။ (သို့) ရပ်ဆိုင်းထားပါသည်။"
                    )
                }

                trace("GPS_BEGIN")
                val acceptanceSnapshot = try {
                    com.christayza.pickuptaxi.utils.AcceptanceLocationResolver.resolveSnapshot(command.driverPhone)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: IllegalStateException) {
                    return@withContext OrderActionResult(false, failure.message ?: "GPS တည်နေရာ မရသေးပါ။")
                }
                    ?: return@withContext OrderActionResult(
                        false,
                        "GPS တည်နေရာ မရသေးပါ။ Location permission နှင့် GPS ဖွင့်ထားကြောင်း စစ်ပြီး အပြင်ဘက်တွင် ထပ်စမ်းပါ။"
                    )

                trace("GPS_READY")
                val acceptanceCoordinates = acceptanceSnapshot.lat to acceptanceSnapshot.lng
                val acceptPayload = org.json.JSONObject()
                    .put("orderId", command.orderId)
                    .put("driverName", command.driverName)
                    .put("carNo", command.carNo)
                    .apply {
                        acceptanceCoordinates?.let { (lat, lng) ->
                            put("acceptanceLat", lat)
                            put("acceptanceLng", lng)
                            put("acceptanceFixAt", acceptanceSnapshot.fixAt)
                            // The server dates the fix by its own clock.
                            acceptanceSnapshot.ageMsNow()?.let { put("acceptanceFixAgeMs", it.coerceAtLeast(0L)) }
                            put("acceptanceAccuracy", acceptanceSnapshot.accuracy.toDouble())
                            put("acceptanceBearing", acceptanceSnapshot.bearing.toDouble())
                        }
                    }

                SessionEventGate.requireCurrent(owner.epoch)
                trace("SERVER_ACCEPT_BEGIN")
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "ACCEPT_ORDER",
                    payload = acceptPayload,
                    expectedSessionEpoch = owner.epoch
                )
                // The committed accept starts GPS continuity immediately. All client
                // fixes share the manager's one in-flight publisher, preventing an
                // older acceptance snapshot from racing a newer service fix.
                trace("SERVER_ACCEPT_COMMITTED")
                if (orderDoc.data["customerPortalOrder"] == true) {
                    withContext(Dispatchers.Main.immediate) {
                        if (SessionEventGate.isCurrent(owner.epoch)) {
                            com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager.updateAssignedCustomerRide(command.orderId, command.driverPhone)
                            com.christayza.pickuptaxi.utils.ActiveDriverPresenceManager.publishAcceptanceSnapshot(command.orderId, command.driverPhone, acceptanceSnapshot)
                        }
                    }
                    trace("GPS_PUBLISH_QUEUED")
                }
                OrderEventBus.triggerOrderSync(command.orderId, "LOCAL_ACCEPTED")

                val acceptedOrder = mapToRideOrder(orderDoc.data, command.orderId).copy(
                    status = OrderStatus.ACCEPTED.wireValue,
                    acceptedBy = command.driverPhone,
                    acceptedById = command.driverId,
                    acceptedByName = command.driverName,
                    carNo = command.carNo
                )

                // V39 owns public acceptance. LEGACY keeps this deterministic writer
                // only as fallback; Smart claim must wait for revealAt.
                val smartDispatchClaim =
                    acceptedOrder.dispatchRevision == 1 &&
                        acceptedOrder.dispatchType.trim().uppercase() in setOf("GLOBAL", "DISTANCE")
                if (!smartDispatchClaim) {
                    runCatching {
                        publishGlobalAcceptanceNotice(
                            order = acceptedOrder,
                            driverId = command.driverId,
                            driverPhone = command.driverPhone,
                            coordinates = acceptanceCoordinates
                        )
                    }.onFailure {
                        AppLog.e("OrderRepository", "Acceptance fallback notice publish failed", it)
                    }
                }

                // Reuse the SAME pair captured before ACCEPT_ORDER. Do not resolve
                // location again for the accepted Private Chat event.
                val privateAcceptRevealAt =
                    if (smartDispatchClaim) acceptedOrder.dispatchClaimRevealAt else 0L
                repoScope.launch {
                    val waitMs =
                        (privateAcceptRevealAt - System.currentTimeMillis())
                            .coerceAtLeast(0L)
                    if (waitMs > 0L) kotlinx.coroutines.delay(waitMs)

                    PrivateChatSystemEventCoordinator.enqueueAcceptedExactSnapshot(
                        order = acceptedOrder,
                        driverUserId = command.driverId,
                        driverPhone = command.driverPhone,
                        driverName = command.driverName,
                        coordinates = acceptanceCoordinates
                    )
                }
                trace("ACCEPT_SUCCESS")
                OrderActionResult(true)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
                val code = (exception as? com.taxi.core.backend.V39BackendException)?.code
                    ?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) } ?: "LOCAL_OR_NETWORK_ERROR"
                trace("ACCEPT_FAILED_$code")
                AppLog.e("OrderRepository", "Order acceptance failed", exception)
                OrderActionResult(
                    false,
                    exception.toUserMessage("Order လက်ခံမှု မအောင်မြင်ပါ။ ထပ်စမ်းပါ။")
                )
            }
        }

    private suspend fun publishGlobalAcceptanceNotice(
        order: RideOrder,
        driverId: String,
        driverPhone: String,
        coordinates: Pair<Double, Double>?
    ) {
        // LEGACY-only fallback. Locationless public accepted notices are forbidden.
        val frozenCoordinates = coordinates ?: return

        val displayId = OrderDisplayId.tokenForOrder(order)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(order.id.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(24)
        val notificationDocumentId = "accepted_$digest"
        val acceptanceText =
            "ACCEPT_NOTI_V4|$displayId|$driverId|$driverPhone|${order.id}|${order.createdBy}|${frozenCoordinates.first}|${frozenCoordinates.second}"

        val payload = mapOf(
            "customId" to notificationDocumentId,
            "chatCategory" to "system_notifications",
            "type" to "silent",
            "channelId" to "global",
            "senderId" to "system",
            "senderName" to "System",
            "senderPhone" to "Admin",
            "text" to acceptanceText,
            "message" to acceptanceText,
            "timestamp" to System.currentTimeMillis()
        )

        try {
            AppwriteClient.databases.createDocument(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_CHATS,
                documentId = notificationDocumentId,
                data = payload
            )
        } catch (exception: Exception) {
            val duplicate =
                exception.message.orEmpty().contains("already exists", ignoreCase = true) ||
                    exception.message.orEmpty().contains("409")
            if (!duplicate) throw exception
        }
    }

    fun freezeOrder(orderId: String, onComplete: (Boolean) -> Unit) {
        repoScope.launch {
            val success = freeze(orderId)
            withContext(Dispatchers.Main.immediate) { onComplete(success) }
        }
    }

    override suspend fun freeze(orderId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                // Compatibility action; server now performs NO-FEE cancelled transition.
                    action = "SET_ORDER_FREEZE",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            OrderEventBus.triggerOrderSync(orderId, "LOCAL_CANCELLED")
        }.onFailure {
            AppLog.e("OrderRepository", "Order freeze failed", it)
        }.isSuccess
    }

    fun cancelOrderAndApplyFees(orderId: String, onComplete: (Boolean) -> Unit) {
        repoScope.launch {
            val success = cancelWithFees(orderId)
            withContext(Dispatchers.Main.immediate) { onComplete(success) }
        }
    }

    override suspend fun cancelWithFees(orderId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                action = "CANCEL_ORDER",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            com.christayza.pickuptaxi.utils.ScheduledReminderAudio.cancelOrder(orderId)
            OrderEventBus.triggerOrderSync(orderId, "LOCAL_CANCELLED")
        }.onFailure {
            AppLog.e("OrderRepository", "Order cancellation failed", it)
        }.isSuccess
    }

    override suspend fun cancelWithPreStartCompensation(
        orderId: String
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                action = "CANCEL_ORDER",
                payload = org.json.JSONObject()
                    .put("orderId", orderId)
                    .put("compensateDriver", true)
            )
            com.christayza.pickuptaxi.utils.ScheduledReminderAudio.cancelOrder(orderId)
            OrderEventBus.triggerOrderSync(orderId, "LOCAL_CANCELLED")
        }.onFailure {
            AppLog.e("OrderRepository", "Pre-start compensated cancellation failed", it)
        }.isSuccess
    }

    fun markOrderDistanceOver100(orderId: String) {
        repoScope.launch { markDistanceThreshold(orderId) }
    }

    override suspend fun markDistanceThreshold(orderId: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "MARK_ORDER_DISTANCE_THRESHOLD",
                    payload = org.json.JSONObject().put("orderId", orderId)
                )
                OrderEventBus.triggerOrderSync(orderId, "LOCAL_UPDATED")
            }.onFailure {
                AppLog.e("OrderRepository", "Distance threshold update failed", it)
            }.isSuccess
        }

    fun completeAppOrder(orderId: String, finalCost: Int) {
        repoScope.launch { complete(orderId, finalCost) }
    }

    override suspend fun complete(orderId: String, finalCost: Int): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "COMPLETE_ORDER",
                    payload = org.json.JSONObject()
                        .put("orderId", orderId)
                        .put("finalCost", finalCost.coerceAtLeast(0))
                )
                OrderEventBus.triggerOrderSync(orderId, "LOCAL_COMPLETED")
            }.onFailure {
                AppLog.e("OrderRepository", "Order completion update failed", it)
            }.isSuccess
        }
}
