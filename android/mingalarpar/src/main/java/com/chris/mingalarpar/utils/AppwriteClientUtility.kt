package com.chris.mingalarpar.utils

import android.content.Context
import io.appwrite.Client
import com.chris.mingalarpar.core.backend.AuthenticatedDatabases
import com.chris.mingalarpar.core.backend.AuthenticatedFunctions
import com.chris.mingalarpar.core.backend.AuthenticatedStorage
import com.chris.mingalarpar.core.backend.BackendRealtime
import com.chris.mingalarpar.core.backend.BackendTransport

object AppwriteClient {
    lateinit var appContext: Context
        private set
    lateinit var client: Client
        private set
    lateinit var databases: AuthenticatedDatabases
        private set
    lateinit var functions: AuthenticatedFunctions
        private set
    lateinit var realtime: BackendRealtime
        private set
    lateinit var storage: AuthenticatedStorage
        private set

    var ENDPOINT: String = ""
        private set
    var PROJECT_ID: String = ""
        private set

    const val DATABASE_ID = "mingalarpartaxi"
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

    fun init(context: Context, endpoint: String, projectId: String) {
        appContext = context.applicationContext
        ENDPOINT = endpoint
        PROJECT_ID = projectId

        client = Client(context)
            .setEndpoint(endpoint)
            .setProject(projectId)

        BackendTransport.initialize()
        BackendTransport.configure(client)
        databases = AuthenticatedDatabases(client)
        functions = AuthenticatedFunctions(client)
        realtime = BackendRealtime()
        storage = AuthenticatedStorage(client)
    }
}
