package com.chris.mingalarpar.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Customer-only appearance. Driver/staff colors, typography and system bars stay owned by their theme. */
object MingalarCustomerBrand {
    val Red = Color(0xFFC81E1E)
    val DeepRed = Color(0xFF981414)
    val SoftRed = Color(0xFFFFEDEA)
    val Ivory = Color(0xFFFAF8F5)
    val Navy = Color(0xFF14243A)
    val Gold = Color(0xFFF2C14E)
    val Blue = Color(0xFF0759B6)
}
val LocalMingalarCustomerAppearance = staticCompositionLocalOf { false }
private val CustomerColors = lightColorScheme(
    primary = MingalarCustomerBrand.Red, onPrimary = Color.White,
    primaryContainer = MingalarCustomerBrand.SoftRed, onPrimaryContainer = MingalarCustomerBrand.DeepRed,
    secondary = MingalarCustomerBrand.Navy, onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9EFF6), onSecondaryContainer = MingalarCustomerBrand.Navy,
    tertiary = MingalarCustomerBrand.Blue, onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE7F0FC), onTertiaryContainer = MingalarCustomerBrand.Navy,
    background = MingalarCustomerBrand.Ivory, onBackground = MingalarCustomerBrand.Navy,
    surface = Color.White, onSurface = MingalarCustomerBrand.Navy,
    surfaceVariant = Color(0xFFF2EEEA), onSurfaceVariant = Color(0xFF62616A),
    outline = Color(0xFF817A76), outlineVariant = Color(0xFFE3DDD7),
    error = Color(0xFFB3261E), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    inverseSurface = MingalarCustomerBrand.Navy, inverseOnSurface = Color.White,
    inversePrimary = Color(0xFFFFB4A9)
)
@Composable
fun MingalarCustomerTheme(enabled: Boolean, content: @Composable () -> Unit) {
    // Always provide false on logout/role switch: no Customer styling can leak into Driver routes.
    CompositionLocalProvider(LocalMingalarCustomerAppearance provides enabled) {
        if (enabled) MaterialTheme(
            colorScheme = CustomerColors,
            typography = MaterialTheme.typography,
            shapes = Shapes(
                extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp),
                extraLarge = RoundedCornerShape(28.dp)
            ), content = content
        ) else content()
    }
}
val CustomerAwarePrimary: Color
    @Composable get() = if (LocalMingalarCustomerAppearance.current) MaterialTheme.colorScheme.primary else PrimaryColor
val CustomerAwareBackground: Color
    @Composable get() = if (LocalMingalarCustomerAppearance.current) MaterialTheme.colorScheme.background else BackgroundColor
