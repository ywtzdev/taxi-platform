package com.christayza.pickuptaxi.ui.components.media

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared KB-bounded in-memory caches and off-main-thread decoders for Base64 & remote images.
 * Prevents Main Thread jank on every recomposition and avoids OOM on large camera photos.
 */
object BitmapMemoryCache {
    private val maxCacheKb: Int =
        (Runtime.getRuntime().maxMemory() / 1024L / 24L)
            .toInt()
            .coerceIn(4 * 1024, 16 * 1024)

    private val base64Cache = object : LruCache<String, ImageBitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            ((value.width.toLong() * value.height.toLong() * 4L) / 1024L)
                .toInt()
                .coerceAtLeast(1)
    }

    private val remoteCache = object : LruCache<String, ImageBitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            ((value.width.toLong() * value.height.toLong() * 4L) / 1024L)
                .toInt()
                .coerceAtLeast(1)
    }

    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            base64Cache.evictAll()
            remoteCache.evictAll()
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            base64Cache.trimToSize(maxCacheKb / 2)
            remoteCache.trimToSize(maxCacheKb / 2)
        }
    }

    fun clearAll() {
        base64Cache.evictAll()
        remoteCache.evictAll()
    }

    fun base64Key(raw: String, maxEdge: Int): String {
        val len = raw.length
        val head = if (len <= 24) raw else raw.substring(0, 24)
        val tail = if (len <= 24) "" else raw.substring(len - 24)
        return "$maxEdge:$len:${raw.hashCode()}:$head:$tail"
    }

    fun getBase64(key: String): ImageBitmap? = base64Cache.get(key)

    fun putBase64(key: String, bitmap: ImageBitmap) {
        base64Cache.put(key, bitmap)
    }

    fun remoteKey(source: String, maxEdge: Int): String =
        if (source.length <= 256) "$maxEdge:$source" else base64Key(source, maxEdge)

    fun getRemote(key: String): ImageBitmap? = remoteCache.get(key)

    fun putRemote(key: String, bitmap: ImageBitmap) {
        remoteCache.put(key, bitmap)
    }
}

data class Base64ImageState(
    val bitmap: ImageBitmap? = null,
    val isLoading: Boolean = false,
    val failed: Boolean = false
)

internal fun decodeBase64ToImageBitmap(raw: String, maxEdge: Int = 1080): ImageBitmap? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val payload = if (trimmed.startsWith("data:", ignoreCase = true)) {
        trimmed.substringAfter("base64,", "").trim()
    } else {
        trimmed
    }
    if (payload.isEmpty()) return null
    return runCatching {
        val bytes = Base64.decode(payload, Base64.DEFAULT)
        if (bytes.isEmpty()) return@runCatching null
        decodeBytesToImageBitmap(bytes, maxEdge)
    }.getOrNull()
}

internal fun decodeBytesToImageBitmap(bytes: ByteArray, maxEdge: Int = 1280): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    if (maxEdge > 0) {
        while (
            bounds.outWidth / (sample * 2) >= maxEdge &&
            bounds.outHeight / (sample * 2) >= maxEdge
        ) {
            sample *= 2
        }
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
}

@Composable
fun rememberBase64ImageState(base64: String, maxEdge: Int = 1080): Base64ImageState {
    if (base64.isBlank()) return Base64ImageState(bitmap = null, isLoading = false, failed = false)
    val key = remember(base64, maxEdge) { BitmapMemoryCache.base64Key(base64, maxEdge) }
    val cached = remember(key) { BitmapMemoryCache.getBase64(key) }
    val state by produceState(
        initialValue = if (cached != null) {
            Base64ImageState(bitmap = cached, isLoading = false, failed = false)
        } else {
            Base64ImageState(bitmap = null, isLoading = true, failed = false)
        },
        key1 = key
    ) {
        if (value.bitmap != null) return@produceState
        val decoded = withContext(Dispatchers.Default) {
            decodeBase64ToImageBitmap(base64, maxEdge)
        }
        if (decoded != null) {
            BitmapMemoryCache.putBase64(key, decoded)
            value = Base64ImageState(bitmap = decoded, isLoading = false, failed = false)
        } else {
            value = Base64ImageState(bitmap = null, isLoading = false, failed = true)
        }
    }
    return state
}

@Composable
fun rememberBase64ImageBitmap(base64: String, maxEdge: Int = 1080): ImageBitmap? =
    rememberBase64ImageState(base64 = base64, maxEdge = maxEdge).bitmap
