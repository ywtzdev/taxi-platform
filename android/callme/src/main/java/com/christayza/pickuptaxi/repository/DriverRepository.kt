package com.christayza.pickuptaxi.repository

import android.util.Base64
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.models.DriverProfile
import com.christayza.pickuptaxi.utils.CommissionRules
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.ID
import io.appwrite.Query
import io.appwrite.models.InputFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class DriverRepository {

    private val repoScope = AppCoroutineScopes.io

    fun saveDriverProfile(profile: DriverProfile, onComplete: (Boolean, String?) -> Unit) {
        repoScope.launch {
            try {
                val queryResult = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_DRIVERS,
                    queries = listOf(Query.equal("phone", profile.phone), Query.limit(1))
                )

                var profilePicUrl = profile.profilePicBase64
                var finalBase64 = profile.profilePicBase64

                if (profile.profilePicBase64.isNotEmpty() && profile.profilePicBase64.length > 500) {
                    try {
                        val bytes = Base64.decode(profile.profilePicBase64, Base64.DEFAULT)
                        val tempFile = File.createTempFile("profile", ".jpg")
                        FileOutputStream(tempFile).use { it.write(bytes) }

                        val uploadedFile = AppwriteClient.storage.createFile(
                            bucketId = AppwriteClient.BUCKET_ID,
                            fileId = ID.unique(),
                            file = InputFile.fromFile(tempFile)
                        )
                        profilePicUrl = "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploadedFile.id}/view?project=${AppwriteClient.PROJECT_ID}"
                        finalBase64 = ""
                        tempFile.delete()
                    } catch (ex: Exception) {
                    }
                }

                val data = mapOf(
                    "phone" to profile.phone,
                    "name" to profile.name,
                    "licenseNo" to profile.licenseNo,
                    "carType" to profile.carType,
                    "carNo" to profile.carNo,
                    "township" to profile.township,
                    "hasCng" to profile.hasCng,
                    "profilePicBase64" to finalBase64,
                    "profileImageUrl" to profilePicUrl
                )

                if (queryResult.documents.isNotEmpty()) {
                    val docId = queryResult.documents.first().id
                    AppwriteClient.databases.updateDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        documentId = docId,
                        data = data
                    )
                } else {
                    AppwriteClient.databases.createDocument(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_DRIVERS,
                        documentId = ID.unique(),
                        data = data
                    )
                }

                withContext(Dispatchers.Main) { onComplete(true, null) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onComplete(false, e.message) }
            }
        }
    }

    fun getDriverProfile(phone: String, onResult: (DriverProfile?, String?) -> Unit) {
        repoScope.launch {
            try {
                val result = AppwriteClient.databases.listDocuments(
                    databaseId = AppwriteClient.DATABASE_ID,
                    collectionId = AppwriteClient.COL_DRIVERS,
                    queries = listOf(Query.equal("phone", phone), Query.limit(1))
                )

                if (result.documents.isNotEmpty()) {
                    val doc = result.documents.first()
                    val data = doc.data

                    var base64 = data["profilePicBase64"] as? String ?: ""
                    if (base64.isEmpty()) {
                        base64 = data["profileImageUrl"] as? String ?: ""
                    }

                    val profile = DriverProfile(
                        phone = data["phone"] as? String ?: "",
                        name = data["name"] as? String ?: "",
                        licenseNo = data["licenseNo"] as? String ?: "",
                        carType = data["carType"] as? String ?: "",
                        carNo = data["carNo"] as? String ?: "",
                        township = data["township"] as? String ?: "",
                        hasCng = data["hasCng"] as? Boolean ?: false,
                        profilePicBase64 = base64
                    )
                    withContext(Dispatchers.Main) { onResult(profile, null) }
                } else {
                    withContext(Dispatchers.Main) { onResult(null, "Profile not found") }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onResult(null, e.message) }
            }
        }
    }
    suspend fun isStaffUser(userId: String): Boolean = withContext(Dispatchers.IO) {
        if (userId.isBlank()) return@withContext false
        runCatching {
            val user = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_USERS,
                queries = listOf(Query.equal("userId", userId), Query.limit(1))
            ).documents.firstOrNull()
            CommissionRules.isStaffCreator(user?.data?.get("role") as? String)
        }.getOrDefault(false)
    }

}
