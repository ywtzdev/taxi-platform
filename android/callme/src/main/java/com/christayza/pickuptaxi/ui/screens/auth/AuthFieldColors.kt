package com.christayza.pickuptaxi.ui.screens.auth

import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
internal fun authFieldColors() =
    OutlinedTextFieldDefaults.colors(
        focusedTextColor = AuthBrandBlack,
        unfocusedTextColor = AuthBrandBlack,
        disabledTextColor = AuthBrandMuted,
        focusedBorderColor = AuthBrandBlack,
        unfocusedBorderColor = AuthBrandBlack.copy(alpha = 0.34f),
        focusedLabelColor = AuthBrandBlack,
        unfocusedLabelColor = AuthBrandMuted,
        focusedLeadingIconColor = AuthBrandBlack,
        unfocusedLeadingIconColor = AuthBrandMuted,
        focusedTrailingIconColor = AuthBrandBlack,
        unfocusedTrailingIconColor = AuthBrandMuted,
        cursorColor = AuthBrandBlack,
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent
    )
