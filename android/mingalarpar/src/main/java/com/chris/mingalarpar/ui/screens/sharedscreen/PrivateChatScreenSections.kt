package com.chris.mingalarpar.ui.screens.chat

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.BackendMedia
import com.taxi.core.ui.components.chat.LinkifiedText
import com.chris.mingalarpar.ui.components.media.Base64ImageSupport
import com.chris.mingalarpar.ui.theme.CustomerAwarePrimary as PrimaryColor
import com.chris.mingalarpar.ui.theme.MPBrand
import com.chris.mingalarpar.ui.theme.SecondaryColor
import com.chris.mingalarpar.utils.AppText
import com.chris.mingalarpar.utils.AppwriteClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object UniversalImageCache {
    private const val CACHE_MAX_KB = 24 * 1024 // 24 MB memory cache for chat images

    private val cache = object : LruCache<String, ImageBitmap>(CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun key(source: String, maxEdge: Int): String = Base64ImageSupport.buildKey(source, maxEdge)

    fun get(cacheKey: String): ImageBitmap? = cache.get(cacheKey)

    fun put(cacheKey: String, bitmap: ImageBitmap) {
        cache.put(cacheKey, bitmap)
    }

    fun decodeFileScaled(file: File, maxEdge: Int): ImageBitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        if (options.outWidth.toLong() * options.outHeight > 100_000_000L) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
    }
}

private suspend fun loadUniversalImage(source: String, maxEdge: Int): ImageBitmap? {
    val cacheKey = UniversalImageCache.key(source, maxEdge)
    UniversalImageCache.get(cacheKey)?.let { return it }
    return withContext(Dispatchers.IO) {
        val decoded = if (source.startsWith("http://") || source.startsWith("https://")) {
            val file = BackendMedia.download(AppwriteClient.appContext, source, 10_000_000)
            try {
                UniversalImageCache.decodeFileScaled(file, maxEdge)
            } finally {
                file.delete()
            }
        } else {
            val payload = if (source.contains("base64,")) source.substringAfter("base64,") else source
            val bytes = android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            Base64ImageSupport.decodeBytesToImageBitmap(bytes, maxEdge)
        }
        if (decoded != null) {
            UniversalImageCache.put(cacheKey, decoded)
        }
        decoded
    }
}

@Composable
fun UniversalImage(source: String, onClick: () -> Unit) {
    val cacheKey = remember(source) { UniversalImageCache.key(source, maxEdge = 640) }
    var bitmap by remember(cacheKey) { mutableStateOf(UniversalImageCache.get(cacheKey)) }
    var isError by remember(cacheKey) { mutableStateOf(false) }

    LaunchedEffect(cacheKey) {
        if (bitmap != null) return@LaunchedEffect
        isError = false
        try {
            val loaded = loadUniversalImage(source, maxEdge = 640)
            if (loaded != null) {
                bitmap = loaded
            } else {
                isError = true
            }
        } catch (_: Exception) {
            isError = true
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            modifier = Modifier.size(150.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = Modifier.size(150.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFEEEEEE)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (isError) Icon(Icons.Default.Warning, contentDescription = AppText.t("Error", "အမှား"), tint = Color.Gray)
            else CircularProgressIndicator(color = PrimaryColor, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
fun UniversalFullScreenImage(source: String) {
    val cacheKey = remember(source) { UniversalImageCache.key(source, maxEdge = 1600) }
    var bitmap by remember(cacheKey) { mutableStateOf(UniversalImageCache.get(cacheKey)) }
    var isError by remember(cacheKey) { mutableStateOf(false) }
    var retryTick by remember(cacheKey) { mutableIntStateOf(0) }

    LaunchedEffect(cacheKey, retryTick) {
        if (bitmap != null) return@LaunchedEffect
        isError = false
        try {
            val loaded = loadUniversalImage(source, maxEdge = 1600)
            if (loaded != null) {
                bitmap = loaded
            } else {
                isError = true
            }
        } catch (_: Exception) {
            isError = true
        }
    }

    when {
        bitmap != null -> {
            Image(
                bitmap = bitmap!!,
                contentDescription = AppText.t("Full image", "ပုံအပြည့်"),
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f),
                contentScale = ContentScale.Fit
            )
        }
        isError -> {
            Box(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f).padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
                    Text(
                        AppText.t("Unable to load image. Check your connection.", "ပုံဖွင့်၍မရပါ။ ကွန်ရက်စစ်ဆေးပြီး ထပ်ကြိုးစားပါ။"),
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { retryTick += 1 },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryColor),
                        shape = MPBrand.ButtonShape
                    ) {
                        Text(AppText.t("Retry", "ထပ်ကြိုးစားမည်"), color = SecondaryColor, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        else -> {
            Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}

@Composable
internal fun SavedLocationChatContent(
    rawText: String,
    textColor: Color,
    context: Context
) {
    val lines = rawText.lines().map { it.trim() }.filter { it.isNotBlank() }
    val mapLink = lines.firstOrNull { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }.orEmpty()
    val locationName = lines
        .filterNot { it == mapLink }
        .joinToString(" ")
        .removePrefix("📍")
        .trim()
        .ifBlank { "Saved Location" }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFFE8F5E9)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Default.LocationOn,
                    contentDescription = AppText.t("Saved Location", "သိမ်းထားသောနေရာ"),
                    tint = MPBrand.Success,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = locationName,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1B5E20),
                    fontSize = 14.sp
                )
            }
            if (mapLink.isNotBlank()) {
                Text(
                    text = "Google Maps ဖွင့်ရန်",
                    color = MPBrand.Red,
                    textDecoration = TextDecoration.Underline,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(mapLink)))
                        }.onFailure {
                            Toast.makeText(context, AppText.t("Unable to open Google Maps.", "Google Maps ဖွင့်၍မရပါ။"), Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            } else if (rawText.isNotBlank()) {
                LinkifiedText(text = rawText, textColor = textColor)
            }
        }
    }
}
