package com.chris.mingalarpar.viewmodels.meter

import android.content.Context
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.RoutePoint
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.core.compat.BackendCapabilityRegistry
import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId
import com.chris.mingalarpar.feature.trips.domain.TripSettlementUseCase
import com.chris.mingalarpar.repository.TripSettlementProof
import com.chris.mingalarpar.utils.CommissionRules
import com.taxi.core.utils.FareEngine
import com.chris.mingalarpar.utils.LocationTracker
import com.chris.mingalarpar.utils.PrivateChatSystemEventCoordinator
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
            val customerDemand = if (customerFixed) state.totalExtraChargesFare else 0
            if (customerFixed) {
                val confirmed = com.chris.mingalarpar.core.backend.V39BusinessApi.call("CUSTOMER_DEMAND_UPDATE",
                    JSONObject().put("orderId", completedOrder!!.id).put("demandFare", customerDemand)
                        .put("summary", state.extraChargesMap.filterValues { it > 0 }.entries.joinToString(", ") { "${it.key} x${it.value}" }))
                check(confirmed.optInt("demandFare", -1) == customerDemand) { "Demand မအတည်ပြုရသေးပါ" }
            }
            val pricing = if (customerFixed) FareEngine.PricingSnapshot(0, 0, 0, "CUSTOMER_FIXED", emptyMap()) else state.pricing
            val breakdown = FareEngine.calculate(
                distanceKm = state.trackingDistance,
                waitingSeconds = state.accumulatedWaitSeconds,
                extraCounts = if (customerFixed) emptyMap() else state.extraChargesMap,
                pricing = pricing
            )
            check(customerFixed || state.accumulatedWaitingFare == breakdown.waitingFare) { "Waiting fare changed during finalization" }
            check(customerFixed || state.totalExtraChargesFare == breakdown.extraFare) { "Extra charge total changed during finalization" }

            val isManualTrip = state.trackingType == "MANUAL"
            // RideOrder.isAdminOrder and its stored commission are immutable order-time
            // financial facts. Never reclassify an App Order from the creator's current
            // role and never import CallMe's user-ID-bound receipt exemption into Mingalar.
            // Driver / Monitor / Admin / SuperAdmin remain role-neutral: the server still
            // authorizes only the exact accepted operator through acceptedById.
            val effectiveIsAdminOrder = completedOrder?.isAdminOrder == true || isManualTrip
            val adminCommission = if (isManualTrip) {
                settings.adminOrderFee.coerceAtLeast(0)
            } else {
                completedOrder?.adminOrderCommission?.coerceAtLeast(0) ?: 0
            }
            val settlementAdminCommission = adminCommission
            val driverCommission = if (customerOrder) 0 else (completedOrder?.serviceFee ?: state.serviceFee).coerceAtLeast(0)
            val customCommission = if (customerOrder) 0 else completedOrder?.customServiceFee?.coerceAtLeast(0) ?: 0
            val creatorCommission = if (customerOrder) settlementAdminCommission else CommissionRules.slipCreatorCommission(
                isManualTrip = isManualTrip,
                isAdminOrder = effectiveIsAdminOrder,
                adminOrderCommission = settlementAdminCommission,
                driverCommission = driverCommission,
                customCommission = customCommission
            )
            val fareSubtotal = if (state.isDongOrder) {
                if (customerFixed) safeFareSum(completedOrder!!.dongPrice, customerDemand) else safeFareSum(state.dongPrice, breakdown.extraFare)
            } else {
                breakdown.meterSubtotal
            }
            val finalFare = safeFareSum(fareSubtotal, creatorCommission)
            check(customerFixed || state.trackingFare == fareSubtotal) { "Displayed fare changed during finalization" }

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
            // Manual and App receipts must use the SAME canonical order identity
            // as server settlement/cleanup. A timestamp key orphaned manual rides
            // and made the immutable wallet receipt disagree with the server.
            val settlementKey = completedOrder?.id?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Active trip order is unavailable for settlement")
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
                demandFare = customerDemand,
                minusStops = 0,
                minusDemandFare = 0,
                extraChargesMap = if (customerFixed) emptyMap() else state.extraChargesMap,
                extraChargesRemovedMap = if (customerFixed) emptyMap() else state.extraChargesRemovedMap,
                totalExtraChargesFare = breakdown.extraFare,
                startLat = state.startLatLng?.latitude ?: 0.0,
                startLng = state.startLatLng?.longitude ?: 0.0,
                endLat = finalLat,
                endLng = finalLng,
                routePath = state.currentRoutePath.map { RoutePoint(it.latitude, it.longitude) },
                timestamp = now,
                isManualTrip = isManualTrip,
                isDongOrder = state.isDongOrder,
                dongPrice = if (customerFixed) completedOrder!!.dongPrice else state.dongPrice,
                visibleOrderId = completedOrder?.visibleOrderId.orEmpty(),
                appCommission = (completedOrder?.appCommission ?: settings.appCommission).coerceAtLeast(0),
                serviceFee = driverCommission,
                customServiceFee = customCommission,
                isAdminOrder = effectiveIsAdminOrder,
                adminOrderCommission = settlementAdminCommission,
                domeFee = completedOrder?.domeFee?.coerceAtLeast(0) ?: 0,
                fareAuditJson = if (customerOrder) JSONObject()
                    .put("customerPortalOrder", true).put("customerCommissionKs", settlementAdminCommission)
                    .toString() else "",
                orderDisplayIdV2 = orderDisplayIdV2,
                orderIdSchemeVersion = if (orderDisplayIdV2.isNotBlank()) 2 else 0
            )
            val settlementStartedAt = android.os.SystemClock.elapsedRealtime()
            val settlement = settleTrip(
                context = applicationContext,
                trip = trip,
                proof = TripSettlementProof(
                    rideOrderId = if (isManualTrip) completedOrder?.id.orEmpty() else "",
                    startFare = if (state.isDongOrder) 0 else breakdown.startFare,
                    ratePerKm = pricing.ratePerKm,
                    distanceSteps100m = breakdown.distanceSteps100m,
                    waitingSeconds = if (customerFixed) 0 else state.accumulatedWaitSeconds,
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

        // onComplete(result) already ran above, so cleanup cannot delay the settled slip.
        if (settledTrip != null && state.trackingType == "MANUAL") {
            val manualOrderId = completedOrder?.takeIf { it.isManualTrip }?.id
                ?.takeIf { it.isNotBlank() }
                ?: fallbackManualOrderId.trim()
            if (manualOrderId.isNotBlank()) {
                com.chris.mingalarpar.repository.ManualActiveTripCoordinator.finishAsync(manualOrderId)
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
