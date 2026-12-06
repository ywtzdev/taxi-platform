package com.chris.mingalarpar.core.backend

import com.chris.mingalarpar.utils.AppwriteClient
import io.appwrite.Client
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.WebSocketListener
import okhttp3.ResponseBody
import okio.ForwardingSource
import okio.Buffer
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Explicit per-account authentication. Never reuse Appwrite account cookies. */
object BackendTransport {
    @Volatile private var session = ""
    @Volatile private var access = ""
    data class CapturedAuth(val generation: Long, val token: String, val access: String)
    fun capture() = V39BackendSession.transportSnapshot(access)
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .callTimeout(75, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain ->
                val captured = chain.request().tag(CapturedAuth::class.java) ?: throw IOException("Missing request identity")
                if (captured.generation != V39BackendSession.currentGeneration()) throw IOException("Session changed")
                val sentAt = System.currentTimeMillis()
                val response = chain.proceed(BackendRequestPolicy.authorize(chain.request(), AppwriteClient.ENDPOINT, captured.token, captured.access))
                com.chris.mingalarpar.utils.ServerClock.observe(response.header("Date"), sentAt, System.currentTimeMillis())
                if (captured.generation != V39BackendSession.currentGeneration()) {
                    response.close(); throw IOException("Session changed")
                }
                val body = response.body
                if (body == null) response else response.newBuilder().body(object : ResponseBody() {
                    private val scoped = object : ForwardingSource(body.source()) {
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            if (captured.generation != V39BackendSession.currentGeneration()) throw IOException("Session changed")
                            val count = super.read(sink, byteCount)
                            if (captured.generation != V39BackendSession.currentGeneration()) throw IOException("Session changed")
                            return count
                        }
                    }.buffer()
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source() = scoped
                }).build()
            }.build()
    }
    val callFactory = Call.Factory { request -> http.newCall(request.newBuilder().tag(CapturedAuth::class.java, capture()).build()) }
    fun newWebSocket(request: Request, listener: WebSocketListener, captured: CapturedAuth) =
        http.newWebSocket(request.newBuilder().tag(CapturedAuth::class.java, captured).build(), listener)
    fun initialize() {
        access = ""
    }
    fun install(token: String) {
        session = token
        runCatching { configure(AppwriteClient.client, token) }
        runCatching { AppwriteClient.realtime.credentialsChanged() }
    }
    fun configure(client: Client, token: String = session, legacyAccess: String = access): Client {
        com.taxi.core.backend.AppwriteSdkErrorNormalizer.install(client)
        client.addHeader("x-mingalar-transport", "explicit")
        client.addHeader("x-callme-session", token)
        // Primary requests use only the account session header.
        return client
    }
    fun headers(url: String): Map<String, String> = BackendRequestPolicy.authorize(Request.Builder().url(url).build(),
        AppwriteClient.ENDPOINT, session, access).headers.toMultimap().mapValues { it.value.joinToString(",") }
    
    fun currentToken() = session
    fun currentAccess() = access
}
