package com.taxi.core.brand

import android.content.Context
import com.taxi.core.backend.AppwriteDatabasesPort
import com.taxi.core.backend.AppwritePort
import com.taxi.core.backend.AppwriteStoragePort
import com.taxi.core.backend.Backend
import com.taxi.core.backend.BackendPort
import com.taxi.core.session.Session
import com.taxi.core.session.SessionPort
import com.taxi.core.session.SessionStamp
import com.taxi.core.sync.AppSyncRequest
import com.taxi.core.sync.Sync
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class Phase4bCorePortsTest {

    private class RecordingBackendPort : BackendPort {
        var lastAction: String = ""
        var lastAttachSession: Boolean = true
        var lastExplicitEpoch: String? = "UNSET"

        override suspend fun call(
            action: String,
            payload: JSONObject,
            attachSession: Boolean,
            expectedSessionEpoch: String?,
        ): JSONObject {
            lastAction = action
            lastAttachSession = attachSession
            lastExplicitEpoch = expectedSessionEpoch
            return JSONObject().put("ok", true)
        }

        override fun isConfigured(): Boolean = true

        override suspend fun logout() = Unit
    }

    private fun fakeAppwritePort(): AppwritePort = object : AppwritePort {
        override val databases = object : AppwriteDatabasesPort {
            override suspend fun listDocuments(databaseId: String, collectionId: String, queries: List<String>?): DocumentList<Map<String, Any>> =
                DocumentList(0, emptyList())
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
            override suspend fun deleteFile(bucketId: String, fileId: String): Any = Unit
        }
    }

    private fun fakePorts(backend: BackendPort = RecordingBackendPort()): CorePorts {
        val stamp = SessionStamp(epoch = "ep-1", phone = "09123", userId = "u1", startedAt = 100L, role = "Driver")
        val sessionPort = object : SessionPort {
            override val sessionEpoch: StateFlow<String> = MutableStateFlow(stamp.epoch)
            override fun snapshot(): SessionStamp? = stamp
            override fun isCurrent(expected: String?): Boolean = expected == stamp.epoch
            override fun runIfCurrent(expected: String?, block: () -> Unit): Boolean {
                if (!isCurrent(expected)) return false
                block()
                return true
            }
            override fun requireCurrent(expected: String?) {
                check(isCurrent(expected)) { "SESSION_CLOSED" }
            }
            override fun appContext(): Context? = null
        }
        val syncPort = object : SyncPort {
            override val isForeground: StateFlow<Boolean> = MutableStateFlow(true)
            override val lastRequest: StateFlow<AppSyncRequest> = MutableStateFlow(AppSyncRequest(reason = "INIT"))
            override val refreshVersion: StateFlow<Long> = MutableStateFlow(7L)
            var lastReason = ""
            var lastReconnect = true
            override fun requestFullRefresh(reason: String, reconnectRealtime: Boolean) {
                lastReason = reason
                lastReconnect = reconnectRealtime
            }
        }
        return CorePorts(session = sessionPort, backend = backend, sync = syncPort, appwrite = fakeAppwritePort())
    }

    @Before
    fun setUp() = Brand.resetForTest()

    @After
    fun tearDown() = Brand.resetForTest()

    @Test
    fun accessingPortsBeforeInstallThrowsClearIllegalStateException() {
        try {
            Session.snapshot()
            fail("Expected IllegalStateException when Session accessed before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }

        try {
            Sync.isForeground
            fail("Expected IllegalStateException when Sync accessed before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }

        try {
            runBlocking { Backend.call("TEST") }
            fail("Expected IllegalStateException when Backend accessed before installPorts")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("Brand.installPorts"))
        }
    }

    @Test
    fun installPortsIsIdempotentForSameInstanceAndRejectsDifferentInstance() {
        val ports = fakePorts()
        Brand.installPorts(ports)
        assertSame(ports, Brand.ports)
        Brand.installPorts(ports)
        assertSame(ports, Brand.ports)

        try {
            Brand.installPorts(fakePorts())
            fail("Expected IllegalStateException when reinstalling different CorePorts")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun backendCallDefaultsExpectedSessionEpochFromSessionPortAndForwardsExplicitValues() = runBlocking {
        val backend = RecordingBackendPort()
        Brand.installPorts(fakePorts(backend))

        // Omitted expectedSessionEpoch defaults to Session.snapshot()?.epoch ("ep-1")
        val rDefault = Backend.call(action = "GUIDE_TERMS_UPDATE", payload = JSONObject().put("k", 1))
        assertTrue(rDefault.getBoolean("ok"))
        assertEquals("GUIDE_TERMS_UPDATE", backend.lastAction)
        assertTrue(backend.lastAttachSession)
        assertEquals("ep-1", backend.lastExplicitEpoch)

        // Explicit non-null epoch forwarded unchanged
        Backend.call("PRIVATE_MARK_READ_V1", JSONObject(), expectedSessionEpoch = "explicit-ep")
        assertEquals("explicit-ep", backend.lastExplicitEpoch)

        // Explicit null epoch + attachSession = false forwarded unchanged
        Backend.call("PUBLIC_GUIDE_TERMS_GET", JSONObject(), attachSession = false, expectedSessionEpoch = null)
        assertFalse(backend.lastAttachSession)
        assertNull(backend.lastExplicitEpoch)
    }

    @Test
    fun sessionAndSyncDelegatesForwardToInstalledPorts() {
        val ports = fakePorts()
        Brand.installPorts(ports)

        assertEquals("ep-1", Session.snapshot()?.epoch)
        assertEquals("ep-1", Session.sessionEpoch.value)
        assertTrue(Session.isCurrent("ep-1"))
        assertFalse(Session.isCurrent("other"))
        var ran = false
        assertTrue(Session.runIfCurrent("ep-1") { ran = true })
        assertTrue(ran)
        assertNull(Session.appContext())

        assertTrue(Sync.isForeground.value)
        assertEquals(7L, Sync.refreshVersion.value)
        assertEquals("INIT", Sync.lastRequest.value.reason)
        Sync.requestFullRefresh("MANUAL_REFRESH", false)
    }

    @Test
    fun chatReadStateAlwaysUsesSynchronousCommitAndThrowsOnFailure() {
        class FakeEditor(private val commitResult: Boolean = true) : android.content.SharedPreferences.Editor {
            var commitCalls = 0
            var applyCalls = 0
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit(): Boolean { commitCalls++; return commitResult }
            override fun apply() { applyCalls++ }
        }

        val okEditor = FakeEditor(commitResult = true)
        com.taxi.core.feature.chat.ChatReadState.persistEditor(okEditor, "save failed")
        assertEquals(1, okEditor.commitCalls)
        assertEquals(0, okEditor.applyCalls)

        val failEditor = FakeEditor(commitResult = false)
        try {
            com.taxi.core.feature.chat.ChatReadState.persistEditor(failEditor, "save failed")
            fail("Expected IllegalStateException when synchronous commit returns false")
        } catch (e: IllegalStateException) {
            assertEquals("save failed", e.message)
        }
        assertEquals(1, failEditor.commitCalls)
        assertEquals(0, failEditor.applyCalls)
    }
}
