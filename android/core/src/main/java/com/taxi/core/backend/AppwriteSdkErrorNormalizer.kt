package com.taxi.core.backend

import io.appwrite.Client
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject

/**
 * Guards against the uncaught NullPointerException in io.appwrite.Client.kt:501
 * (`Client$awaitResponse$2$1.onResponse`).
 *
 * In io.appwrite:sdk-for-android:5.0.0, when a non-2xx HTTP response carries
 * `Content-Type: application/json`, the OkHttp callback deserializes the body into a `Map`
 * and executes `(map["code"] as Number).toInt()` without a try/catch on the OkHttp dispatcher
 * thread. Any JSON error missing a numeric `code` (e.g., proxy/gateway/Fastify JSON error,
 * string code, empty body, or `null` body) crashes the process with a NullPointerException
 * (or ClassCastException / JsonSyntaxException) outside coroutine error handling.
 *
 * This interceptor normalizes non-2xx JSON (and null-body) error responses before they reach
 * `io.appwrite.Client.awaitResponse`, guaranteeing a valid JSON object with a numeric `code`.
 */
object AppwriteSdkErrorNormalizer {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    val interceptor: Interceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        normalizeResponse(response)
    }

    /** Idempotently attaches [interceptor] to an [io.appwrite.Client]'s OkHttp client. */
    fun install(client: Client): Client {
        runCatching {
            val field = Client::class.java.getField("http")
            val base = field.get(client) as okhttp3.OkHttpClient
            if (base.interceptors.any { it === interceptor }) return client
            field.set(
                client,
                base.newBuilder()
                    .addInterceptor(interceptor)
                    .build()
            )
        }
        return client
    }

    internal fun normalizeResponse(response: Response): Response {
        if (response.isSuccessful) return response
        val existingBody = response.body
        val contentTypeHeader = response.header("Content-Type").orEmpty()
        val isJson = contentTypeHeader.contains("application/json", ignoreCase = true)

        if (existingBody == null) {
            val fallback = synthesizeJsonError(response.code, "")
            return response.newBuilder()
                .body(fallback.toResponseBody(JSON_MEDIA_TYPE))
                .build()
        }
        if (!isJson) return response

        val mediaType = existingBody.contentType() ?: JSON_MEDIA_TYPE
        val rawBody = runCatching { existingBody.string() }.getOrDefault("")
        val normalized = normalizeErrorJson(response.code, rawBody)
        return response.newBuilder()
            .body(normalized.toResponseBody(mediaType))
            .build()
    }

    fun normalizeErrorJson(statusCode: Int, rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) {
            return synthesizeJsonError(statusCode, "")
        }
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return synthesizeJsonError(statusCode, trimmed.take(200))

        val codeVal = parsed.opt("code")
        val hasNumericCode = codeVal is Number
        if (hasNumericCode) return rawBody

        val stringCode = (codeVal as? String)?.trim().orEmpty()
        if (stringCode.isNotEmpty() && parsed.optString("type").isBlank()) {
            parsed.put("type", stringCode)
        } else if (parsed.optString("type").isBlank()) {
            parsed.put("type", "http_error")
        }
        val existingMessage = (parsed.opt("message") as? String)?.trim().orEmpty()
        if (existingMessage.isEmpty()) {
            val fallbackMessage = (parsed.opt("error") as? String)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Request failed (HTTP $statusCode)"
            parsed.put("message", fallbackMessage)
        }
        parsed.put("code", statusCode)
        return parsed.toString()
    }

    private fun synthesizeJsonError(statusCode: Int, messageHint: String): String =
        JSONObject()
            .put("message", messageHint.ifBlank { "Request failed (HTTP $statusCode)" })
            .put("code", statusCode)
            .put("type", "http_error")
            .toString()
}
