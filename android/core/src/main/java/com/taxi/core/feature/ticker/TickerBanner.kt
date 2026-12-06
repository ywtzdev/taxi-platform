package com.taxi.core.feature.ticker

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.isActive

/**
 * Custom TV-news style top ticker banner ("နဖူးစည်း") — intentionally NOT `basicMarquee`.
 *
 * - Always scrolls from just off the right edge to fully off the left edge forever, even for short text.
 * - Uses `Animatable` + `Modifier.graphicsLayer { translationX = ... }` with `LinearEasing`
 *   so animation causes zero recompositions per frame.
 * - Falls back to static single-line ellipsis text when system animations are disabled
 *   (`Settings.Global.ANIMATOR_DURATION_SCALE == 0f`).
 * - Lifecycle-aware: pauses automatically when lifecycle drops below `STARTED`.
 * - Safe for Myanmar tall vowels/medials and font scale 1.3 via `defaultMinSize(minHeight = 32.dp)`
 *   and `includeFontPadding = true`.
 * - Sets TalkBack semantics once per `text` change (never per frame).
 */
@Composable
fun TickerBanner(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    accentColor: Color = contentColor.copy(alpha = 0.9f),
    showMegaphoneIcon: Boolean = true,
    applyStatusBarPadding: Boolean = false,
    forceAnimationsDisabled: Boolean? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var isLifecycleStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemAnimationsDisabled = rememberSystemAnimationsDisabled(context)
    val animationsDisabled = forceAnimationsDisabled ?: systemAnimationsDisabled

    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var textWidthPx by remember { mutableIntStateOf(0) }
    var scrollReady by remember(text, animationsDisabled) { mutableStateOf(false) }
    val offsetX = remember { Animatable(0f) }

    LaunchedEffect(text, viewportWidthPx, textWidthPx, isLifecycleStarted, animationsDisabled, density.density) {
        if (animationsDisabled || !isLifecycleStarted || viewportWidthPx <= 0 || textWidthPx <= 0) {
            return@LaunchedEffect
        }
        val durationMs = TickerBannerPolicy.scrollDurationMs(
            containerPx = viewportWidthPx.toFloat(),
            textPx = textWidthPx.toFloat(),
            density = density.density
        ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        while (isActive) {
            offsetX.snapTo(viewportWidthPx.toFloat())
            scrollReady = true
            offsetX.animateTo(
                targetValue = -textWidthPx.toFloat(),
                animationSpec = tween(durationMillis = durationMs, easing = LinearEasing)
            )
        }
    }

    val tickerTextStyle = remember(contentColor) {
        TextStyle(
            color = contentColor,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
            platformStyle = PlatformTextStyle(includeFontPadding = true)
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor)
            .then(if (applyStatusBarPadding) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier)
            .semantics(mergeDescendants = true) {
                contentDescription = text
                liveRegion = LiveRegionMode.Polite
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 32.dp)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showMegaphoneIcon) {
                Box(
                    modifier = Modifier
                        .padding(start = 10.dp, end = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = TickerMegaphoneIcon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (animationsDisabled) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = if (showMegaphoneIcon) 2.dp else 12.dp, end = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = text,
                        style = tickerTextStyle,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds()
                        .onSizeChanged { size -> viewportWidthPx = size.width },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = text,
                        style = tickerTextStyle,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                        modifier = Modifier
                            .wrapContentWidth(unbounded = true, align = Alignment.Start)
                            .onSizeChanged { size -> textWidthPx = size.width }
                            .graphicsLayer {
                                alpha = if (scrollReady) 1f else 0f
                                translationX = offsetX.value
                            }
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(accentColor.copy(alpha = 0.28f))
        )
    }
}

@Composable
private fun rememberSystemAnimationsDisabled(context: Context): Boolean {
    var disabled by remember(context) { mutableStateOf(isAnimatorScaleZero(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                disabled = isAnimatorScaleZero(context)
            }
        }
        runCatching { resolver.registerContentObserver(uri, false, observer) }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return disabled
}

private fun isAnimatorScaleZero(context: Context): Boolean =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)

/** Lightweight built-in megaphone vector so `:core` needs no `material-icons-extended` dependency. */
private val TickerMegaphoneIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "TickerMegaphone",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            // Speaker cone & handle
            moveTo(3f, 10f)
            verticalLineTo(14f)
            horizontalLineTo(7f)
            lineTo(14f, 19f)
            verticalLineTo(5f)
            lineTo(7f, 10f)
            horizontalLineTo(3f)
            close()
            // Sound wave arc
            moveTo(16.5f, 8.5f)
            curveTo(17.7f, 9.4f, 18.5f, 10.6f, 18.5f, 12f)
            curveTo(18.5f, 13.4f, 17.7f, 14.6f, 16.5f, 15.5f)
            verticalLineTo(13.8f)
            curveTo(17.1f, 13.3f, 17.5f, 12.7f, 17.5f, 12f)
            curveTo(17.5f, 11.3f, 17.1f, 10.7f, 16.5f, 10.2f)
            verticalLineTo(8.5f)
            close()
            moveTo(16.5f, 5.2f)
            verticalLineTo(6.9f)
            curveTo(18.8f, 7.9f, 20.5f, 9.8f, 20.5f, 12f)
            curveTo(20.5f, 14.2f, 18.8f, 16.1f, 16.5f, 17.1f)
            verticalLineTo(18.8f)
            curveTo(19.7f, 17.7f, 22f, 15.1f, 22f, 12f)
            curveTo(22f, 8.9f, 19.7f, 6.3f, 16.5f, 5.2f)
            close()
        }
    }.build()
}
