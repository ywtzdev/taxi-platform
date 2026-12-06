package com.chris.mingalarpar.repository

import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

object ManualActiveTripCoordinator {
    // Serialize manual create calls so duplicate taps reuse one active RideOrder.
    private val createMutex = Mutex()
    private val cache = ConcurrentHashMap<String, RideOrder>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

    fun cached(orderId: String?): RideOrder? = SessionEventGate.snapshot()?.let { owner ->
        orderId?.takeIf { it.isNotBlank() }?.let { cache["${owner.epoch}|$it"] }
    }
    fun clearSessionCache() = cache.clear()

    suspend fun create(
        profile: DriverProfile?,
        account: UserAccount?,
        settings: AppSettings,
        isDongOrder: Boolean,
        dongPrice: Int
    ): Result<RideOrder> = withContext(Dispatchers.IO) {
        createMutex.withLock {
            runCatching {
            val owner = SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
            val safeProfile = requireNotNull(profile) { "Driver profile is unavailable." }
            val safeAccount = requireNotNull(account) { "Driver account is unavailable." }
            val driverId = safeAccount.userId.trim()
            require(driverId.isNotBlank()) { "Driver ID is unavailable." }
            require(owner.userId == driverId && owner.phone == safeAccount.phone) { "MANUAL_ACCOUNT_CHANGED" }

            // If the first tap already created an active row, the second tap returns
            // that SAME row instead of allocating another Man-Mxxx number.
            cache.entries.firstOrNull { (key, cachedOrder) ->
                key.startsWith("${owner.epoch}|") &&
                cachedOrder.isManualTrip &&
                    cachedOrder.acceptedById == driverId &&
                    cachedOrder.status.equals("in_progress", ignoreCase = true)
            }?.let { existingOrder ->
                SessionEventGate.requireCurrent(owner.epoch)
                return@runCatching existingOrder.value
            }

            // Fresh live account read applies to Driver/Admin/Monitor/SuperAdmin alike.
            val liveAccount = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(
                    Query.equal("userId", driverId),
                    Query.limit(1),
                    Query.select(listOf("balance"))
                )
            ).documents.firstOrNull()
                ?: error("CALLMETAXI_ACCOUNT_NOT_FOUND")

            val liveBalance = (liveAccount.data["balance"] as? Number)?.toInt() ?: 0
            if (liveBalance < 1500) {
                error("MINGALARPAR_LOW_MANUAL_BALANCE_1500")
            }

            require(BackendCapabilityRegistry.current().orderIdV2Enabled) {
                "Manual order ID allocator is unavailable."
            }

            val mode = if (isDongOrder) "dong" else "meter"
            val safeDongPrice = if (isDongOrder) dongPrice.coerceAtLeast(0) else 0
            val pending = com.chris.mingalarpar.core.backend.PendingCommandKeys.acquire(
                "manual-start:$driverId:$mode:$safeDongPrice:${safeProfile.name}:${safeProfile.carNo}")
            val operationKey = pending.value
            val documentId = com.chris.mingalarpar.core.backend.CommandArtifactIdentity.orderId(operationKey)
            val created = V39BusinessApi.call(
                action = "CREATE_MANUAL_TRIP",
                payload = JSONObject()
                    .put("orderDocumentId", documentId)
                    .put("operationKey", operationKey)
                    .put("mode", mode)
                    .put("dongPrice", safeDongPrice)
                    .put("driverName", safeProfile.name)
                    .put("carNo", safeProfile.carNo), expectedSessionEpoch = owner.epoch
            )
            val displayId = created.optString("displayId").trim()
            require(displayId.isNotBlank()) { "Manual order number is unavailable." }

            val now = created.optLong("timestamp").takeIf { it > 0L }
                ?: System.currentTimeMillis()
            val serverAcceptedBy = created.optString("acceptedBy").ifBlank { safeProfile.phone }
            val serverAcceptedByName = created.optString("acceptedByName").ifBlank { safeProfile.name }
            val serverAcceptedById = created.optString("acceptedById").ifBlank { driverId }
            val serverCarNo = created.optString("carNo").ifBlank { safeProfile.carNo }
            val serverAppCommission = created.optInt(
                "appCommission",
                settings.appCommission.coerceAtLeast(0)
            )
            val serverAdminOrderCommission = created.optInt(
                "adminOrderCommission",
                settings.adminOrderFee.coerceAtLeast(0)
            )

            RideOrder(
                id = documentId,
                pickupAddress = "",
                dropoffAddress = "",
                status = "in_progress",
                acceptedBy = serverAcceptedBy,
                acceptedByName = serverAcceptedByName,
                acceptedById = serverAcceptedById,
                createdBy = "",
                creatorId = "",
                creatorName = "",
                iceOrder = false,
                timestamp = now,
                isManualTrip = true,
                visibleOrderId = displayId,
                isDongOrder = isDongOrder,
                dongPrice = safeDongPrice,
                serviceFee = 0,
                isAdminOrder = true,
                carNo = serverCarNo,
                customServiceFee = 0,
                appCommission = serverAppCommission,
                adminOrderCommission = serverAdminOrderCommission,
                domeFee = 0,
                orderDisplayIdV2 = displayId,
                orderIdSchemeVersion = 2
            ).also {
                SessionEventGate.requireCurrent(owner.epoch)
                cache["${owner.epoch}|$documentId"] = it
                com.chris.mingalarpar.core.backend.PendingCommandKeys.complete(pending)
            }
        }
    }
        }

    fun finishAsync(orderId: String) {
        val targetId = orderId.trim()
        if (targetId.isBlank()) return
        val owner = SessionEventGate.snapshot() ?: return
        cleanupScope.launch {
            val delaysMs = longArrayOf(0L, 1_500L, 4_000L, 10_000L)
            for (waitMs in delaysMs) {
                if (waitMs > 0L) delay(waitMs)
                if (!SessionEventGate.isCurrent(owner.epoch)) return@launch
                val success = runCatching {
                    V39BusinessApi.call(
                        action = "FINISH_MANUAL_TRIP",
                        payload = JSONObject().put("orderId", targetId),
                        expectedSessionEpoch = owner.epoch
                    )
                }.isSuccess
                if (success) {
                    cache.remove("${owner.epoch}|$targetId")
                    return@launch
                }
            }
        }
    }
}
