package com.christayza.pickuptaxi.core.backend

import android.content.Context
import android.media.MediaPlayer
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import java.io.File
import java.io.FileInputStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.runBlocking

/** Bounded, account-fenced downloads. Credentials never follow a redirect. */
object BackendMedia {
    private val http by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build() }
    fun isFederated(url: String, endpoint: String = AppwriteClient.ENDPOINT): Boolean {
        val target = url.toHttpUrlOrNull() ?: return false
        val base = endpoint.toHttpUrlOrNull() ?: return false
        return target.scheme == "https" && base.scheme == "https" && target.host == base.host && target.port == base.port &&
            target.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/federation/media/")
    }
    /** Invoke on an IO dispatcher. No token in filenames, URLs, logs or headers to foreign hosts. */
    fun download(context: Context, url: String): File {
        require(isFederated(url)) { "Not an own-backend federated media URL" }
        val epoch = SessionEventGate.snapshot()?.epoch
        SessionEventGate.requireCurrent(epoch)
        val token = V39BackendSession.cachedTokenOrNull() ?: runBlocking { V39BackendSession.requireToken() }
        SessionEventGate.requireCurrent(epoch)
        val directory = File(context.cacheDir, "callme-federated-media").apply { mkdirs() }
        val file = File.createTempFile("media-", ".bin", directory)
        try {
            http.newCall(Request.Builder().url(url).header("X-Callme-Session", token).build()).execute().use { response ->
                check(response.isSuccessful) { "Media download failed (HTTP ${response.code})" }
                val body = response.body ?: error("Empty media")
                require(body.contentLength() <= 30_000_000) { "Media exceeds limit" }
                body.byteStream().use { input -> file.outputStream().use { output ->
                    val bytes = ByteArray(16_384); var total = 0L
                    while (true) {
                        val count = input.read(bytes); if (count < 0) break
                        total += count; require(total <= 30_000_000) { "Media exceeds limit" }
                        SessionEventGate.requireCurrent(epoch); output.write(bytes, 0, count)
                    }
                } }
            }
            SessionEventGate.requireCurrent(epoch); return file
        } catch (error: Exception) { file.delete(); throw error }
    }
    fun setDataSource(player: MediaPlayer, context: Context, url: String) {
        val file = download(context, url)
        try { FileInputStream(file).use { player.setDataSource(it.fd) } }
        finally { file.delete() }
    }
    fun decodeImage(file: File): android.graphics.Bitmap? {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
        require(options.outWidth > 0 && options.outHeight > 0 && options.outWidth.toLong() * options.outHeight <= 100_000_000) { "Invalid image dimensions" }
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        return android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
    }
}
