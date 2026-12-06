package com.christayza.pickuptaxi.utils

import com.christayza.pickuptaxi.feature.orders.domain.OrderDisplayId

import android.location.Location
import android.util.Log
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.taxi.core.models.RideOrder
import java.security.MessageDigest
import java.util.Locale

/**
 *
 * A single idempotent writer for the private-chat trip lifecycle. User actions
 * (accept/start/distance/finish) must never crash or block the UI because of a
 * chat side effect. Each event uses a deterministic Appwrite document id, so an
 * app restart or retry cannot create a duplicate system message.
 */
object PrivateChatSystemEventCoordinator {
    private const val TAG = "PrivateChatSystem"
    private const val ACCEPT_LOCATION_MAX_AGE_MS = 120_000L
    private const val ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS = 30_000L
    private const val ACCEPT_LOCATION_MAX_ACCURACY_METERS = 500f
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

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

    fun enqueueCustomerContactReminder(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        if (orderId.isBlank() || driverPhone.isBlank()) return
        scope.launch {
            publish(
                orderId = orderId,
                event = "customer_contact_required",
                text = "Customer နှင့် ချိတ်ဆက်ပေးရန် လိုအပ်ပါသည်",
                type = "customer_contact_required",
                driverUserId = driverUserId,
                driverPhone = driverPhone,
                driverName = driverName
            )
        }
    }

    fun enqueueCustomerContacting(
        orderId: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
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
        // Active Taxi map is backed by ActiveDriverLocation. Prefer the same
        // fresh server fix so the marker and acceptance link share one authority.
        // Only fall back to a fresh local fix; never use stale cached GPS.
        val coordinates = loadFreshPresenceCoordinates(driverPhone)
            ?: validFreshLocalCoordinates(location)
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

    fun enqueueAcceptedExactSnapshot(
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
                coordinates = coordinates,
                overwriteExistingAccepted = true
            )
        }
    }

    private suspend fun sendAcceptedResolved(
        order: RideOrder,
        driverUserId: String,
        driverPhone: String,
        driverName: String,
        coordinates: Pair<Double, Double>?,
        overwriteExistingAccepted: Boolean = false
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
            driverName = driverName,
            overwriteExisting = overwriteExistingAccepted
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
        driverName: String,
        overwriteExisting: Boolean = false
    ) {
        if (orderId.isBlank()) return
        val timestamp = System.currentTimeMillis()
        val customId = "system:$event:$orderId"
        val documentId = deterministicDocumentId(orderId, event)
        val data = mapOf(
            "customId" to customId,
            "chatCategory" to "private_messages",
            "channelId" to orderId,
            "senderId" to "system",
            "senderPhone" to "System",
            "senderName" to "System",
            "senderRole" to "System",
            "text" to text,
            "message" to text,
            "imageBase64" to "",
            "audioBase64" to "",
            "timestamp" to timestamp,
            "isRead" to false,
            "type" to type
        )

        for (attempt in 0..2) {
            try {
                // Federated system notices are server-owned. Preserve the native
                // writer for native orders; never bypass the transfer sender guard.
                val orderDocument = try {
                    AppwriteClient.databases.getDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_ORDERS,
                        documentId = orderId
                    )
                } catch (error: io.appwrite.exceptions.AppwriteException) {
                    // A settled manual trip may already have removed its RideOrder.
                    // Preserve its original completion notice; transferred history
                    // cannot be deleted by the server.
                    if (error.code == 404) null else throw error
                }
                if (orderDocument?.data?.get("transferId")?.toString().orEmpty().isNotBlank()) {
                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        "ORDER_SYSTEM_EVENT", org.json.JSONObject().put("orderId", orderId)
                            .put("event", if (event == "customer_contact_required") "contact_required" else event)
                            .apply {
                                // A transferred order's message is written by the server: hand it the same
                                // acceptance fix the local message carries, so its location link is not lost.
                                if (event == "accepted") Regex("""q=(-?\d+\.\d+),(-?\d+\.\d+)""").find(text)?.let { match ->
                                    put("acceptanceLat", match.groupValues[1].toDouble())
                                    put("acceptanceLng", match.groupValues[2].toDouble())
                                }
                            }
                    )
                    break
                }
                AppwriteClient.databases.createDocument(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_CHATS,
                    documentId = documentId,
                    data = data
                )
                break
            } catch (error: Exception) {
                if (isDuplicate(error)) {
                    if (overwriteExisting) {
                        runCatching {
                            AppwriteClient.databases.updateDocument(
                                databaseId = AppwriteClient.DATABASE_ID,
                                collectionId = AppwriteClient.COL_CHATS,
                                documentId = documentId,
                                data = data
                            )
                        }.onFailure {
                            Log.w(TAG, "Could not correct exact $event snapshot for $orderId", it)
                        }
                    }
                    break
                }
                if (attempt == 2) {
                    Log.e(TAG, "Could not publish $event for $orderId", error)
                } else {
                    delay(500L * (attempt + 1))
                }
            }
        }
        // Push for this chat event is sent by the server (event function), not by the app.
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

    private suspend fun loadPresenceCoordinates(driverPhone: String): Coordinates? =
        loadPresenceCoordinatesInternal(driverPhone, requireFresh = false)

    private suspend fun loadFreshPresenceCoordinates(driverPhone: String): Coordinates? =
        loadPresenceCoordinatesInternal(driverPhone, requireFresh = true)

    private suspend fun loadPresenceCoordinatesInternal(
        driverPhone: String,
        requireFresh: Boolean
    ): Coordinates? {
        if (driverPhone.isBlank()) return null
        return runCatching {
            val row = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_ACTIVE_DRIVERS,
                queries = listOf(Query.equal("phone", driverPhone), Query.limit(1))
            ).documents.firstOrNull() ?: return@runCatching null

            if (requireFresh) {
                val lastUpdated = (row.data["lastUpdated"] as? Number)?.toLong() ?: 0L
                if (!isFreshAcceptanceTimestamp(lastUpdated)) return@runCatching null
            }

            validCoordinates(
                (row.data["lat"] as? Number)?.toDouble(),
                (row.data["lng"] as? Number)?.toDouble()
            )
        }.getOrNull()
    }

    private fun validFreshLocalCoordinates(location: Location?): Coordinates? {
        location ?: return null
        if (!isFreshAcceptanceTimestamp(location.time)) return null
        if (location.hasAccuracy() &&
            location.accuracy > ACCEPT_LOCATION_MAX_ACCURACY_METERS
        ) return null
        return validCoordinates(location.latitude, location.longitude)
    }

    private fun isFreshAcceptanceTimestamp(timestampMs: Long): Boolean {
        if (timestampMs <= 0L) return false
        val now = System.currentTimeMillis()
        if (timestampMs > now + ACCEPT_LOCATION_MAX_FUTURE_SKEW_MS) return false
        return now - timestampMs <= ACCEPT_LOCATION_MAX_AGE_MS
    }

    private fun deterministicDocumentId(orderId: String, event: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$orderId|$event".toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(28)
        return "sys_$digest"
    }

    private fun isDuplicate(error: Exception): Boolean {
        val message = error.message.orEmpty()
        return message.contains("already exists", ignoreCase = true) ||
            message.contains("409")
    }
}
