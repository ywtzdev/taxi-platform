package com.taxi.core.feature.ticker

import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Public no-session HTTP client for `TICKER_BANNER_GET`.
 * Sends only `X-Appwrite-Project` with no cookies and no session header so it works
 * identically when signed out, during onboarding, and while signed in.
 */
object TickerBannerPublicHttp {
    const val FUNCTION_ID = "callmetaxi-v39-business-ops-v1"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun fetch(
        endpoint: String,
        projectId: String,
        httpClient: OkHttpClient = client
    ): TickerBannerState {
        val base = endpoint.trim().trimEnd('/')
        require(base.isNotBlank()) { "Ticker endpoint is blank" }
        val url = "$base/fn/$FUNCTION_ID"
        val payload = JSONObject().put("action", TickerBannerPolicy.ACTION_GET).toString()
        val requestBuilder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        if (projectId.isNotBlank()) {
            requestBuilder.header("X-Appwrite-Project", projectId.trim())
        }
        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("TICKER_BANNER_GET HTTP ${response.code}")
            }
            return TickerBannerPolicy.parseServerResponse(body)
                ?: throw IllegalStateException("Invalid TICKER_BANNER_GET response")
        }
    }
}
