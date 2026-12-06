package com.christayza.pickuptaxi.feature.content

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import com.taxi.core.feature.content.GuideImagePayload

object GuideImageProcessor {
    const val MAX_IMAGE_BYTES = 420 * 1024
    const val MAX_IMAGE_EDGE = 1600

    suspend fun prepare(resolver: ContentResolver, uri: Uri): GuideImagePayload =
        withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "ရွေးထားသောပုံကို ဖတ်မရပါ။" }

            var sample = 1
            while (max(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_IMAGE_EDGE * 2) sample *= 2
            var decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } ?: throw IllegalArgumentException("ရွေးထားသောပုံကို ဖတ်မရပါ။")

            val rotation = runCatching {
                resolver.openInputStream(uri)?.use {
                    when (ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            }.getOrDefault(0f)
            if (rotation != 0f) {
                val oriented = Bitmap.createBitmap(
                    decoded,
                    0,
                    0,
                    decoded.width,
                    decoded.height,
                    Matrix().apply { postRotate(rotation) },
                    true
                )
                decoded.recycle()
                decoded = oriented
            }

            val scale = (MAX_IMAGE_EDGE.toFloat() / max(decoded.width, decoded.height)).coerceAtMost(1f)
            val width = max(1, (decoded.width * scale).roundToInt())
            val height = max(1, (decoded.height * scale).roundToInt())
            var working = if (decoded.width == width && decoded.height == height) decoded else {
                Bitmap.createScaledBitmap(decoded, width, height, true).also { decoded.recycle() }
            }
            working = flattenOnWhite(working)

            var encoded = ByteArray(0)
            var resizePass = 0
            while (resizePass <= 8) {
                var quality = 88
                while (quality >= 40) {
                    encoded = ByteArrayOutputStream().use { output ->
                        check(working.compress(Bitmap.CompressFormat.JPEG, quality, output))
                        output.toByteArray()
                    }
                    if (encoded.size <= MAX_IMAGE_BYTES) break
                    quality -= 8
                }
                if (encoded.size <= MAX_IMAGE_BYTES) break
                val smaller = Bitmap.createScaledBitmap(
                    working,
                    max(1, (working.width * 0.78f).roundToInt()),
                    max(1, (working.height * 0.78f).roundToInt()),
                    true
                )
                working.recycle()
                working = smaller
                resizePass += 1
            }
            val finalWidth = working.width
            val finalHeight = working.height
            working.recycle()
            require(encoded.isNotEmpty() && encoded.size <= MAX_IMAGE_BYTES) {
                "ပုံကို 420 KiB အောက် လျှော့မရပါ။ အခြားပုံတစ်ပုံ ရွေးပါ။"
            }
            GuideImagePayload(
                base64 = Base64.encodeToString(encoded, Base64.NO_WRAP),
                mime = "image/jpeg",
                width = finalWidth,
                height = finalHeight
            )
        }

    private fun flattenOnWhite(source: Bitmap): Bitmap {
        if (!source.hasAlpha()) return source
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        Canvas(result).apply {
            drawColor(Color.WHITE)
            drawBitmap(source, 0f, 0f, null)
        }
        result.setHasAlpha(false)
        source.recycle()
        return result
    }
}
