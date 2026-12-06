package com.christayza.pickuptaxi.core.backend

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.christayza.pickuptaxi.utils.AppwriteClient
import io.appwrite.Client
import io.appwrite.models.Execution
import io.appwrite.services.Functions
import java.util.UUID

/**
 * V39 authorization is carried in the function JSON body.
 * The transport must not inherit app-wide Appwrite Account cookies.
 */
internal object V39IsolatedFunctionsExecutor {
    private const val PREF_PREFIX = "callme_v39_anon_"

    @VisibleForTesting
    @Volatile
    internal var executionOverrideForTest: (suspend (functionId: String, body: String) -> Execution)? = null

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

        fun cleanup() {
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

    /** Profile uploads use the same cookie isolation as Customer function calls. */
    suspend fun uploadCustomerProfilePhoto(fileId: String, file: java.io.File) {
        val isolated = IsolatedPrefsContext(AppwriteClient.appContext,
            UUID.randomUUID().toString().replace("-", ""))
        try {
            val client = com.taxi.core.backend.AppwriteSdkErrorNormalizer.install(
                Client(isolated).setEndpoint(AppwriteClient.ENDPOINT).setProject(AppwriteClient.PROJECT_ID)
            )
            io.appwrite.services.Storage(client).createFile(bucketId = AppwriteClient.BUCKET_ID,
                fileId = fileId, file = io.appwrite.models.InputFile.fromFile(file))
        } finally { isolated.cleanup() }
    }

    suspend fun createExecution(
        functionId: String,
        body: String,
        async: Boolean = false
    ): Execution {
        executionOverrideForTest?.let { return it(functionId, body) }
        val isolated = IsolatedPrefsContext(
            AppwriteClient.appContext,
            UUID.randomUUID().toString().replace("-", "")
        )

        return try {
            val client = com.taxi.core.backend.AppwriteSdkErrorNormalizer.install(
                Client(isolated)
                    .setEndpoint(AppwriteClient.ENDPOINT)
                    .setProject(AppwriteClient.PROJECT_ID)
            )

            val sentAt = System.currentTimeMillis()
            Functions(client).createExecution(
                functionId = functionId,
                body = body,
                async = async
            ).also { com.christayza.pickuptaxi.utils.ServerClock.observeIso(it.createdAt, sentAt, System.currentTimeMillis()) }
        } finally {
            isolated.cleanup()
        }
    }
}
