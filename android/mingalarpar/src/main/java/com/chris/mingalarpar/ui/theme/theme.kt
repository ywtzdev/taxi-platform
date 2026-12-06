package com.chris.mingalarpar.ui.theme

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MingalarParTaxiColorScheme = lightColorScheme(
    primary = MPBrand.Blue,
    onPrimary = MPBrand.White,
    primaryContainer = MPBrand.SoftBlue,
    onPrimaryContainer = MPBrand.Navy,
    secondary = MPBrand.Red,
    onSecondary = MPBrand.White,
    secondaryContainer = MPBrand.SoftRed,
    onSecondaryContainer = MPBrand.RedDeep,
    tertiary = MPBrand.Gold,
    onTertiary = MPBrand.Navy,
    tertiaryContainer = MPBrand.SoftGold,
    onTertiaryContainer = MPBrand.Navy,
    background = MPBrand.SoftBackground,
    onBackground = MPBrand.Navy,
    surface = MPBrand.White,
    onSurface = MPBrand.Navy,
    surfaceVariant = MPBrand.SurfaceSoft,
    onSurfaceVariant = MPBrand.Muted,
    outline = MPBrand.Divider,
    outlineVariant = MPBrand.Divider,
    error = MPBrand.Danger,
    onError = MPBrand.White,
    errorContainer = MPBrand.SoftRed,
    onErrorContainer = MPBrand.RedDeep
)

/**
 * System sans is intentional for this dependency-free payload. It provides Android's Myanmar
 * fallback while remaining compatible with the approved geometric-sans direction.
 */
private val MingalarParTaxiTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = 32.sp,
        lineHeight = 38.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 24.sp,
        lineHeight = 31.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 27.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    )
)

private val MingalarParTaxiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = MPBrand.ButtonShape,
    large = MPBrand.CardShape,
    extraLarge = MPBrand.HeroShape
)

@Composable
fun MingalarParTaxiTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? ComponentActivity)?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(MPBrand.Navy.toArgb()),
                navigationBarStyle = SystemBarStyle.light(
                    MPBrand.SoftBackground.toArgb(),
                    MPBrand.SoftBackground.toArgb()
                )
            )
        }
    }

    MaterialTheme(
        colorScheme = MingalarParTaxiColorScheme,
        typography = MingalarParTaxiTypography,
        shapes = MingalarParTaxiShapes,
        content = content
    )
}
