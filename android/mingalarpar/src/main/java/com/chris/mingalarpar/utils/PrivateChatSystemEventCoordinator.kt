package com.chris.mingalarpar.utils

import com.chris.mingalarpar.feature.orders.domain.OrderDisplayId

import android.location.Location
import android.util.Log
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.core.backend.V39BusinessApi
import org.json.JSONObject
import java.util.Locale

/**
 *
 * A single server-command adapter for the private-chat trip lifecycle. User actions
 * (accept/start/distance/finish) must never crash or block the UI because of a
 * chat side effect. The server validates the acting driver, derives the message
 * and deduplicates event IDs. Clients cannot write arbitrary system messages.
 */
object PrivateChatSystemEventCoordinator {
    private const val TAG = "PrivateChatSystem"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

        private const val CUSTOMER_CONTACT_WARNING_INTERVAL_MS = 15_000L
    private val customerContactWarningJobs =
        java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val customerContactingOrders =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val customerContactWarningLock = Any()

    fun enqueueAccepted(
        order: RideOrder,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        location: Location? = LocationTracker.currentLocation.value
    ) {
        scope.launch { sendAccepted(order, driverUserId, driverPhone, driverName, location) }
    }

    fun enqueueArrived(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        latitude: Double,
        longitude: Double
    ) {
        scope.launch { sendArrived(orderId, driverUserId, driverPhone, driverName, latitude, longitude) }
    }

    fun enqueueDeparted(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        scope.launch { sendDeparted(orderId, driverUserId, driverPhone, driverName) }
    }

    fun enqueueCompleted(
        orderId: String,
        fare: Int,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        latitude: Double,
        longitude: Double
    ) {
        scope.launch {
            sendCompleted(orderId, fare, driverUserId, driverPhone, driverName, latitude, longitude)
        }
    }

