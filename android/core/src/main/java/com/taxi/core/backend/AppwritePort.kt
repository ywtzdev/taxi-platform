package com.taxi.core.backend

import com.taxi.core.brand.Brand
import io.appwrite.models.Document
import io.appwrite.models.DocumentList
import io.appwrite.models.File
import io.appwrite.models.InputFile
import io.appwrite.models.UploadProgress

/**
 * Narrow port to the host app's Appwrite databases service
 * (`io.appwrite.services.Databases` in Call Me, `AuthenticatedDatabases` in Mingalarpar).
 */
interface AppwriteDatabasesPort {
    suspend fun listDocuments(
        databaseId: String,
        collectionId: String,
        queries: List<String>? = null
    ): DocumentList<Map<String, Any>>

    suspend fun getDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        queries: List<String>? = null
    ): Document<Map<String, Any>>

    suspend fun createDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        data: Any,
        permissions: List<String>? = null
    ): Document<Map<String, Any>>

    suspend fun updateDocument(
        databaseId: String,
        collectionId: String,
        documentId: String,
        data: Any? = null,
        permissions: List<String>? = null
    ): Document<Map<String, Any>>

    suspend fun deleteDocument(
        databaseId: String,
        collectionId: String,
        documentId: String
    ): Any
}

/**
 * Narrow port to the host app's Appwrite storage service
 * (`io.appwrite.services.Storage` in Call Me, `AuthenticatedStorage` in Mingalarpar).
 */
interface AppwriteStoragePort {
    suspend fun createFile(
        bucketId: String,
        fileId: String,
        file: InputFile,
        permissions: List<String>? = null,
        onProgress: ((UploadProgress) -> Unit)? = null
    ): File

    suspend fun getFile(
        bucketId: String,
        fileId: String
    ): File

    suspend fun deleteFile(
        bucketId: String,
        fileId: String
    ): Any
}

/** Narrow port exposing Appwrite databases and storage delegates supplied by each host app. */
interface AppwritePort {
    val databases: AppwriteDatabasesPort
    val storage: AppwriteStoragePort
}

/** Process-wide delegate to the host app's installed [AppwritePort]. */
object Appwrite {
    val databases: AppwriteDatabasesPort
        get() = Brand.ports.appwrite.databases

    val storage: AppwriteStoragePort
        get() = Brand.ports.appwrite.storage
}
