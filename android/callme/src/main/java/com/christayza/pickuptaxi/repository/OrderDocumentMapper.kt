package com.christayza.pickuptaxi.repository

import com.taxi.core.core.domain.OrderStatus
import com.taxi.core.models.RideOrder

/** Maps the unchanged Appwrite RideOrder wire document into the Android domain model. */
object OrderDocumentMapper {
    private fun validPickup(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 &&
            !(lat == 0.0 && lng == 0.0)

    // Customer RideOrder persists mapLink while coordinates live in CustomerOrder.
    // Decode the numeric link emitted by CustomerHome; never geocode or follow URLs.
    private fun customerPickupFromLink(link: String): Pair<Double, Double>? = runCatching {
        val uri = java.net.URI(link.trim())
        if (uri.scheme != "https" || uri.userInfo != null ||
            uri.host?.lowercase() !in setOf("maps.google.com", "www.google.com", "google.com"))
            return@runCatching null
        val raw = uri.rawQuery.orEmpty().split("&").firstOrNull { it.substringBefore("=") == "q" }
            ?.substringAfter("=", "") ?: return@runCatching null
        val parts = java.net.URLDecoder.decode(raw, "UTF-8").split(",")
        if (parts.size != 2) return@runCatching null
        val lat = parts[0].trim().toDoubleOrNull() ?: return@runCatching null
        val lng = parts[1].trim().toDoubleOrNull() ?: return@runCatching null
        if (validPickup(lat, lng)) lat to lng else null
    }.getOrNull()

    fun fromWire(data: Map<String, Any>, documentId: String): RideOrder {
        val excludedDrivers = (data["excludedDriverIds"] as? List<*>)
            ?.mapNotNull { value -> value?.toString() }
            .orEmpty()

        val wireLat = (data["pickupLat"] as? Number)?.toDouble() ?: 0.0
        val wireLng = (data["pickupLng"] as? Number)?.toDouble() ?: 0.0
        val linkedPickup = if (data["customerPortalOrder"] == true && !validPickup(wireLat, wireLng))
            customerPickupFromLink(data["mapLink"] as? String ?: "") else null
        return RideOrder(
            id = documentId,
            transferId = data["transferId"] as? String ?: "",
            transferDirection = data["transferDirection"] as? String ?: "",
            transferOrigin = data["transferOrigin"] as? String ?: "",
            transferDestination = data["transferDestination"] as? String ?: "",
            transferStatus = data["transferStatus"] as? String ?: "",
            transferRideStage = data["transferRideStage"] as? String ?: "",
            transferCreatorPhone = data["transferCreatorPhone"] as? String ?: "",
            transferCommissionKind = data["transferCommissionKind"] as? String ?: "",
            transferCommissionKs = (data["transferCommissionKs"] as? Number)?.toInt() ?: 0,
            transferDriverPhone = data["transferDriverPhone"] as? String ?: "",
            customerName = data["customerName"] as? String ?: "",
            customerPhone = data["customerPhone"] as? String ?: "",
            pickupAddress = data["pickupAddress"] as? String ?: "",
            dropoffAddress = data["dropoffAddress"] as? String ?: "",
            mapLink = data["mapLink"] as? String ?: "",
            pickupMapLink = data["pickupMapLink"] as? String ?: "",
            dropoffMapLink = data["dropoffMapLink"] as? String ?: "",
            audioBase64 = data["audioBase64"] as? String ?: "",
            pickupLat = linkedPickup?.first ?: wireLat,
            pickupLng = linkedPickup?.second ?: wireLng,
            status = if (
                (data["iceOrder"] as? Boolean ?: false) ||
                (data["status"] as? String).orEmpty().trim().lowercase() in setOf("frozen", "ice", "iced")
            ) OrderStatus.CANCELLED.wireValue
            else (data["status"] as? String ?: OrderStatus.PENDING.wireValue),
            acceptedBy = data["acceptedBy"] as? String ?: "",
            acceptedByName = data["acceptedByName"] as? String ?: "",
            createdBy = data["createdBy"] as? String ?: "",
            creatorId = data["creatorId"] as? String ?: "",
            creatorName = data["creatorName"] as? String ?: "",
            acceptedById = data["acceptedById"] as? String ?: "",
            iceOrder = false, // legacy ice/frozen is represented only by status=cancelled
            cost = (data["cost"] as? Number)?.toInt() ?: 0,
            timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
            isManualTrip = data["isManualTrip"] as? Boolean ?: false,
            visibleOrderId = data["visibleOrderId"] as? String ?: "",
            isDongOrder = data["isDongOrder"] as? Boolean ?: false,
            dongPrice = (data["dongPrice"] as? Number)?.toInt() ?: 0,
            distanceOver100m = data["distanceOver100m"] as? Boolean ?: false,
            excludedDriverIds = excludedDrivers,
            serviceFee = (data["serviceFee"] as? Number)?.toInt() ?: 0,
            isAdminOrder = data["isAdminOrder"] as? Boolean ?: false,
            carNo = data["carNo"] as? String ?: "",
            appCommission = (data["appCommission"] as? Number)?.toInt() ?: 0,
            adminOrderCommission = (data["adminOrderCommission"] as? Number)?.toInt() ?: 0,
            domeFee = (data["domeFee"] as? Number)?.toInt() ?: 0,
            customerDemandFare = (data["customerDemandFare"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            customServiceFee = (data["customServiceFee"] as? Number)?.toInt() ?: 0,
            orderDisplayIdV2 = data["orderDisplayIdV2"] as? String ?: "",
            orderIdSchemeVersion = (data["orderIdSchemeVersion"] as? Number)?.toInt() ?: 0,
            isLocked = data["isLocked"] as? Boolean ?: false,
            isScheduled = data["isScheduled"] as? Boolean ?: false,
            scheduledAt = (data["scheduledAt"] as? Number)?.toLong() ?: 0L,
            alertRevision = (data["alertRevision"] as? Number)?.toInt() ?: 0,
            alertRequestedAt = (data["alertRequestedAt"] as? Number)?.toLong() ?: 0L,
            alertExpiresAt = (data["alertExpiresAt"] as? Number)?.toLong() ?: 0L,
            scheduledReminderSentAt = (data["scheduledReminderSentAt"] as? Number)?.toLong() ?: 0L,
            dispatchRevision = (data["dispatchRevision"] as? Number)?.toInt() ?: 0,
            dispatchType = data["dispatchType"] as? String ?: "LEGACY",
            dispatchCenterLat = (data["dispatchCenterLat"] as? Number)?.toDouble() ?: 0.0,
            dispatchCenterLng = (data["dispatchCenterLng"] as? Number)?.toDouble() ?: 0.0,
            dispatchCenterName = data["dispatchCenterName"] as? String ?: "",
            dispatchCenterSource = data["dispatchCenterSource"] as? String ?: "",
            dispatchCenterRef = data["dispatchCenterRef"] as? String ?: "",
            dispatchStartedAt = (data["dispatchStartedAt"] as? Number)?.toLong() ?: 0L,
            dispatchWave = data["dispatchWave"] as? String ?: "",
            dispatchHasClaim = data["dispatchHasClaim"] as? Boolean ?: false,
            dispatchClaimRevealAt = (data["dispatchClaimRevealAt"] as? Number)?.toLong() ?: 0L,
            customerPortalOrder = data["customerPortalOrder"] as? Boolean ?: false,
            paymentMethod = data["paymentMethod"] as? String ?: "CASH",
            customerNote = data["customerNote"] as? String ?: "",
            specialPricingJson = data["specialPricingJson"] as? String ?: "",
            requestedVehicleClass = data["requestedVehicleClass"] as? String ?: "OTHERS",
            audioDurationMs = (data["audioDurationMs"] as? Number)?.toLong() ?: 0L,
            multiStopRevision = (data["multiStopRevision"] as? Number)?.toInt() ?: 0,
            multiStopArmed = data["multiStopArmed"] as? Boolean ?: false,
            multiStopCompletedStops = (data["multiStopCompletedStops"] as? Number)?.toInt() ?: 0,
            multiStopChargeUnits = (data["multiStopChargeUnits"] as? Number)?.toInt() ?: 0,
            multiStopActiveStop = (data["multiStopActiveStop"] as? Number)?.toInt() ?: 0,
            multiStopAnchorLat = (data["multiStopAnchorLat"] as? Number)?.toDouble() ?: 0.0,
            multiStopAnchorLng = (data["multiStopAnchorLng"] as? Number)?.toDouble() ?: 0.0,
            multiStopArrivedAt = (data["multiStopArrivedAt"] as? Number)?.toLong() ?: 0L,
            multiStopUpdatedAt = (data["multiStopUpdatedAt"] as? Number)?.toLong() ?: 0L,
            multiStopUnitRate = (data["multiStopUnitRate"] as? Number)?.toInt() ?: 0,
            multiStopTotalWaitingSeconds = (data["multiStopTotalWaitingSeconds"] as? Number)?.toInt() ?: 0
        )
    }
}