        fun enqueueCustomerContactRequiredWarningLoop(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        if (orderId.isBlank() || driverPhone.isBlank()) return
        val owner = SessionEventGate.snapshot() ?: return
        if (owner.phone != driverPhone || owner.userId != driverUserId) return
        if (customerContactingOrders.contains(orderId)) return

        synchronized(customerContactWarningLock) {
            if (customerContactingOrders.contains(orderId)) return
            if (customerContactWarningJobs[orderId]?.isActive == true) return

            val job = scope.launch {
                try {
                    while (!customerContactingOrders.contains(orderId)) {
                        // The loop is started only after the accepted Private Chat publish returns.
                        // Therefore this first delay is the requested 15-second countdown.
                        kotlinx.coroutines.delay(CUSTOMER_CONTACT_WARNING_INTERVAL_MS)
                        if (!SessionEventGate.isCurrent(owner.epoch)) break
                        if (customerContactingOrders.contains(orderId)) break
                        val live = runCatching {
                            AppwriteClient.databases.getDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_ORDERS,
                                documentId = orderId
                            ).data
                        }.getOrNull() ?: break
                        if (live["iceOrder"] == true || !PrivateOrderNotificationPolicy.warningAllowed(
                                live["status"]?.toString().orEmpty(), driverPhone,
                                live["acceptedBy"]?.toString().orEmpty(), live["createdBy"]?.toString().orEmpty())) break

                        val slot = System.currentTimeMillis() / CUSTOMER_CONTACT_WARNING_INTERVAL_MS
                        publish(
                            orderId = orderId,
                            event = "customer_contact_required_warning_v3_$slot",
                            text = "Warning!!\nCustomer နဲ့ ချိတ်ဆက်ပေးရန်လိုအပ်ပါသည်",
                            type = "customer_contact_required_warning",
                            driverUserId = driverUserId,
                            driverPhone = driverPhone,
                            driverName = driverName
                        )
                    }
                } finally {
                    customerContactWarningJobs.remove(orderId)
                }
            }
            customerContactWarningJobs[orderId] = job
        }
    }

    fun stopCustomerContactRequiredWarnings(orderId: String) {
        if (orderId.isBlank()) return
        customerContactingOrders.add(orderId)
        customerContactWarningJobs.remove(orderId)?.cancel()
    }

    fun enqueueCustomerContacting(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        stopCustomerContactRequiredWarnings(orderId)
        scope.launch {
            publish(
                orderId = orderId,
                event = "customer_contacting",
                text = "Customer နှင့် ချိတ်ဆက်နေပါသည်။",
                type = "customer_contacting",
                driverUserId = driverUserId,
                driverPhone = driverPhone,
                driverName = driverName
            )
        }
    }

    private suspend fun sendAccepted(
        order: RideOrder,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        location: Location? = LocationTracker.currentLocation.value
    ) {
        val coordinates = resolveAcceptanceCoordinates(driverPhone, location)
        sendAcceptedResolved(
            order = order,
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName,
            coordinates = coordinates
        )
    }

    suspend fun resolveAcceptanceCoordinates(
        driverPhone: String,
        location: Location? = LocationTracker.currentLocation.value
    ): Pair<Double, Double>? {
        val coordinates =
            validCoordinates(location?.latitude, location?.longitude)
                ?: loadPresenceCoordinates(driverPhone)
        return coordinates?.let { it.latitude to it.longitude }
    }

    fun enqueueAcceptedResolved(
        order: RideOrder,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        coordinates: Pair<Double, Double>?
    ) {
        scope.launch {
            sendAcceptedResolved(
                order = order,
                driverUserId = driverUserId,
                driverPhone = driverPhone,
                driverName = driverName,
                coordinates = coordinates
            )
        }
    }

    private suspend fun sendAcceptedResolved(
        order: RideOrder,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        coordinates: Pair<Double, Double>?
    ) {
        val displayId = OrderDisplayId.tokenForOrder(order)
        val body = buildString {
            append("Order ID $displayId ကို user ID $driverUserId က လက်ခံလိုက်ပါပြီ")
            appendLocation(coordinates?.let { Coordinates(it.first, it.second) })
        }
        publish(
            orderId = order.id,
            event = "accepted",
            text = body,
            type = "order_accepted",
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName
        )
        // Start countdown only after the accepted Order Private Chat publish above has returned.
        enqueueCustomerContactRequiredWarningLoop(
            orderId = order.id,
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName
        )
    }

    private suspend fun sendArrived(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        latitude: Double,
        longitude: Double
    ) {
        val coordinates = validCoordinates(latitude, longitude)
            ?: loadPresenceCoordinates(driverPhone)
        val body = buildString {
            append("ရောက်ရှိစောင့်ဆိုင်းနေပါသည်။")
            appendLocation(coordinates)
        }
        publish(
            orderId = orderId,
            event = "arrived",
            text = body,
            type = "driver_arrived",
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName
        )
    }

    private suspend fun sendDeparted(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        publish(
            orderId = orderId,
            event = "departed_50m",
            text = "စတင်ထွက်ခွာပါပြီ။",
            type = "trip_departed",
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName
        )
    }

    private suspend fun sendCompleted(
        orderId: String,
        fare: Int,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        latitude: Double,
        longitude: Double
    ) {
        val coordinates = validCoordinates(latitude, longitude)
            ?: validCoordinates(LocationTracker.currentLocation.value?.latitude, LocationTracker.currentLocation.value?.longitude)
            ?: loadPresenceCoordinates(driverPhone)
        val body = buildString {
            append("ခရီးစဉ်ပြီးဆုံးပါပြီ၊ ကျသင့်ငွေ ${fare.coerceAtLeast(0)} Ks။")
            appendLocation(coordinates)
        }
        publish(
            orderId = orderId,
            event = "completed",
            text = body,
            type = "trip_completed",
            driverUserId = driverUserId,
            driverPhone = driverPhone,
            driverName = driverName
        )
    }

    private suspend fun publish(
        orderId: String,
        event: String,
        text: String,
        type: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        if (orderId.isBlank()) return
        val owner = SessionEventGate.snapshot() ?: return
        if (owner.phone != driverPhone || owner.userId != driverUserId) return
        val serverEvent = if (event.startsWith("customer_contact_required_warning_v3_")) "contact_required" else event
        val keyEvent = if (serverEvent == "contact_required") "$serverEvent:${System.currentTimeMillis() / CUSTOMER_CONTACT_WARNING_INTERVAL_MS}" else serverEvent
        // Never send the caller's text/fare/name/location as a trusted system event.
        // Canonical persisted order/presence and session identity are authoritative.
        runCatching {
            V39BusinessApi.call("ORDER_SYSTEM_EVENT", JSONObject().put("orderId", orderId)
                .put("event", serverEvent).put("operationKey", "order-event:$orderId:$keyEvent"),
                expectedSessionEpoch = owner.epoch)
        }.onFailure {
            Log.w(TAG, "Order event publication failed: $serverEvent")
        }
    }

    private data class Coordinates(val latitude: Double, val longitude: Double)

    private fun StringBuilder.appendLocation(coordinates: Coordinates?) {
        if (coordinates == null) return
        append("\n📍 https://maps.google.com/?q=")
        append(String.format(Locale.US, "%.6f,%.6f", coordinates.latitude, coordinates.longitude))
    }

    private fun validCoordinates(latitude: Double?, longitude: Double?): Coordinates? {
        if (latitude == null || longitude == null) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        if (latitude == 0.0 && longitude == 0.0) return null
        return Coordinates(latitude, longitude)
    }

    private suspend fun loadPresenceCoordinates(driverPhone: String): Coordinates? {
        if (driverPhone.isBlank()) return null
        return runCatching {
            val row = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(Query.equal("phone", driverPhone), Query.limit(1))
            ).documents.firstOrNull() ?: return@runCatching null
            validCoordinates(
                (row.data["lat"] as? Number)?.toDouble(),
                (row.data["lng"] as? Number)?.toDouble()
            )
        }.getOrNull()
    }

}
