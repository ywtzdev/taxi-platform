package com.christayza.pickuptaxi.ui.screens.settings

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import com.christayza.pickuptaxi.feature.ticker.TickerBannerRepository
import com.christayza.pickuptaxi.ui.theme.BackgroundColor
import com.christayza.pickuptaxi.ui.theme.PrimaryColor
import com.christayza.pickuptaxi.ui.theme.SecondaryColor
import com.taxi.core.feature.ticker.TickerBannerSettingsScreenContent
import com.taxi.core.models.UserAccount

internal object CallMeTickerColors {
    @Composable
    fun containerColor(): Color =
        if (isSystemInDarkTheme()) Color(0xFF28241E) else Color(0xFF1A1815)

    @Composable
    fun contentColor(): Color =
        if (isSystemInDarkTheme()) Color(0xFFFAF5EB) else Color(0xFFF6F1E7)

    @Composable
    fun accentColor(): Color =
        if (isSystemInDarkTheme()) Color(0xFFE8C47A) else Color(0xFFE0B86A)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TickerBannerSettingsScreen(
    currentUserAccount: UserAccount?,
    onBack: () -> Unit
) {
    val currentState by TickerBannerRepository.state.collectAsState()
    TickerBannerSettingsScreenContent(
        currentRole = currentUserAccount?.role,
        initialState = currentState,
        onRefresh = { TickerBannerRepository.refreshFromServerOrThrow() },
        onSave = { enabled, text, expectedVersion ->
            TickerBannerRepository.save(enabled = enabled, text = text, expectedVersion = expectedVersion)
        },
        onBack = onBack,
        bannerContainerColor = CallMeTickerColors.containerColor(),
        bannerContentColor = CallMeTickerColors.contentColor(),
        bannerAccentColor = CallMeTickerColors.accentColor(),
        screenContainerColor = BackgroundColor,
        topBarColors = TopAppBarDefaults.topAppBarColors(containerColor = SecondaryColor),
        topBarTitleColor = PrimaryColor,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = PrimaryColor)
            }
        },
        saveButtonContainerColor = PrimaryColor,
        saveButtonContentColor = SecondaryColor
    )
}
