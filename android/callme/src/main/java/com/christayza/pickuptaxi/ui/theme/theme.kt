package com.christayza.pickuptaxi.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val CallMeTaxiColorScheme = lightColorScheme(
    primary = PrimaryColor,
    secondary = SecondaryColor,
    background = BackgroundColor,
    surface = SurfaceColor,
    surfaceVariant = SurfaceVariantColor,
    onPrimary = SecondaryColor,
    onSecondary = PrimaryColor,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    onSurfaceVariant = TextMuted,
    outline = OutlineColor,
    outlineVariant = OutlineColor.copy(alpha = 0.45f)
)

@Composable
fun CallMeTaxiTheme(content: @Composable () -> Unit) {
    val colorScheme = CallMeTaxiColorScheme
    MaterialTheme(colorScheme = colorScheme, content = content)
}
