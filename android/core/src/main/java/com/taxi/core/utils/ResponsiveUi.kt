package com.taxi.core.utils

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.taxi.core.brand.Brand

/**
 * Keeps the phone UI stable across devices with extreme font/display settings.
 * Density remains device-native; only font scale is bounded, and wide devices
 * keep a phone-sized content column instead of stretching every control.
 */
@Composable
fun TaxiResponsiveRoot(content: @Composable () -> Unit) {
    val currentDensity = LocalDensity.current
    val configuration = LocalConfiguration.current
    val maxFontScale = when {
        configuration.screenWidthDp < 360 -> 1.00f
        configuration.screenWidthDp < 400 -> 1.08f
        else -> 1.15f
    }
    val boundedFontScale = currentDensity.fontScale.coerceIn(0.90f, maxFontScale)

    CompositionLocalProvider(
        LocalDensity provides Density(
            density = currentDensity.density,
            fontScale = boundedFontScale
        )
    ) {
        val rootModifier = if (Brand.config.rootSafeDrawingPadding) {
            Modifier.fillMaxSize().safeDrawingPadding()
        } else {
            Modifier.fillMaxSize()
        }
        Box(
            modifier = rootModifier,
            contentAlignment = Alignment.TopCenter
        ) {
            val contentModifier = if (configuration.screenWidthDp >= 600) {
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
            } else {
                Modifier.fillMaxSize()
            }
            Box(modifier = contentModifier) {
                content()
            }
        }
    }
}

@Composable
fun CallMeResponsiveRoot(content: @Composable () -> Unit) = TaxiResponsiveRoot(content)
