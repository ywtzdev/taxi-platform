package com.taxi.core.utils

import android.content.Context
import com.taxi.core.backend.Appwrite
import com.taxi.core.backend.Collections
import com.taxi.core.brand.Brand
import com.taxi.core.core.logging.AppLog
import io.appwrite.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppVersionTracker {

    fun track(context: Context, phone: String) {
        CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            try {
                val currentVersionName = Brand.config.appVersionName
                AppLog.d("UPDATE_DEBUG", "Tracking app version=$currentVersionName for authenticated account")
            } catch (e: Exception) {
                com.taxi.core.core.logging.AppLog.w("AppVersionTracker", "Handled exception: " + e.javaClass.simpleName, e)
            }
        }
    }

    fun checkForUpdates(
        onResult: (updateAvailable: Boolean, latestVersion: String, downloadUrl: String) -> Unit,
        onError: (errorMsg: String) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard).launch {
            try {
                val query = Appwrite.databases.listDocuments(
                    databaseId = Brand.config.appwriteDatabaseId,
                    collectionId = Collections.COL_APP_UPDATE,
                    queries = listOf(Query.equal("updateChannel", "stable"), Query.limit(1))
                )

                if (query.documents.isNotEmpty()) {
                    val settings = query.documents.first()
                    val data = settings.data

                    val latestVersionCode = (data["latestVersionCode"] as? Number)?.toInt() ?: 0
                    val latestVersionName = data["latestVersionName"] as? String ?: ""

                    val downloadUrl = data["apkUrl"] as? String ?: data["apkDownloadUrl"] as? String ?: ""

                    val currentVersionCode = Brand.config.appVersionCode

                    withContext(Dispatchers.Main) {
                        if (latestVersionCode > currentVersionCode && downloadUrl.isNotEmpty()) {
                            onResult(true, latestVersionName, downloadUrl)
                        } else {
                            onResult(false, latestVersionName, downloadUrl)
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) { onError("အချက်အလက် ရှာမတွေ့ပါ။ (Settings not found)") }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: "အင်တာနက် ချိတ်ဆက်မှု စစ်ဆေးပါ။") }
            }
        }
    }
}
