package com.chris.mingalarpar.core.backend

import android.content.Context
import android.media.MediaPlayer
import java.io.File
import java.io.FileInputStream
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Private downloads use bounded authenticated HTTPS without credential-bearing redirects. */
object BackendMedia {
    fun download(context: Context, url: String, maximumBytes: Long = 30_000_000): File {
        require(url.startsWith("https://")) { "HTTPS media required" }
        val generation = V39BackendSession.currentGeneration()
        val directory = File(context.cacheDir, "mingalar-private-media").apply { mkdirs() }
        val file = File.createTempFile("media-", ".bin", directory)
        try {
            BackendTransport.callFactory.newCall(Request.Builder().url(url).build()).execute().use { response ->
                check(response.isSuccessful) { "Media could not be loaded (HTTP ${response.code})" }
                val body = response.body ?: error("Empty media response")
                require(body.contentLength() <= maximumBytes) { "Media exceeds size limit" }
                body.byteStream().use { input -> file.outputStream().use { output ->
                    val buffer = ByteArray(16384)
                    var count = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n; require(count <= maximumBytes) { "Media exceeds size limit" }
                        V39BackendSession.ensureCurrent(generation)
                        output.write(buffer, 0, n)
                    }
                } }
            }
            V39BackendSession.ensureCurrent(generation)
            return file
        } catch (error: Exception) { file.delete(); throw error }
    }
    suspend fun setDataSource(player: MediaPlayer, context: Context, url: String) = withContext(Dispatchers.IO) {
        val file = download(context, url)
        try { FileInputStream(file).use { player.setDataSource(it.fd) } }
        finally { file.delete() }
    }
    fun purge(context: Context) {
        File(context.cacheDir, "mingalar-private-media").listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }
    fun decodeImage(file: File): android.graphics.Bitmap? {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
        require(options.outWidth > 0 && options.outHeight > 0 &&
            options.outWidth.toLong() * options.outHeight <= 100_000_000) { "Invalid image dimensions" }
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        return android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
    }
}
