package com.chris.mingalarpar.brand

import android.content.Context
import com.chris.mingalarpar.core.backend.V39BackendSession
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import com.taxi.core.backend.AppwriteDatabasesPort
import com.taxi.core.backend.AppwritePort
import com.taxi.core.backend.AppwriteStoragePort
import com.taxi.core.backend.BackendPort
import com.taxi.core.brand.CorePorts
import com.taxi.core.session.SessionPort
import com.taxi.core.session.SessionStamp
import com.taxi.core.sync.AppSyncRequest
import com.taxi.core.sync.SyncPort
import io.appwrite.models.Document
import io.appwrite.models.DocumentList
import io.appwrite.models.File
import io.appwrite.models.InputFile
import io.appwrite.models.UploadProgress
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

object MingalarparSessionPort : SessionPort {
    override val sessionEpoch: StateFlow<String> get() = SessionEventGate.sessionEpoch
    override fun snapshot(): SessionStamp? = SessionEventGate.snapshot()
    override fun isCurrent(expected: String?): Boolean = SessionEventGate.isCurrent(expected)
    override fun runIfCurrent(expected: String?, block: () -> Unit): Boolean = SessionEventGate.runIfCurrent(expected, block)
    override fun requireCurrent(expected: String?) = SessionEventGate.requireCurrent(expected)
    override fun appContext(): Context? = SessionEventGate.appContext()
}

object MingalarparBackendPort : BackendPort {
    override suspend fun call(
        action: String,
        payload: JSONObject,
        attachSession: Boolean,
        expectedSessionEpoch: String?,
    ): JSONObject = V39BusinessApi.call(
        action = action,
        payload = payload,
        attachSession = attachSession,
        expectedSessionEpoch = expectedSessionEpoch,
    )

    override fun isConfigured(): Boolean = V39BackendSession.isConfigured()

    override suspend fun logout() = V39BackendSession.logout()
}

object MingalarparSyncPort : SyncPort {
    override val isForeground: StateFlow<Boolean> get() = AppSyncCoordinator.isForeground
    override val lastRequest: StateFlow<AppSyncRequest> get() = AppSyncCoordinator.lastRequest
    override val refreshVersion: StateFlow<Long> get() = AppSyncCoordinator.refreshVersion
    override fun requestFullRefresh(reason: String, reconnectRealtime: Boolean) =
        AppSyncCoordinator.requestFullRefresh(reason, reconnectRealtime)
}

object MingalarparAppwriteDatabasesPort : AppwriteDatabasesPort {
    override suspend fun listDocuments(
        databaseId: String,
        collectionId: String,
        queries: List<String>?,
    ): DocumentList<Map<String, Any>> = AppwriteClient.databases.listDocuments(databaseId, collectionId, queries)

    override suspend fun getDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        queries: List<String>?,
    ): Document<Map<String, Any>> = AppwriteClient.databases.getDocument(databaseId, collectionId, documentId, queries)

    override suspend fun createDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        data: Any,
        permissions: List<String>?,
    ): Document<Map<String, Any>> = AppwriteClient.databases.createDocument(databaseId, collectionId, documentId, data, permissions)

    override suspend fun updateDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        data: Any?,
        permissions: List<String>?,
    ): Document<Map<String, Any>> = AppwriteClient.databases.updateDocument(databaseId, collectionId, documentId, data, permissions)

    override suspend fun deleteDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
    ): Any = AppwriteClient.databases.deleteDocument(databaseId, collectionId, documentId)
}

object MingalarparAppwriteStoragePort : AppwriteStoragePort {
    override suspend fun createFile(
        bucketId: String,
        fileId: String,
        file: InputFile,
        permissions: List<String>?,
        onProgress: ((UploadProgress) -> Unit)?,
    ): File = AppwriteClient.storage.createFile(bucketId, fileId, file, permissions, onProgress)

    override suspend fun getFile(bucketId: String, fileId: String): File =
        AppwriteClient.storage.getFile(bucketId, fileId)

    override suspend fun deleteFile(bucketId: String, fileId: String): Any =
        AppwriteClient.storage.deleteFile(bucketId, fileId)
}

object MingalarparAppwritePort : AppwritePort {
    override val databases: AppwriteDatabasesPort get() = MingalarparAppwriteDatabasesPort
    override val storage: AppwriteStoragePort get() = MingalarparAppwriteStoragePort
}

val MingalarparCorePorts = CorePorts(
    session = MingalarparSessionPort,
    backend = MingalarparBackendPort,
    sync = MingalarparSyncPort,
    appwrite = MingalarparAppwritePort,
)
