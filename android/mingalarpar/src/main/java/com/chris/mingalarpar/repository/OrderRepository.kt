package com.chris.mingalarpar.repository


import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.core.logging.AppLog
import com.taxi.core.core.error.toUserMessage
import com.chris.mingalarpar.feature.orders.domain.AcceptOrderCommand
import com.chris.mingalarpar.feature.orders.domain.OrderActionResult
import com.chris.mingalarpar.feature.orders.domain.OrderMutationGateway
import com.taxi.core.core.domain.orderStatus

import android.util.Log
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.taxi.core.utils.OrderEventBus
import com.chris.mingalarpar.utils.NotificationFanout
import com.chris.mingalarpar.utils.PrivateChatSystemEventCoordinator
import io.appwrite.Query
import com.chris.mingalarpar.utils.AppRealtimeHub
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
import java.util.concurrent.ConcurrentHashMap

class OrderRepository : OrderMutationGateway {

    private val repoScope = AppCoroutineScopes.io
    // Status strings remain on the wire; decisions use the typed boundary.

    private fun mapToRideOrder(data: Map<String, Any>, docId: String): RideOrder =
        OrderDocumentMapper.fromWire(data, docId)

    suspend fun getOrderByIdExact(orderId: String): RideOrder? = withContext(Dispatchers.IO) {
        val exactId = orderId.trim()
        if (exactId.isEmpty()) return@withContext null
        val result = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
            action = "GET_ORDER_FOR_FINISH",
            payload = org.json.JSONObject().put("orderId", exactId)
        )
        val orderJson = result.optJSONObject("order")
            ?: throw IllegalStateException("Finish Order response is incomplete")
        fun jsonToWire(value: Any?): Any? = when (value) {
            null, org.json.JSONObject.NULL -> null
            is org.json.JSONObject -> {
                val mapped = mutableMapOf<String, Any>()
                val keys = value.keys()
                while (keys.hasNext()) { val key = keys.next(); jsonToWire(value.opt(key))?.let { mapped[key] = it } }
                mapped
            }
            is org.json.JSONArray -> {
                val mapped = mutableListOf<Any>()
                for (index in 0 until value.length()) jsonToWire(value.opt(index))?.let { mapped.add(it) }
                mapped
            }
            else -> value
        }
        @Suppress("UNCHECKED_CAST")
        val data = jsonToWire(orderJson) as? Map<String, Any>
            ?: throw IllegalStateException("Finish Order payload could not be decoded")
        mapToRideOrder(data, exactId)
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
            val explicitFrozenHandoff = existingOrder?.orderStatus == OrderStatus.FROZEN &&
                newOrder.orderStatus == OrderStatus.TRANSFERRED && newOrder.transferId.isNotBlank() && newOrder.transferDirection == "out"
            if (existingOrder != null && existingOrder.orderStatus.isTerminal && !newOrder.orderStatus.isTerminal && !explicitFrozenHandoff) {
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
        val realtimeFence = com.chris.mingalarpar.core.backend.RealtimeSnapshotFence()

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

                        realtimeFence.live(docId) { when {
                            event.events.any { it.contains(".create") || it.contains(".update") } -> {
                                safeUpdate(data, docId, currentOrders, ::emitData)
                            }
                            event.events.any { it.contains(".delete") } -> {
                                currentOrders.remove(docId)
                                emitData()
                            }
                        } }
                    }
                    com.chris.mingalarpar.TaxiApp.setSocketStatus(true)
                    true
                } catch (e: Exception) {
                    Log.e("OrderRepo", "Realtime attach failed", e)
                    com.chris.mingalarpar.TaxiApp.setSocketStatus(false)
                    false
                }
            }
        }

        suspend fun performFullSnapshot(): Boolean {
            return try {
                val readRevision = realtimeFence.capture()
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

                realtimeFence.merge(readRevision) { unchanged ->
                    val serverIds = result.documents.mapTo(HashSet()) { it.id }
                    result.documents.forEach { doc ->
                        if (unchanged(doc.id)) safeUpdate(doc.data, doc.id, currentOrders) {}
                    }
                    currentOrders.keys.removeAll { id -> id !in serverIds && unchanged(id) }
                    emitData()
                }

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
                val readRevision = realtimeFence.capture()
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

                realtimeFence.merge(readRevision) { unchanged -> result.documents.forEach { doc ->
                    doc.updatedAt?.let { updatedAt ->
                        if (updatedAt > newestCursor) newestCursor = updatedAt
                    }
                    if (!unchanged(doc.id)) return@forEach
                    val timestamp = (doc.data["timestamp"] as? Number)?.toLong() ?: 0L

                    if (timestamp > twoDaysAgo) {
                        val before = currentOrders[doc.id]
                        safeUpdate(doc.data, doc.id, currentOrders) {}
                        if (currentOrders[doc.id] != before) changed = true
                    } else if (currentOrders.remove(doc.id) != null) {
                        changed = true
                    }
                } }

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

        suspend fun refreshSingle(orderId: String) {
            if (!AppSyncCoordinator.isForeground.value || orderId.isBlank()) return
            repeat(2) { attempt ->
                if (!AppSyncCoordinator.isForeground.value) return
                val readRevision = realtimeFence.capture()
                try {
                    val doc = AppwriteClient.databases.getDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ORDERS,
                        documentId = orderId
                    )
                    realtimeFence.merge(readRevision) { unchanged ->
                        if (unchanged(doc.id)) safeUpdate(doc.data, doc.id, currentOrders, ::emitData)
                    }
                    return
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    if (e.message?.contains("not found", ignoreCase = true) == true) {
                        realtimeFence.merge(readRevision) { unchanged ->
                            if (unchanged(orderId)) { currentOrders.remove(orderId); emitData() }
                        }
                        return
                    }
                    Log.w("OrderRepo", "Single order refresh failed (attempt ${attempt + 1}/2): $orderId", e)
                    if (attempt == 0) delay(1_200L)
                }
            }
        }

        val sessionResetJob = launch(Dispatchers.IO) {
            com.chris.mingalarpar.utils.SessionEventGate.sessionEpoch.collect { epoch ->
                if (epoch.isBlank()) {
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
                        closeRealtime()
                        com.chris.mingalarpar.TaxiApp.setSocketStatus(false)
                        return@collectLatest
                    }

                    val request = AppSyncCoordinator.lastRequest.value
                    val targetOrderId = request.orderId
                    if (!targetOrderId.isNullOrBlank() && request.refreshOrders && !enteredForeground) {
                        if (realtimeSubscription == null) attachRealtime(force = false)
                        this@callbackFlow.launch(Dispatchers.IO) {
                            refreshSingle(targetOrderId)
                        }
                    } else if (enteredForeground || request.refreshOrders) {
                        val forceSnapshot = currentOrders.isEmpty() ||
                            request.reason == "MANUAL_REFRESH" ||
                            request.reason == "MANUAL_BUTTON" ||
                            request.reason == "AUTH_READY"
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
                if (AppSyncCoordinator.isForeground.value) refreshSingle(event.orderId)
                else AppSyncCoordinator.markPendingSync(event.orderId)
            }
        }

        val optimisticJob = launch(Dispatchers.IO) {
            OrderEventBus.optimisticOrders.collect { newOrder ->
                realtimeFence.live(newOrder.id) { currentOrders[newOrder.id] = newOrder; emitData() }
            }
        }

        val safetyJob = launch(Dispatchers.IO) {
            while (isActive) {
                val delayMs = if (realtimeSubscription == null) 120_000L else 1_800_000L
                delay(delayMs)
                if (AppSyncCoordinator.isForeground.value) {
                    syncFullSnapshot(force = realtimeSubscription == null)
                }
            }
        }

        awaitClose {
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
                com.chris.mingalarpar.core.backend.V39BusinessApi.call(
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
        repoScope.launch {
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
                onComplete(result.success, result.message)
            }
        }
    }

    override suspend fun accept(command: AcceptOrderCommand): OrderActionResult =
        withContext(Dispatchers.IO) {
            if (command.isBanned) {
                return@withContext OrderActionResult(
                    false,
                    "သင်သည် Admin ထံမှ ဒဏ်ရိုက်ခံထားရသဖြင့် Order လက်ခံခွင့်မရှိပါ။"
                )
            }

            try {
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

                com.chris.mingalarpar.utils.SessionEventGate.appContext()?.let { app ->
                    com.chris.mingalarpar.utils.LowWalletAlerts.attempt(app, command.driverId, userObj.data["balance"], "accept")
                }
                val currentBalance = (userObj.data["balance"] as? Number)?.toInt() ?: 0
                if (currentBalance < 1500) {
                    return@withContext OrderActionResult(
                        false,
                        "ငွေလက်ကျန် ၁၅၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် ငွေထပ်မံဖြည့်သွင်းပေးပါ။"
                    )
                }

                val orderDoc = AppwriteClient.databases.getDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_ORDERS,
                    documentId = command.orderId
                )
                val currentStatus = OrderStatus.fromWire(orderDoc.data["status"] as? String)
                val iceOrder = orderDoc.data["iceOrder"] as? Boolean ?: false
                if (!currentStatus.canBeAccepted || iceOrder) {
                    return@withContext OrderActionResult(
                        false,
                        "ဤအော်ဒါကို အခြားသူ ယူသွားပါပြီ။ (သို့) ရပ်ဆိုင်းထားပါသည်။"
                    )
                }

                // Resolve and freeze a valid point BEFORE any server claim/mutation.
                val acceptancePoint = runCatching {
                    com.chris.mingalarpar.utils.AcceptanceLocationResolver.resolveForOrderAccept(command.driverPhone)
                }.getOrNull()
                    ?: return@withContext OrderActionResult(
                        false,
                        "GPS တည်နေရာအသစ် မရသေးပါ။ Location ဖွင့်ထားပြီး ခဏစောင့်ကာ ထပ်မံလက်ခံပါ။"
                    )

                val acceptPayload = org.json.JSONObject()
                    .put("orderId", command.orderId)
                    .put("driverName", command.driverName)
                    .put("carNo", command.carNo)
                    .put("acceptanceLat", acceptancePoint.latitude)
                    .put("acceptanceLng", acceptancePoint.longitude)
                    .put("acceptanceCapturedAt", acceptancePoint.capturedAtMs)
                    .put("acceptanceAccuracyMeters", acceptancePoint.accuracyMeters)
                    .put("acceptanceSource", acceptancePoint.source)

                val acceptResponse = com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                    action = "ACCEPT_ORDER",
                    payload = acceptPayload
                )
                if (orderDoc.data["customerPortalOrder"] == true) {
                    withContext(Dispatchers.Main.immediate) {
                        com.chris.mingalarpar.utils.ActiveDriverPresenceManager.updateAssignedCustomerRide(command.orderId, command.driverPhone)
                        com.chris.mingalarpar.utils.ActiveDriverPresenceManager.publishAcceptanceSnapshot(command.orderId, command.driverPhone, acceptancePoint)
                    }
                }
                OrderEventBus.triggerOrderSync(command.orderId, "LOCAL_ACCEPTED")

                val acceptedOrder = mapToRideOrder(orderDoc.data, command.orderId).copy(
                    status = OrderStatus.ACCEPTED.wireValue,
                    acceptedBy = command.driverPhone,
                    acceptedById = command.driverId,
                    acceptedByName = command.driverName,
                    carNo = command.carNo
                )
                val acceptanceCoordinates = com.chris.mingalarpar.utils.AcceptanceLocationResolver.authoritativePairFromResponse(acceptResponse, acceptancePoint)

                runCatching {
                    publishGlobalAcceptanceNotice(
                        order = acceptedOrder,
                        driverId = command.driverId,
                        driverPhone = command.driverPhone,
                        coordinates = acceptanceCoordinates
                    )
                }.onFailure {
                    AppLog.e("OrderRepository", "Acceptance banner publish failed", it)
                }
                // One immutable acceptance snapshot feeds BOTH surfaces.
                PrivateChatSystemEventCoordinator.enqueueAcceptedResolved(
                    order = acceptedOrder,
                    driverUserId = command.driverId,
                    driverPhone = command.driverPhone,
                    driverName = command.driverName,
                    coordinates = acceptanceCoordinates
                )
                repoScope.launch {
                    runCatching {
                        NotificationFanout.notifyOrderAccepted(
                            order = acceptedOrder,
                            driverName = command.driverName,
                            driverPhone = command.driverPhone,
                            driverId = command.driverId
                        )
                    }.onFailure {
                        AppLog.e("OrderRepository", "Acceptance push failed", it)
                    }
                }
                                OrderActionResult(true)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: Exception) {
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
        coordinates: Pair<Double, Double>?) {
        // ORDER_ACCEPTED Push is the only identity-bearing public announcement path.
        // Unrelated drivers receive identity-free ORDER_UNAVAILABLE close/sync only.
        return
    }

    fun freezeOrder(orderId: String, onComplete: (Boolean) -> Unit) {
        repoScope.launch {
            val success = freeze(orderId)
            withContext(Dispatchers.Main.immediate) { onComplete(success) }
        }
    }

    override suspend fun freeze(orderId: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                action = "SET_ORDER_FREEZE",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            OrderEventBus.triggerOrderSync(orderId, "LOCAL_FROZEN")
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
            com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                action = "CANCEL_ORDER",
                payload = org.json.JSONObject().put("orderId", orderId)
            )
            com.chris.mingalarpar.utils.ScheduledReminderAudio.cancelOrder(orderId)
            com.chris.mingalarpar.utils.PrivateChatSystemEventCoordinator.stopCustomerContactRequiredWarnings(orderId)
            OrderEventBus.triggerOrderSync(orderId, "LOCAL_CANCELLED")
        }.onFailure {
            AppLog.e("OrderRepository", "Order cancellation failed", it)
        }.isSuccess
    }

    fun markOrderDistanceOver100(orderId: String) {
        repoScope.launch { markDistanceThreshold(orderId) }
    }

    override suspend fun markDistanceThreshold(orderId: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                com.chris.mingalarpar.core.backend.V39BusinessApi.call(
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
                com.chris.mingalarpar.core.backend.V39BusinessApi.call(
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
