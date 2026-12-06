package com.christayza.pickuptaxi.ui.screens.customer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Client
import io.appwrite.ID
import io.appwrite.models.InputFile
import io.appwrite.services.Storage
import java.io.File
import java.util.UUID

internal object CustomerAnonymousOrderAudioUploader {
    private const val PREF_PREFIX = "callme_customer_audio_anon_"

    private class IsolatedPrefsContext(
        base: Context,
        private val nonce: String
    ) : ContextWrapper(base.applicationContext) {
        private val touched = linkedSetOf<String>()

        private fun mappedName(original: String?): String {
            val safe = original.orEmpty()
                .ifBlank { "default" }
                .replace(Regex("[^A-Za-z0-9_.-]"), "_")
                .take(48)
            return "${PREF_PREFIX}${nonce}_$safe"
        }

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val mapped = mappedName(name)
            touched += mapped
            return super.getSharedPreferences(mapped, mode)
        }

        fun clearIsolatedCookies() {
            touched.forEach { name ->
                super.getSharedPreferences(name, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    baseContext.deleteSharedPreferences(name)
                }
            }
            touched.clear()
        }
    }

    suspend fun upload(context: Context, file: File): String {
        require(file.exists() && file.isFile && file.length() > 0L) {
            "Order voice file မရှိပါ"
        }

        val isolated = IsolatedPrefsContext(
            context,
            UUID.randomUUID().toString().replace("-", "")
        )

        return try {
            val client = com.taxi.core.backend.AppwriteSdkErrorNormalizer.install(
                Client(isolated)
                    .setEndpoint(AppwriteClient.ENDPOINT)
                    .setProject(AppwriteClient.PROJECT_ID)
            )

            val storage = Storage(client)
            val uploaded = storage.createFile(
                AppwriteClient.BUCKET_ID,
                ID.unique(),
                InputFile.fromFile(file)
            )

            "${AppwriteClient.ENDPOINT}/storage/buckets/${AppwriteClient.BUCKET_ID}/files/${uploaded.id}/view?project=${AppwriteClient.PROJECT_ID}"
        } finally {
            isolated.clearIsolatedCookies()
        }
    }
}
