package com.chris.mingalarpar.ui.components.brand

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import com.chris.mingalarpar.ui.theme.MPBrand

/** Shared navy chrome used by every non-auth destination. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun mpPremiumTopAppBarColors(): TopAppBarColors =
    TopAppBarDefaults.topAppBarColors(
        containerColor = MPBrand.Navy,
        scrolledContainerColor = MPBrand.Navy,
        navigationIconContentColor = MPBrand.White,
        titleContentColor = MPBrand.White,
        actionIconContentColor = MPBrand.White
    )

