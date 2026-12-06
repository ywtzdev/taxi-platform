package com.taxi.core.backend

import android.content.Context
import com.taxi.core.brand.Brand
import com.taxi.core.brand.BrandConfig
import com.taxi.core.brand.BrandStrings
import com.taxi.core.brand.CorePorts
import com.taxi.core.core.error.AppFailure
import com.taxi.core.core.error.toAppFailure
import com.taxi.core.models.RideOrder
import com.taxi.core.repository.ManualSettledVisibility
import com.taxi.core.session.SessionPort
import com.taxi.core.session.SessionStamp
import com.taxi.core.sync.AppSyncRequest
import com.taxi.core.sync.SyncPort
import io.appwrite.models.Document
import io.appwrite.models.DocumentList
import io.appwrite.models.File
import io.appwrite.models.InputFile
import io.appwrite.models.UploadProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class Phase4cPortsAndCollectionsTest {

    private fun brandConfig(brandId: String, databaseId: String): BrandConfig = object : BrandConfig {
        override val brandId = brandId
        override val displayName = brandId
        override val notificationPublicTitle = brandId
        override val prefsFile = "${brandId}Prefs"
        override val syncPrefsFile = "${brandId}Sync"
        override val commissionWalletAttribute = "balance"
        override val cashWalletCreditPresets = listOf(1000, 2000)
        override val appwriteEndpoint = "https://example.invalid/v1"
        override val appwriteProjectId = brandId
        override val appwriteDatabaseId = databaseId
        override val appVersionName = "1.8.1"
        override val appVersionCode = 60
        override val defaultRequestedVehicleClass = "OTHERS"
        override val frozenIsDistinctStatus = false
        override val superAdminActsAsAdmin = false
        override val acceptRoleSuffixAliases = false
        override val customerHomeInRoleRouting = false
        override val walletScreenRoute = "WALLET_SCREEN"
        override val routesCustomerAccountCreated = false
        override val generalChannelName = "$brandId Alerts"
        override val orderSoundRes = 1
        override val messageSoundRes = 2
        override val walletSoundRes = 3
        override val registrationChannelForCustomerCreated = false
        override val rootSafeDrawingPadding = false
        override val customerCarMarkerRotationOffsetDeg = 0f
        override val customerCanCancelAfterAccept = false
        override val strings = BrandStrings("Insufficient", "Invalid")
    }

    private class FakeBackendPort(var configured: Boolean = false) : BackendPort {
        var logoutCalls = 0
        override suspend fun call(action: String, payload: JSONObject, attachSession: Boolean, expectedSessionEpoch: String?): JSONObject = JSONObject()
        override fun isConfigured(): Boolean = configured
        override suspend fun logout() {
            logoutCalls++
            configured = false
        }
    }

    private class RecordingAppwritePort : AppwritePort {
        val listCalls = mutableListOf<Pair<String, String>>()
        val deletedFiles = mutableListOf<Pair<String, String>>()

        override val databases = object : AppwriteDatabasesPort {
            override suspend fun listDocuments(databaseId: String, collectionId: String, queries: List<String>?): DocumentList<Map<String, Any>> {
                listCalls.add(databaseId to collectionId)
                return DocumentList(0, emptyList())
            }
            override suspend fun getDocument(databaseId: String, collectionId: String, documentId: String, queries: List<String>?): Document<Map<String, Any>> =
                throw UnsupportedOperationException()
            override suspend fun createDocument(databaseId: String, collectionId: String, documentId: String, data: Any, permissions: List<String>?): Document<Map<String, Any>> =
                throw UnsupportedOperationException()
            override suspend fun updateDocument(databaseId: String, collectionId: String, documentId: String, data: Any?, permissions: List<String>?): Document<Map<String, Any>> =
                throw UnsupportedOperationException()
            override suspend fun deleteDocument(databaseId: String, collectionId: String, documentId: String): Any = Unit
        }

        override val storage = object : AppwriteStoragePort {
            override suspend fun createFile(bucketId: String, fileId: String, file: InputFile, permissions: List<String>?, onProgress: ((UploadProgress) -> Unit)?): File =
                throw UnsupportedOperationException()
            override suspend fun getFile(bucketId: String, fileId: String): File =
                throw UnsupportedOperationException()
            override suspend fun deleteFile(bucketId: String, fileId: String): Any {
                deletedFiles.add(bucketId to fileId)
                return Unit
            }
        }
    }

    private fun installPorts(backend: BackendPort, appwrite: AppwritePort) {
        val sessionPort = object : SessionPort {
            override val sessionEpoch: StateFlow<String> = MutableStateFlow("")
            override fun snapshot(): SessionStamp? = null
            override fun isCurrent(expected: String?): Boolean = false
            override fun runIfCurrent(expected: String?, block: () -> Unit): Boolean = false
            override fun requireCurrent(expected: String?) = Unit
            override fun appContext(): Context? = null
        }
        val syncPort = object : SyncPort {
            override val isForeground: StateFlow<Boolean> = MutableStateFlow(true)
            override val lastRequest: StateFlow<AppSyncRequest> = MutableStateFlow(AppSyncRequest(reason = "INIT"))
            override val refreshVersion: StateFlow<Long> = MutableStateFlow(0L)
            override fun requestFullRefresh(reason: String, reconnectRealtime: Boolean) = Unit
        }
        Brand.installPorts(CorePorts(sessionPort, backend, syncPort, appwrite))
    }

    @Before
    fun setUp() = Brand.resetForTest()

    @After
    fun tearDown() = Brand.resetForTest()

    @Test
    fun accessingAppwriteAndBackendSessionMethodsBeforeInstallThrowsClearError() {
        try {
            Appwrite.databases
            fail("Expected IllegalStateException when Appwrite.databases read before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }

        try {
            Appwrite.storage
            fail("Expected IllegalStateException when Appwrite.storage read before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }

        try {
            Backend.isConfigured()
            fail("Expected IllegalStateException when Backend.isConfigured read before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }
    }

    @Test
    fun backendIsConfiguredAndLogoutDelegateToInstalledPort() = runBlocking {
        val backend = FakeBackendPort(configured = true)
        installPorts(backend, RecordingAppwritePort())

        assertTrue(Backend.isConfigured())
        Backend.logout()
        assertEquals(1, backend.logoutCalls)
        assertFalse(Backend.isConfigured())
    }

    @Test
    fun appwritePortUsesBrandDatabaseIdForBothBrandsAndCollectionsConstantsMatch() = runBlocking {
        assertEquals("pickup_media_bucket", Collections.BUCKET_ID)
        assertEquals("UserAccount", Collections.COL_USERS)
        assertEquals("DriverProfile", Collections.COL_DRIVERS)
        assertEquals("RideOrder", Collections.COL_ORDERS)
        assertEquals("TripRecord", Collections.COL_TRIPS)
        assertEquals("ChatMessage", Collections.COL_CHATS)
        assertEquals("AppUpdateSettings", Collections.COL_APP_UPDATE)
        assertEquals("RegistrationRequest", Collections.COL_REGISTRATIONS)

        val order = RideOrder(
            id = "o-1",
            isManualTrip = true,
            acceptedById = "drv-1",
            timestamp = 1_700_000_000_000L,
            requestedVehicleClass = "OTHERS",
        )

        val callMeAppwrite = RecordingAppwritePort()
        Brand.install(brandConfig("callme", "callmetaxi"))
        installPorts(FakeBackendPort(), callMeAppwrite)
        ManualSettledVisibility.provedSettledIds(listOf(order))
        Appwrite.storage.deleteFile(Collections.BUCKET_ID, "file-1")
        assertEquals(listOf("callmetaxi" to "TripRecord"), callMeAppwrite.listCalls)
        assertEquals(listOf("pickup_media_bucket" to "file-1"), callMeAppwrite.deletedFiles)

        Brand.resetForTest()
        val mingAppwrite = RecordingAppwritePort()
        Brand.install(brandConfig("mingalarpar", "mingalarpartaxi"))
        installPorts(FakeBackendPort(), mingAppwrite)
        ManualSettledVisibility.provedSettledIds(listOf(order))
        assertEquals(listOf("mingalarpartaxi" to "TripRecord"), mingAppwrite.listCalls)
    }

    @Test
    fun v39BackendExceptionMapsThroughCoreAppFailure() {
        val exact = "Driver already has an active trip"
        val failure = V39BackendException(exact, "DRIVER_HAS_ACTIVE_ORDER").toAppFailure()
        assertEquals(AppFailure.Validation(exact), failure)
        assertFalse(failure.retryable)
    }
}
