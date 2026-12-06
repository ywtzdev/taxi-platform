package com.chris.mingalarpar.core.backend

import androidx.annotation.VisibleForTesting
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.ServerClock
import io.appwrite.exceptions.AppwriteException
import io.appwrite.models.Execution
import io.appwrite.models.Headers
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * V39 authorization is carried in the function JSON body and explicit headers.
 * Uses a single shared cookie-free OkHttpClient so requests pool HTTP/2 & TLS
 * connections without touching SharedPreferences or inheriting account cookies.
 */
internal object V39IsolatedFunctionsExecutor {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val JPEG_MEDIA_TYPE = "image/jpeg".toMediaType()

    @VisibleForTesting
    @Volatile
    internal var executionOverrideForTest: (suspend (functionId: String, body: String) -> Execution)? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(75, TimeUnit.SECONDS)
            .build()
    }

    /** Profile uploads use the same cookie-free transport as Customer function calls. */
    suspend fun uploadCustomerProfilePhoto(fileId: String, file: File) {
        val token = V39BackendSession.requireToken()
        val url = "${AppwriteClient.ENDPOINT.trimEnd('/')}/storage/buckets/${AppwriteClient.BUCKET_ID}/files"
        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("fileId", fileId)
            .addFormDataPart("file", file.name, file.asRequestBody(JPEG_MEDIA_TYPE))
            .build()

        val request = Request.Builder()
            .url(url)
            .header("X-Appwrite-Project", AppwriteClient.PROJECT_ID)
            .header("x-mingalar-transport", "explicit")
            .header("x-callme-session", token)
            .header("Accept", "application/json")
            .post(multipartBody)
            .build()

        val sentAt = System.currentTimeMillis()
        executeRequest(request) { response, rawBody ->
            val receivedAt = System.currentTimeMillis()
            ServerClock.observe(response.header("Date"), sentAt, receivedAt)
            if (!response.isSuccessful) {
                throw toAppwriteException(response.code, rawBody, response.message)
            }
        }
    }

    suspend fun createExecution(
        functionId: String,
        body: String,
        async: Boolean = false
    ): Execution {
        executionOverrideForTest?.let { return it(functionId, body) }
        val sessionToken = runCatching { JSONObject(body).optString("sessionToken") }.getOrDefault("")
        val requestJson = JSONObject()
            .put("body", body)
            .put("async", async)
            .toString()

        val url = "${AppwriteClient.ENDPOINT.trimEnd('/')}/functions/$functionId/executions"
        val request = Request.Builder()
            .url(url)
            .header("X-Appwrite-Project", AppwriteClient.PROJECT_ID)
            .header("x-mingalar-transport", "explicit")
            .header("x-callme-session", sessionToken)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val sentAt = System.currentTimeMillis()
        return executeRequest(request) { response, rawBody ->
            val receivedAt = System.currentTimeMillis()
            ServerClock.observe(response.header("Date"), sentAt, receivedAt)
            if (!response.isSuccessful) {
                throw toAppwriteException(response.code, rawBody, response.message)
            }
            parseExecution(rawBody, functionId).also { execution ->
                ServerClock.observeIso(execution.createdAt, sentAt, receivedAt)
            }
        }
    }

    private suspend fun <T> executeRequest(
        request: Request,
        parser: (Response, String) -> T
    ): T = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val parsed = response.use { res ->
                        val rawBody = res.body?.string().orEmpty()
                        parser(res, rawBody)
                    }
                    if (!cont.isCancelled) cont.resume(parsed)
                } catch (error: Throwable) {
                    if (!cont.isCancelled) cont.resumeWithException(error)
                }
            }
        })
    }

    private fun parseExecution(rawBody: String, fallbackFunctionId: String): Execution {
        val json = JSONObject(rawBody)
        return Execution(
            id = json.optString("\$id"),
            createdAt = json.optString("\$createdAt"),
            updatedAt = json.optString("\$updatedAt"),
            permissions = parsePermissions(json.optJSONArray("\$permissions")),
            functionId = json.optString("functionId", fallbackFunctionId),
            trigger = json.optString("trigger", "http"),
            status = json.optString("status"),
            requestMethod = json.optString("requestMethod", "POST"),
            requestPath = json.optString("requestPath", "/"),
            requestHeaders = parseHeaders(json.optJSONArray("requestHeaders")),
            responseStatusCode = json.optLong("responseStatusCode", 0L),
            responseBody = json.optString("responseBody"),
            responseHeaders = parseHeaders(json.optJSONArray("responseHeaders")),
            logs = json.optString("logs"),
            errors = json.optString("errors"),
            duration = json.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
        )
    }

    private fun parsePermissions(array: JSONArray?): List<Any> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val value = array.opt(i)
                if (value != null && value != JSONObject.NULL) add(value)
            }
        }
    }

    private fun parseHeaders(array: JSONArray?): List<Headers> {
        if (array == null) return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(Headers(name = item.optString("name"), value = item.optString("value")))
            }
        }
    }

    private fun toAppwriteException(httpCode: Int, rawBody: String, fallbackMessage: String): AppwriteException {
        val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
        val message = parsed?.optString("message")?.takeIf { it.isNotBlank() }
            ?: fallbackMessage.ifBlank { "HTTP $httpCode" }
        val code = parsed?.optInt("code", httpCode)?.takeIf { it > 0 } ?: httpCode
        val type = parsed?.optString("type")?.takeIf { it.isNotBlank() }
        return AppwriteException(
            message = message,
            code = code,
            type = type,
            response = rawBody
        )
    }
}
