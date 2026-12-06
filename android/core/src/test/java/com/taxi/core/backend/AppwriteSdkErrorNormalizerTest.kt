package com.taxi.core.backend

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H3a Crash #3: verifies AppwriteSdkErrorNormalizer guarantees a numeric JSON `code` (and non-null
 * JSON object body) on every non-2xx application/json error response so io.appwrite.Client.kt:501
 * (`(map["code"] as Number).toInt()`) never throws an uncaught NullPointerException on OkHttp's
 * callback thread.
 */
class AppwriteSdkErrorNormalizerTest {

    private fun buildResponse(
        status: Int,
        body: String?,
        contentType: String? = "application/json; charset=utf-8"
    ): Response {
        val request = Request.Builder().url("https://example.invalid/v1/databases/test/collections/orders/documents").build()
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("HTTP $status")
        if (contentType != null) builder.header("Content-Type", contentType)
        if (body != null) {
            val mt = contentType?.toMediaType() ?: "application/json".toMediaType()
            builder.body(body.toResponseBody(mt))
        }
        return builder.build()
    }

    @Test
    fun missingCodeJsonErrorGetsNumericHttpStatusCode() {
        val normalized = AppwriteSdkErrorNormalizer.normalizeErrorJson(
            statusCode = 502,
            rawBody = """{"error":"Bad Gateway","message":"Upstream down"}"""
        )
        val obj = JSONObject(normalized)
        assertEquals(502, obj.getInt("code"))
        assertEquals("Upstream down", obj.getString("message"))
        assertEquals("http_error", obj.getString("type"))
    }

    @Test
    fun nullCodeAndStringCodeAreNormalizedToNumericStatusCode() {
        val nullCode = JSONObject(
            AppwriteSdkErrorNormalizer.normalizeErrorJson(503, """{"message":"Busy","code":null}""")
        )
        assertEquals(503, nullCode.getInt("code"))
        assertEquals("Busy", nullCode.getString("message"))

        val stringCode = JSONObject(
            AppwriteSdkErrorNormalizer.normalizeErrorJson(429, """{"ok":false,"code":"AUTH_RATE_LIMITED"}""")
        )
        assertEquals(429, stringCode.getInt("code"))
        assertEquals("AUTH_RATE_LIMITED", stringCode.getString("type"))
        assertTrue(stringCode.getString("message").contains("429"))
    }

    @Test
    fun emptyNullArrayOrMalformedJsonErrorBodyIsWrappedAsValidJsonObject() {
        listOf("", "null", "[]", "<html>502 Bad Gateway</html>").forEach { raw ->
            val obj = JSONObject(AppwriteSdkErrorNormalizer.normalizeErrorJson(502, raw))
            assertEquals(502, obj.getInt("code"))
            assertTrue(obj.getString("message").isNotBlank())
            assertEquals("http_error", obj.getString("type"))
        }
    }

    @Test
    fun validNumericCodeJsonErrorAnd2xxResponsesPassThroughUnchanged() {
        val valid = """{"message":"Document not found","code":404,"type":"document_not_found"}"""
        assertEquals(valid, AppwriteSdkErrorNormalizer.normalizeErrorJson(404, valid))

        val okResponse = buildResponse(200, """{"documents":[]}""")
        val outOk = AppwriteSdkErrorNormalizer.normalizeResponse(okResponse)
        assertEquals(200, outOk.code)
        assertEquals("""{"documents":[]}""", outOk.body?.string())
    }

    @Test
    fun nullBodyOnNon2xxResponseIsReplacedWithSafeJsonBody() {
        val nullBodyResp = buildResponse(status = 503, body = null, contentType = "application/json")
        val normalized = AppwriteSdkErrorNormalizer.normalizeResponse(nullBodyResp)
        val obj = JSONObject(normalized.body!!.string())
        assertEquals(503, obj.getInt("code"))
        assertEquals("http_error", obj.getString("type"))
    }
}
