package com.taxi.core.models

import androidx.annotation.Keep
import com.taxi.core.brand.Brand

object SharedTrackingData {
    var distance = 0.0
    var fare = 0
    var isTracking = false
}

@Keep
data class CustomPriceSlot(
    val id: String = java.util.UUID.randomUUID().toString(),
    val startTime: Int = 0,
    val endTime: Int = 0,
    val perKmRate: Int = 0,
    val extraChargeStart: Int = 0
)

@Keep
data class AppSettings(
    var perKmRate: Int = 1000,
    var waitingRatePerMin: Int = 150,
    var extraChargeStart: Int = 7000,
    var demandFee: Int = 1000,
    var nightPerKmRate: Int = 1500,
    var nightExtraChargeStart: Int = 10000,
    var nightDemandFee: Int = 1500,
    var nightStartTime: Int = 0,
    var nightEndTime: Int = 4,
    var extraDropOffRate: Int = 1000,
    var extraCargoRate: Int = 1000,
    var extraPassengerRate: Int = 1000,
    var petRate: Int = 1000,
    var tollGateRate: Int = 500,
    var riverCrossingRate: Int = 0,
    var busInterchangeRate: Int = 1000,
    var airportRate: Int = 2000,
    var highDemandRate: Int = 1000,
    var threeWheelStandRate: Int = 2000,
    var roundTripRate: Int = 2000,
    var appCommission: Int = 0,
    var adminOrderFee: Int = 0,
    var orderIdV2Enabled: Boolean = false,
    var financeV2Enabled: Boolean = false,
    var cashWithdrawalEnabled: Boolean = false,
    var adminCommissionEnabled: Boolean = false,
    var customSlots: List<CustomPriceSlot> = emptyList(),
    val customExtraCharges: List<Pair<String, Int>> = emptyList(),
    val driverExtraSlot1Name: String = "",
    val driverExtraSlot1Price: Int = 0,
    val driverExtraSlot2Name: String = "",
    val driverExtraSlot2Price: Int = 0
)

@Keep
data class UserAccount(
    val objectId: String = "",
    val phone: String = "",
    val role: String = "User",
    val passcode: String = "",
    val firstLogin: Boolean = true,
    val userId: String = "",
    val balance: Int = 0,
    val cashWallet: Int = 0,
    val customerTripBalance: Int = 0,
    val vehicleClass: String = "",
    val driverName: String = "",
    val bannedUntil: Long = 0L,
    val coinBalance: Int = 0
)

@Keep
data class DriverProfile(
    var phone: String = "",
    var name: String = "",
    var licenseNo: String = "",
    var carType: String = "",
    var carNo: String = "",
    var township: String = "",
    var hasCng: Boolean = false,
    var profilePicBase64: String = "",
    val vehicleClass: String = ""
)

@Keep
data class TripRecord(
    var id: String = "", var driverPhone: String = "", var driverName: String = "",
    var driverId: String = "", var carNo: String = "", var startPoint: String = "",
    var endPoint: String = "", var startLat: Double = 0.0, var startLng: Double = 0.0,
    var endLat: Double = 0.0, var endLng: Double = 0.0, var distance: Double = 0.0,
    var cost: Int = 0, var date: String = "", var timestamp: Long = 0,
    var routePath: List<RoutePoint> = emptyList(), var startTime: Long = 0, var endTime: Long = 0,
    var waitingFare: Int = 0, var distanceFare: Int = 0, var isManualTrip: Boolean = false,
    var isDongOrder: Boolean = false, var dongPrice: Int = 0, var visibleOrderId: String = "",
    var demandFare: Int = 0, var locations: Int = 2, var minusStops: Int = 0, var minusDemandFare: Int = 0,
    var extraChargesMap: Map<String, Int> = emptyMap(),
    var extraChargesRemovedMap: Map<String, Int> = emptyMap(),
    var totalExtraChargesFare: Int = 0,
    var serviceFee: Int = 0,
    var appCommission: Int = 0,
    var customServiceFee: Int = 0,
    var isAdminOrder: Boolean = false,
    var adminOrderCommission: Int = 0,
    var domeFee: Int = 0,
    var fareAuditJson: String = "",
    var settlementVersion: String = "",
    var orderDisplayIdV2: String = "",
    var orderIdSchemeVersion: Int = 0,
    var requestedVehicleClass: String = Brand.config.defaultRequestedVehicleClass,
    var paymentMethod: String = "CASH",
    var coinAwarded: Int = 0
)

@Keep
data class RoutePoint(
    var lat: Double = 0.0,
    var lng: Double = 0.0
)

@Keep
data class ActiveDriverLocation(
    var phone: String = "", var lat: Double = 0.0, var lng: Double = 0.0, var bearing: Float = 0f, var lastUpdated: Long = 0, var isTracking: Boolean = false,
    var role: String = "Driver"
)

