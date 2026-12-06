package com.chris.mingalarpar.ui.screens.settings

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import com.chris.mingalarpar.feature.ticker.TickerBannerRepository
import com.chris.mingalarpar.ui.components.brand.mpPremiumTopAppBarColors
import com.chris.mingalarpar.ui.theme.MPBrand
import com.taxi.core.feature.ticker.TickerBannerSettingsScreenContent
import com.taxi.core.models.UserAccount

internal object MingalarparTickerColors {
    @Composable
    fun containerColor(): Color =
        if (isSystemInDarkTheme()) Color(0xFF5D0E0E) else MPBrand.RedDeep

    @Composable
    fun contentColor(): Color =
        if (isSystemInDarkTheme()) Color(0xFFFFF8F5) else MPBrand.White

    @Composable
    fun accentColor(): Color = MPBrand.Gold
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
        bannerContainerColor = MingalarparTickerColors.containerColor(),
        bannerContentColor = MingalarparTickerColors.contentColor(),
        bannerAccentColor = MingalarparTickerColors.accentColor(),
        screenContainerColor = MPBrand.Background,
        topBarColors = mpPremiumTopAppBarColors(),
        topBarTitleColor = MPBrand.White,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MPBrand.White)
            }
        },
        saveButtonContainerColor = MPBrand.Blue,
        saveButtonContentColor = MPBrand.White
    )
}
