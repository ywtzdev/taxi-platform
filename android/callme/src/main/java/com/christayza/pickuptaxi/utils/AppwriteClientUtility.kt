package com.christayza.pickuptaxi.utils

import android.content.Context
import io.appwrite.Client
import io.appwrite.services.Databases
import io.appwrite.services.Functions
import io.appwrite.services.Realtime
import io.appwrite.services.Storage

object AppwriteClient {
    // callme-core identifies the caller of database / storage / realtime requests by the business-ops
    // session token (header X-Callme-Session). One OkHttp interceptor adds it to every request of the main
    // client, including the realtime WebSocket handshake. Business-ops calls keep sending the token in
    // their body through the isolated executor, as before.
    const val SESSION_HEADER = "X-Callme-Session"

    private fun installSessionHeader(client: Client) {
        runCatching {
            val field = Client::class.java.getField("http")
            val base = field.get(client) as okhttp3.OkHttpClient
            field.set(client, base.newBuilder()
                .pingInterval(25, java.util.concurrent.TimeUnit.SECONDS)
                .addInterceptor(com.taxi.core.backend.AppwriteSdkErrorNormalizer.interceptor)
                .addInterceptor { chain ->
                val token = com.christayza.pickuptaxi.core.backend.V39BackendSession.cachedTokenOrNull() ?: runCatching {
                    kotlinx.coroutines.runBlocking {
                        com.christayza.pickuptaxi.core.backend.V39BackendSession.requireToken()
                    }
                }.getOrNull().orEmpty()  // not logged in -> anonymous request (registration, update check)
                val request = chain.request()
                val sentAt = System.currentTimeMillis()
                val response = chain.proceed(if (token.isBlank()) request else request.newBuilder().header(SESSION_HEADER, token).build())
                ServerClock.observe(response.header("Date"), sentAt, System.currentTimeMillis())
                response
            }.build())
        }.onFailure { android.util.Log.e("AppwriteClient", "session header not installed", it) }
    }

    lateinit var appContext: Context
        private set
    lateinit var client: Client
        private set
    lateinit var databases: Databases
        private set
    lateinit var functions: Functions
        private set
    lateinit var realtime: Realtime
        private set
    lateinit var storage: Storage
        private set

    var ENDPOINT: String = ""
        private set
    var PROJECT_ID: String = ""
        private set

    const val DATABASE_ID = "callmetaxi"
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

        installSessionHeader(client)
        databases = Databases(client)
        functions = Functions(client)
        realtime = Realtime(client)
        storage = Storage(client)
    }
}
