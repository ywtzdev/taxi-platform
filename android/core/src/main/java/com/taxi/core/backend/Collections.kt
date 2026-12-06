package com.taxi.core.backend

/**
 * Shared Appwrite collection and bucket identifiers (identical in both apps).
 * Brand-specific `DATABASE_ID` lives on [com.taxi.core.brand.BrandConfig.appwriteDatabaseId].
 */
object Collections {
    const val BUCKET_ID = "pickup_media_bucket"

    const val COL_USERS = "UserAccount"
    const val COL_DRIVERS = "DriverProfile"
    const val COL_ORDERS = "RideOrder"
    const val COL_TRIPS = "TripRecord"
    const val COL_CHATS = "ChatMessage"
    const val COL_SETTINGS = "AppSettings"
    const val COL_ACTIVE_DRIVERS = "ActiveDriverLocation"
    const val COL_TOPUPS = "TopUpRecord"
    const val COL_REDEEMS = "RedeemCode"
    const val COL_SYSTEM_COUNTERS = "SystemCounters"
    const val COL_APP_UPDATE = "AppUpdateSettings"
    const val COL_REGISTRATIONS = "RegistrationRequest"
    const val COL_TICKER_BANNER = "TickerBannerV1"
}
