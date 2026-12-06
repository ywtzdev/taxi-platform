package com.christayza.pickuptaxi.feature.chat

import android.util.AtomicFile
import com.christayza.pickuptaxi.utils.SessionEventGate
import java.io.File
import java.security.MessageDigest

/** All callers are on Dispatchers.IO. Internal no-backup storage excludes chat contents from backup. */
object SupportDiskCache {
    private fun file(key: String): AtomicFile {
        val context = checkNotNull(SessionEventGate.appContext()) { "App context unavailable" }
        val directory = File(context.noBackupFilesDir, "callme_support_cache_v1")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create Support cache" }
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(directory, "$hash.cache"))
    }
    @Synchronized fun read(key: String): SupportCacheImage {
        val target = file(key)
        return try {
            target.openRead().use { input ->
                val bytes = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer); if (n < 0) break
                    require(bytes.size() + n <= SupportCacheCodec.MAX_BYTES)
                    bytes.write(buffer, 0, n)
                }
                SupportCacheCodec.decode(key, bytes.toByteArray())
            }
        } catch (_: java.io.FileNotFoundException) { SupportCacheImage() }
        catch (_: Exception) {
            android.util.Log.w("SupportCache", "Local snapshot unavailable; rebuilding from server")
            SupportCacheImage()
        }
    }
    @Synchronized fun write(key: String, image: SupportCacheImage) {
        val bytes = SupportCacheCodec.encode(key, image)
        val target = file(key); val out = target.startWrite()
        try { out.write(bytes); target.finishWrite(out) }
        catch (failure: Exception) { target.failWrite(out); throw failure }
    }
}
