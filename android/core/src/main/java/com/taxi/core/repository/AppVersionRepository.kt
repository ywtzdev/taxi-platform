package com.taxi.core.repository

import android.content.Context
import com.taxi.core.backend.Appwrite
import com.taxi.core.backend.Collections
import com.taxi.core.brand.Brand
import com.taxi.core.core.logging.AppLog
import io.appwrite.ID
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AppVersionRepository {
    suspend fun trackCurrentVersion(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = context.getSharedPreferences(Brand.config.prefsFile, Context.MODE_PRIVATE)
            val currentPhone = prefs.getString("USER_PHONE", "")
                .orEmpty()
                .ifBlank { prefs.getString("phone", "").orEmpty() }
                .trim()
            if (currentPhone.isEmpty()) return@runCatching

            val users = Appwrite.databases.listDocuments(
                databaseId = Brand.config.appwriteDatabaseId,
                collectionId = Collections.COL_USERS,
                queries = listOf(Query.equal("phone", currentPhone), Query.limit(1))
            )
            val user = users.documents.firstOrNull() ?: return@runCatching
            val userId = user.data["userId"] as? String ?: user.id
            val name = user.data["name"] as? String ?: "Unknown"
            val existing = Appwrite.databases.listDocuments(
                databaseId = Brand.config.appwriteDatabaseId,
                collectionId = "AppVersionTracking",
                queries = listOf(Query.equal("phone", currentPhone), Query.limit(1))
            )
            val data = mapOf(
                "userId" to userId,
                "name" to name,
                "phone" to currentPhone,
                "appVersion" to Brand.config.appVersionName,
                "platform" to "Android"
            )
            val document = existing.documents.firstOrNull()
            if (document == null) {
                Appwrite.databases.createDocument(
                    databaseId = Brand.config.appwriteDatabaseId,
                    collectionId = "AppVersionTracking",
                    documentId = ID.unique(),
                    data = data
                )
            } else {
                Appwrite.databases.updateDocument(
                    databaseId = Brand.config.appwriteDatabaseId,
                    collectionId = "AppVersionTracking",
                    documentId = document.id,
                    data = data
                )
            }
            AppLog.d("AppVersionTracking", "Current app version stored")
        }
    }
}
