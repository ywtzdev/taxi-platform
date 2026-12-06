package com.chris.mingalarpar.core.backend

import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Client
import io.appwrite.models.InputFile
import io.appwrite.models.UploadProgress
import io.appwrite.services.Databases
import io.appwrite.services.Storage
import io.appwrite.services.Functions

/** Cache a private, immutable-header SDK client per token generation, not a mutable global client. */
private class ScopedServiceClient {
    private data class Snapshot(val generation: Long, val token: String, val access: String, val client: Client)
    private var snapshot: Snapshot? = null
    suspend fun <T> call(operation: suspend (Client) -> T): T {
        val generation = V39BackendSession.currentGeneration()
        val token = if (V39BackendSession.isConfigured()) V39BackendSession.requireLease(generation).token else ""
        V39BackendSession.ensureCurrent(generation)
        val access = BackendTransport.currentAccess()
        val client = synchronized(this) {
            snapshot?.takeIf { it.generation == generation && it.token == token && it.access == access }?.client
                ?: BackendTransport.configure(Client(AppwriteClient.appContext)
                    .setEndpoint(AppwriteClient.ENDPOINT).setProject(AppwriteClient.PROJECT_ID), token, access).also {
                    snapshot = Snapshot(generation, token, access, it)
                }
        }
        V39BackendSession.ensureCurrent(generation)
        val result = operation(client)
        V39BackendSession.ensureCurrent(generation)
        return result
    }
}
class AuthenticatedDatabases(@Suppress("UNUSED_PARAMETER") client: Client) {
    private val scoped = ScopedServiceClient()
    suspend fun listDocuments(databaseId: String, collectionId: String, queries: List<String>? = null) = scoped.call {
        Databases(it).listDocuments(databaseId, collectionId, queries)
    }
    suspend fun getDocument(databaseId: String, collectionId: String, documentId: String, queries: List<String>? = null) = scoped.call {
        Databases(it).getDocument(databaseId, collectionId, documentId, queries)
    }
    suspend fun createDocument(databaseId: String, collectionId: String, documentId: String, data: Any, permissions: List<String>? = null) = scoped.call {
        Databases(it).createDocument(databaseId, collectionId, documentId, data, permissions)
    }
    suspend fun updateDocument(databaseId: String, collectionId: String, documentId: String, data: Any? = null, permissions: List<String>? = null) = scoped.call {
        Databases(it).updateDocument(databaseId, collectionId, documentId, data, permissions)
    }
    suspend fun deleteDocument(databaseId: String, collectionId: String, documentId: String) = scoped.call {
        Databases(it).deleteDocument(databaseId, collectionId, documentId)
    }
}
class AuthenticatedStorage(@Suppress("UNUSED_PARAMETER") client: Client) {
    private val scoped = ScopedServiceClient()
    suspend fun createFile(bucketId: String, fileId: String, file: InputFile, permissions: List<String>? = null,
        onProgress: ((UploadProgress) -> Unit)? = null) = scoped.call { Storage(it).createFile(bucketId, fileId, file, permissions, onProgress) }
    suspend fun getFile(bucketId: String, fileId: String) = scoped.call { Storage(it).getFile(bucketId, fileId) }
    suspend fun deleteFile(bucketId: String, fileId: String) = scoped.call { Storage(it).deleteFile(bucketId, fileId) }
}
class AuthenticatedFunctions(@Suppress("UNUSED_PARAMETER") client: Client) {
    private val scoped = ScopedServiceClient()
    suspend fun createExecution(functionId: String, body: String? = null, async: Boolean? = null) = scoped.call {
        Functions(it).createExecution(functionId, body, async)
    }
}