@Keep
data class RideOrder(
    val id: String = "",
    val customerName: String = "",
    val customerPhone: String = "",
    val pickupAddress: String = "",
    val dropoffAddress: String = "",
    val mapLink: String = "",
    val pickupMapLink: String = "",
    val dropoffMapLink: String = "",
    val audioBase64: String = "",
    val pickupLat: Double = 0.0,
    val pickupLng: Double = 0.0,
    val status: String = "pending",
    val acceptedBy: String = "",
    val acceptedByName: String = "",
    val createdBy: String = "",
    val creatorId: String = "",
    val creatorName: String = "",
    val acceptedById: String = "",
    val iceOrder: Boolean = false,
    val cost: Int = 0,
    val timestamp: Long = 0L,
    val isManualTrip: Boolean = false,
    val visibleOrderId: String = "",
    val isDongOrder: Boolean = false,
    val dongPrice: Int = 0,
    val distanceOver100m: Boolean = false,
    val excludedDriverIds: List<String> = emptyList(),
    val serviceFee: Int = 0,
    val isAdminOrder: Boolean = false,
    val carNo: String = "",
    val extraCharges: List<ExtraCharge> = emptyList(),
    val customServiceFee: Int = 0,
    val appCommission: Int = 0,
    val adminOrderCommission: Int = 0,
    val domeFee: Int = 0,
    /** CALLME_CUSTOMER_FIXED_DEMANDS_V1: demands the driver added to a fixed-price Customer trip (Ks). */
    val customerDemandFare: Int = 0,
    val orderDisplayIdV2: String = "",
    val orderIdSchemeVersion: Int = 0,
    val isLocked: Boolean = false,
    val isScheduled: Boolean = false,
    val scheduledAt: Long = 0L,
    val alertRevision: Int = 0,
    val alertRequestedAt: Long = 0L,
    val alertExpiresAt: Long = 0L,
    val scheduledReminderSentAt: Long = 0L,
    val dispatchRevision: Int = 0,
    val dispatchType: String = "LEGACY",
    val dispatchCenterLat: Double = 0.0,
    val dispatchCenterLng: Double = 0.0,
    val dispatchCenterName: String = "",
    val dispatchCenterSource: String = "",
    val dispatchCenterRef: String = "",
    val dispatchStartedAt: Long = 0L,
    val dispatchWave: String = "",
    val dispatchHasClaim: Boolean = false,
    val dispatchClaimRevealAt: Long = 0L,
    val customerPortalOrder: Boolean = false,
    val paymentMethod: String = "CASH",
    val customerNote: String = "",
    val requestedVehicleClass: String = Brand.config.defaultRequestedVehicleClass,
    val specialPricingJson: String = "",
    val audioDurationMs: Long = 0L,
    val multiStopRevision: Int = 0,
    val multiStopArmed: Boolean = false,
    val multiStopCompletedStops: Int = 0,
    val multiStopChargeUnits: Int = 0,
    val multiStopActiveStop: Int = 0,
    val multiStopAnchorLat: Double = 0.0,
    val multiStopAnchorLng: Double = 0.0,
    val multiStopArrivedAt: Long = 0L,
    val multiStopUpdatedAt: Long = 0L,
    val multiStopUnitRate: Int = 0,
    val multiStopTotalWaitingSeconds: Int = 0,
    val transferId: String = "",
    val transferDirection: String = "",
    val transferOrigin: String = "",
    val transferDestination: String = "",
    val transferStatus: String = "",
    val transferRideStage: String = "",
    val transferCreatorPhone: String = "",
    val transferCommissionKind: String = "",
    val transferCommissionKs: Int = 0,
    val transferDriverPhone: String = "",
    val dropoffLat: Double = 0.0,
    val dropoffLng: Double = 0.0
) {
    val driverName: String get() = acceptedByName
    val driverId: String get() = acceptedById
}

@Keep
data class ExtraCharge(
    val reason: String = "",
    val amount: Int = 0
)

@Keep
data class ChatMessage(
    var id: String = "",
    var senderId: String = "",
    var senderName: String = "",
    var senderPhone: String = "",
    var senderRole: String = "",
    var text: String = "",
    var message: String = "",
    var imageBase64: String = "",
    var audioBase64: String = "",
    var timestamp: Long = 0L,
    var type: String = "text",
    var isRead: Boolean = false,
    // Actual Appwrite document ID; customId remains the public message identity.
    val documentId: String = ""
)

@Keep
data class TopUpRecord(
    val id: String = "",
    val userId: String = "",
    val driverPhone: String = "",
    val amount: Int = 0,
    val paymentMethod: String = "",
    val slipUrl: String = "",
    val timestamp: Long = 0L,
    val status: String = "completed",
    val type: String = "deposit",
    val processedById: String = "",
    val processedByName: String = "",
    val targetName: String = "",
    val walletType: String = ""
)

data class RedeemCodeModel(
    val code: String = "",
    val amount: Int = 0,
    val status: String = "",
    val usedBy: String = "",
    val timestamp: Long = 0L,
    val createdById: String = "",
    val createdByName: String = ""
)

data class DriverAuditStats(
    val validDrivers: List<ActiveDriverLocation> = emptyList(),
    val activeCount: Int = 0,
    val trackingOn: Int = 0,
    val waiting: Int = 0,
    val offline: Int = 0
)
