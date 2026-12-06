package com.chris.mingalarpar.ui.components.media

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

sealed interface Base64ImageLoadState {
    data object Empty : Base64ImageLoadState
    data object Loading : Base64ImageLoadState
    data class Ready(val bitmap: ImageBitmap) : Base64ImageLoadState
    data object Error : Base64ImageLoadState
}

/**
 * Shared in-memory LRU cache and off-main-thread decoder for Base64-encoded images
 * (avatars, chat attachments, payment slips). Prevents synchronous Main-thread
 * Base64/BitmapFactory jank and repeated decoding on every recomposition or keystroke.
 */
object Base64ImageSupport {
    private val maxCacheKb: Int =
        (Runtime.getRuntime().maxMemory() / 1024L / 24L)
            .toInt()
            .coerceIn(4 * 1024, 16 * 1024)

    private val cache = object : LruCache<String, ImageBitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            cache.evictAll()
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            cache.trimToSize(maxCacheKb / 2)
        }
    }

    fun clearAll() {
        cache.evictAll()
    }

    internal fun buildKey(raw: String, maxEdge: Int): String {
        val len = raw.length
        val head = raw.take(32)
        val tail = if (len > 32) raw.takeLast(32) else ""
        val midStart = (len / 2 - 16).coerceAtLeast(0)
        val midEnd = (midStart + 32).coerceAtMost(len)
        val mid = raw.substring(midStart, midEnd)
        return "$maxEdge:$len:${raw.hashCode()}:${head.hashCode()}:${mid.hashCode()}:${tail.hashCode()}"
    }

    fun decodeBytesToImageBitmap(bytes: ByteArray, maxEdge: Int = 1600): ImageBitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val opts = BitmapFactory.Options()
            if (maxEdge > 0) {
                opts.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
                var sample = 1
                while (opts.outWidth / (sample * 2) >= maxEdge && opts.outHeight / (sample * 2) >= maxEdge) {
                    sample *= 2
                }
                opts.inJustDecodeBounds = false
                opts.inSampleSize = sample
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    internal fun decodeBase64ToImageBitmap(raw: String, maxEdge: Int = 1600): ImageBitmap? {
        if (raw.isBlank()) return null
        return try {
            val payload = if (raw.contains("base64,")) raw.substringAfter("base64,") else raw
            val bytes = Base64.decode(payload, Base64.DEFAULT)
            decodeBytesToImageBitmap(bytes, maxEdge)
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Decodes [base64] off the main thread on [Dispatchers.Default] and caches the resulting
 * [ImageBitmap] in an [LruCache], exposing Loading/Ready/Error states without error flicker.
 */
@Composable
fun rememberBase64ImageState(
    base64: String?,
    maxEdge: Int = 1600
): Base64ImageLoadState {
    val trimmed = remember(base64) { base64?.trim().orEmpty() }
    val key = remember(trimmed, maxEdge) {
        if (trimmed.isEmpty()) "" else Base64ImageSupport.buildKey(trimmed, maxEdge)
    }
    val initial: Base64ImageLoadState = remember(key) {
        if (key.isEmpty()) Base64ImageLoadState.Empty
        else Base64ImageSupport.get(key)?.let { Base64ImageLoadState.Ready(it) }
            ?: Base64ImageLoadState.Loading
    }
    val state by produceState(initialValue = initial, key1 = key) {
        if (key.isEmpty()) {
            value = Base64ImageLoadState.Empty
            return@produceState
        }
        if (initial is Base64ImageLoadState.Ready) {
            value = initial
            return@produceState
        }
        value = Base64ImageLoadState.Loading
        val bitmap = withContext(Dispatchers.Default) {
            Base64ImageSupport.decodeBase64ToImageBitmap(trimmed, maxEdge)
        }
        if (bitmap != null) {
            Base64ImageSupport.put(key, bitmap)
            value = Base64ImageLoadState.Ready(bitmap)
        } else {
            value = Base64ImageLoadState.Error
        }
    }
    return state
}

/**
 * Decodes [base64] off the main thread on [Dispatchers.Default] and caches the resulting
 * [ImageBitmap] in an [LruCache]. Cache hits are returned synchronously with zero flicker.
 */
@Composable
fun rememberBase64ImageBitmap(
    base64: String?,
    maxEdge: Int = 1600
): ImageBitmap? = (rememberBase64ImageState(base64, maxEdge) as? Base64ImageLoadState.Ready)?.bitmap
