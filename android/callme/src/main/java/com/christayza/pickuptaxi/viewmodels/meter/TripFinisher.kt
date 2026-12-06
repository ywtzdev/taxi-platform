package com.christayza.pickuptaxi.viewmodels.meter

import android.content.Context
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.RoutePoint
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId
import com.christayza.pickuptaxi.feature.trips.domain.TripSettlementUseCase
import com.christayza.pickuptaxi.repository.TripSettlementProof
import com.christayza.pickuptaxi.utils.CommissionRules
import com.taxi.core.utils.FareEngine
import com.christayza.pickuptaxi.utils.LocationTracker
import com.christayza.pickuptaxi.utils.PrivateChatSystemEventCoordinator
import com.google.android.gms.maps.model.LatLng
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

data class TripStateSnapshot(
    val trackingType: String,
    val isDongOrder: Boolean,
    val dongPrice: Int,
    val trackingDistance: Double,
    val trackingFare: Int,
    val serviceFee: Int,
    val accumulatedWaitSeconds: Int,
    val accumulatedWaitingFare: Int,
    val extraChargesMap: Map<String, Int>,
    val extraChargesRemovedMap: Map<String, Int>,
    val totalExtraChargesFare: Int,
    val startLatLng: LatLng?,
    val currentRoutePath: List<LatLng>,
    val persistedRouteAtFinish: List<LatLng>,
    val tripStartTime: Long,
    val isStartedAsNightTrip: Boolean,
    val pricing: FareEngine.PricingSnapshot
)

