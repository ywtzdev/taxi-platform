package com.chris.mingalarpar.ui.screens.auth

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import com.chris.mingalarpar.ui.theme.MPBrand

/**
 * Keeps authentication screens edge-to-edge while matching their own backgrounds.
 * The app-wide system-bar policy is restored when the auth screen leaves composition.
 */
@Composable
internal fun AuthScreenSystemBars(
    statusBarColor: Color,
    navigationBarColor: Color = statusBarColor
) {
    val view = LocalView.current
    val activity = view.context as? ComponentActivity
    val statusArgb = statusBarColor.toArgb()
    val navigationArgb = navigationBarColor.toArgb()

    SideEffect {
        activity?.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(statusArgb),
            navigationBarStyle = SystemBarStyle.dark(navigationArgb)
        )
    }

    DisposableEffect(activity) {
        onDispose {
            activity?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(MPBrand.Navy.toArgb()),
                navigationBarStyle = SystemBarStyle.light(
                    MPBrand.SoftBackground.toArgb(),
                    MPBrand.SoftBackground.toArgb()
                )
            )
        }
    }
}