class TripFinisher(
    private val settleTrip: TripSettlementUseCase
) {

    suspend fun finalizeTrip(
        context: Context?,
        profile: DriverProfile,
        account: UserAccount?,
        completedOrder: RideOrder?,
        fallbackManualOrderId: String = "",
        state: TripStateSnapshot,
        settings: AppSettings,
        onPreview: (TripRecord) -> Unit = {},
        onComplete: (Result<TripRecord>) -> Unit
    ) {
        val applicationContext = context?.applicationContext
        if (applicationContext == null) {
            onComplete(Result.failure(IllegalStateException("App context is unavailable")))
            return
        }
        val driverId = account?.userId.orEmpty().trim()
        if (driverId.isEmpty()) {
            onComplete(Result.failure(IllegalStateException("Driver account is unavailable")))
            return
        }

        val result = runCatching {
            val startedAt = state.tripStartTime.takeIf { it > 0L }
                ?: throw IllegalStateException("Trip start time is unavailable")
            // Use the exact snapshot captured when START was pressed. Never
            // re-select a time slot from the completion time or current settings.
            val customerOrder = completedOrder?.customerPortalOrder == true
            val customerFixed = customerOrder && completedOrder?.isDongOrder == true
            // Fixed price + the demands added during the trip.
            val pricing = if (customerFixed) state.pricing.copy(startFare = 0, ratePerKm = 0, waitingRatePerMinute = 0) else state.pricing
            val breakdown = FareEngine.calculate(
                distanceKm = state.trackingDistance,
                waitingSeconds = state.accumulatedWaitSeconds,
                extraCounts = state.extraChargesMap,
                pricing = pricing
            )
            check(state.accumulatedWaitingFare == breakdown.waitingFare) { "Waiting fare changed during finalization" }
            check(state.totalExtraChargesFare == breakdown.extraFare) { "Extra charge total changed during finalization" }

            val isManualTrip = state.trackingType == "MANUAL"
            // RideOrder.isAdminOrder is an order-time financial fact and the server's
            // settlement authority. Never reclassify an accepted App Order from the
            // creator's current account role at Finish time.
            val effectiveIsAdminOrder = completedOrder?.isAdminOrder == true || isManualTrip
            val adminCommission = if (isManualTrip) {
                settings.adminOrderFee.coerceAtLeast(0)
            } else {
                completedOrder?.adminOrderCommission?.coerceAtLeast(0) ?: 0
            }
            // This is only the updated-client request signal. The settlement Function
            // authorizes it against the live CommissionExemption DB policy.
            val adminSlipExemptionRequested =
                !customerOrder && driverId in setOf("0001", "0002", "0003", "0004", "0005", "0006") &&
                    (isManualTrip || effectiveIsAdminOrder)
            val slipAdminCommission = if (adminSlipExemptionRequested) 0 else adminCommission
            val driverCommission = (completedOrder?.serviceFee ?: state.serviceFee).coerceAtLeast(0)
            val customCommission = completedOrder?.customServiceFee?.coerceAtLeast(0) ?: 0
            val creatorCommission = CommissionRules.slipCreatorCommission(
                isManualTrip = isManualTrip,
                isAdminOrder = effectiveIsAdminOrder,
                adminOrderCommission = slipAdminCommission,
                driverCommission = driverCommission,
                customCommission = customCommission,
                isCustomerOrder = customerOrder
            )
            val fareSubtotal = if (state.isDongOrder) {
                safeFareSum(if (customerFixed) completedOrder!!.dongPrice else state.dongPrice, breakdown.extraFare)
            } else {
                breakdown.meterSubtotal
            }
            val finalFare = safeFareSum(fareSubtotal, creatorCommission)
            check(state.trackingFare == fareSubtotal) { "Displayed fare changed during finalization" }

            val currentLocation = LocationTracker.currentLocation.value
            val finalLat = currentLocation?.latitude ?: state.currentRoutePath.lastOrNull()?.latitude ?: 0.0
            val finalLng = currentLocation?.longitude ?: state.currentRoutePath.lastOrNull()?.longitude ?: 0.0
            // No reverse-geocoding here: the slip uses the known order address with an immediate
            // coordinate fallback, so finishing never waits on geocoding.
            val addresses = completedOrder?.pickupAddress.orEmpty().ifBlank {
                coordinateAddress(state.startLatLng?.latitude, state.startLatLng?.longitude)
            } to completedOrder?.dropoffAddress.orEmpty().ifBlank {
                coordinateAddress(finalLat, finalLng)
            }
            val now = System.currentTimeMillis()
            val settlementKey = if (isManualTrip) {
                "manual:$driverId:$startedAt"
            } else {
                completedOrder?.id?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Active App order is unavailable for settlement")
            }
            val orderDisplayIdV2 = if (BackendCapabilityRegistry.current().orderIdV2Enabled) {
                if (isManualTrip) {
                    completedOrder?.orderDisplayIdV2.orEmpty().ifBlank {
                        V39BusinessApi.call(
                            action = "ALLOCATE_ORDER_ID",
                            payload = JSONObject()
                                .put("source", "manual")
                                .put("mode", if (state.isDongOrder) "dong" else "meter")
                                .put("operationKey", "trip:$settlementKey")
                        ).optString("displayId")
                    }
                } else {
                    completedOrder?.orderDisplayIdV2.orEmpty().ifBlank {
                        completedOrder?.let(OrderDisplayId::forOrder).orEmpty()
                    }
                }
            } else ""
            // The foreground service persists every usable Fused GPS callback locally.
            // Settlement must therefore prefer that durable route over the conflatable
            // in-memory StateFlow route. No road interpolation/snapping is invented here.
            fun sanitizeFinishRoute(points: List<LatLng>): List<LatLng> {
                val clean = mutableListOf<LatLng>()
                for (point in points) {
                    if (!point.latitude.isFinite() || !point.longitude.isFinite()) continue
                    if (point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) continue
                    if (point.latitude == 0.0 && point.longitude == 0.0) continue

                    // AppRunningService and MeterViewModel can persist the same callback;
                    // remove only consecutive exact duplicates. Never synthesize points.
                    val previous = clean.lastOrNull()
                    if (
                        previous != null &&
                        previous.latitude == point.latitude &&
                        previous.longitude == point.longitude
                    ) {
                        continue
                    }

                    clean.add(point)
                    if (clean.size >= 2_000) break
                }
                return clean
            }

            // Immutable local route captured at the Finish tap. Do not reopen the
            // live file here: the foreground service may still exist while settlement runs.
            val persistedRouteAtFinish = state.persistedRouteAtFinish

            val sanitizedPersistedRouteAtFinish =
                sanitizeFinishRoute(persistedRouteAtFinish)
            val sanitizedMemoryRouteAtFinish =
                sanitizeFinishRoute(state.currentRoutePath)

            // A one-point local file is not a usable route. Otherwise local persistence
            // is authoritative. Memory remains a fail-safe only if local persistence
            // is unavailable/corrupt before settlement.
            val authoritativeRouteAtFinish = when {
                sanitizedPersistedRouteAtFinish.size >= 2 ->
                    sanitizedPersistedRouteAtFinish
                sanitizedMemoryRouteAtFinish.isNotEmpty() ->
                    sanitizedMemoryRouteAtFinish
                else ->
                    sanitizedPersistedRouteAtFinish
            }

            android.util.Log.i(
                "TripFinisher",
                "CALLMETAXI_LOCAL_ROUTE_AUTHORITATIVE_FINISH_V1 " +
                    "local=${persistedRouteAtFinish.size} " +
                    "localClean=${sanitizedPersistedRouteAtFinish.size} " +
                    "memory=${state.currentRoutePath.size} " +
                    "upload=${authoritativeRouteAtFinish.size}"
            )

            val trip = TripRecord(
                id = settlementKey,
                date = SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale.getDefault()).format(Date(now)),
                driverPhone = profile.phone,
                driverName = profile.name,
                driverId = driverId,
                carNo = profile.carNo,
                cost = finalFare,
                distance = state.trackingDistance,
                locations = 2,
                startPoint = addresses.first,
                endPoint = addresses.second,
                startTime = startedAt,
                endTime = now,
                distanceFare = if (state.isDongOrder) 0 else breakdown.distanceFare,
                waitingFare = if (state.isDongOrder) 0 else breakdown.waitingFare,
                demandFare = 0,
                minusStops = 0,
                minusDemandFare = 0,
                extraChargesMap = state.extraChargesMap,
                extraChargesRemovedMap = state.extraChargesRemovedMap,
                totalExtraChargesFare = breakdown.extraFare,
                startLat = state.startLatLng?.latitude ?: 0.0,
                startLng = state.startLatLng?.longitude ?: 0.0,
                endLat = finalLat,
                endLng = finalLng,
                routePath = authoritativeRouteAtFinish.map { RoutePoint(it.latitude, it.longitude) },
                timestamp = now,
                isManualTrip = isManualTrip,
                isDongOrder = state.isDongOrder,
                dongPrice = state.dongPrice,
                visibleOrderId = completedOrder?.visibleOrderId.orEmpty(),
                appCommission = (completedOrder?.appCommission ?: settings.appCommission).coerceAtLeast(0),
                serviceFee = driverCommission,
                customServiceFee = customCommission,
                isAdminOrder = effectiveIsAdminOrder,
                adminOrderCommission = slipAdminCommission,
                domeFee = completedOrder?.domeFee?.coerceAtLeast(0) ?: 0,
                orderDisplayIdV2 = orderDisplayIdV2,
                orderIdSchemeVersion = if (orderDisplayIdV2.isNotBlank()) 2 else 0
            )
            val settlementStartedAt = android.os.SystemClock.elapsedRealtime()
            val settlement = settleTrip(
                context = applicationContext,
                trip = trip,
                proof = TripSettlementProof(
                    startFare = if (state.isDongOrder) 0 else breakdown.startFare,
                    ratePerKm = pricing.ratePerKm,
                    distanceSteps100m = breakdown.distanceSteps100m,
                    waitingSeconds = state.accumulatedWaitSeconds,
                    waitingRatePerMinute = pricing.waitingRatePerMinute,
                    extraLines = breakdown.extraLines
                )
            )
            val settlementElapsedMs =
                android.os.SystemClock.elapsedRealtime() - settlementStartedAt
            android.util.Log.i(
                "TripFinisher",
                "CALLMETAXI_SLIP_SETTLEMENT_MS=$settlementElapsedMs order=$settlementKey"
            )
            val settledTrip = trip.copy(
                fareAuditJson = settlement.getOrThrow(),
                settlementVersion = "V14_FAST_ATOMIC"
            )
            settledTrip
        }
        onComplete(result)

        // The receipt and local stop are released as soon as the atomic wallet
        // settlement succeeds. Chat creation/push notification is secondary and
        // must never delay the driver's slip.
        val settledTrip = result.getOrNull()
        if (settledTrip != null) {
            com.christayza.pickuptaxi.utils.DriverLifecycleForceAudio.forceCompleted(
                applicationContext,
                settledTrip.id
            )
        }

        // onComplete(result) already ran above, so cleanup cannot delay the settled slip.
        if (settledTrip != null && state.trackingType == "MANUAL") {
            val manualOrderId = completedOrder?.takeIf { it.isManualTrip }?.id
                ?.takeIf { it.isNotBlank() }
                ?: fallbackManualOrderId.trim()
            if (manualOrderId.isNotBlank()) {
                com.christayza.pickuptaxi.repository.ManualActiveTripCoordinator.finishAsync(manualOrderId)
            }
        }

        // Manual transient RideOrders have no customer private-chat session.
        if (settledTrip != null && completedOrder != null && state.trackingType != "MANUAL") {
            val currentLocation = LocationTracker.currentLocation.value
            val endLat = currentLocation?.latitude ?: settledTrip.endLat
            val endLng = currentLocation?.longitude ?: settledTrip.endLng
            PrivateChatSystemEventCoordinator.enqueueCompleted(
                orderId = completedOrder.id,
                fare = settledTrip.cost,
                driverUserId = driverId,
                driverPhone = profile.phone,
                driverName = profile.name.ifBlank { "Driver" },
                latitude = endLat,
                longitude = endLng
            )
        }
    }

    private fun coordinateAddress(lat: Double?, lng: Double?): String {
        if (lat == null || lng == null ||
            lat !in -90.0..90.0 || lng !in -180.0..180.0 ||
            (lat == 0.0 && lng == 0.0)
        ) return "အမည်မသိနေရာ"
        return String.format(Locale.US, "%.5f, %.5f", lat, lng)
    }

    private fun safeFareSum(first: Int, second: Int): Int {
        val total = first.coerceAtLeast(0).toLong() + second.coerceAtLeast(0)
        require(total <= 100_000_000L) { "Fare is outside the supported range" }
        return total.toInt()
    }
}
