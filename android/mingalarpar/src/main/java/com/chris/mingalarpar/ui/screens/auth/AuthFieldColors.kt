package com.chris.mingalarpar.ui.screens.auth

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import com.chris.mingalarpar.ui.theme.MPBrand

/** Existing auth field helper retained with approved focus, surface, and error semantics. */
@Composable
internal fun authFieldColors() =
    OutlinedTextFieldDefaults.colors(
        focusedTextColor = AuthBrandNavy,
        unfocusedTextColor = AuthBrandNavy,
        disabledTextColor = AuthBrandMuted,
        errorTextColor = AuthBrandNavy,
        focusedBorderColor = AuthFocus,
        unfocusedBorderColor = AuthBrandLine,
        disabledBorderColor = AuthBrandLine.copy(alpha = 0.62f),
        errorBorderColor = AuthDanger,
        focusedLabelColor = AuthFocus,
        unfocusedLabelColor = AuthBrandMuted,
        disabledLabelColor = AuthBrandMuted.copy(alpha = 0.72f),
        errorLabelColor = AuthDanger,
        focusedLeadingIconColor = AuthFocus,
        unfocusedLeadingIconColor = AuthBrandMuted,
        disabledLeadingIconColor = AuthBrandMuted.copy(alpha = 0.72f),
        errorLeadingIconColor = AuthDanger,
        focusedTrailingIconColor = AuthFocus,
        unfocusedTrailingIconColor = AuthBrandMuted,
        disabledTrailingIconColor = AuthBrandMuted.copy(alpha = 0.72f),
        errorTrailingIconColor = AuthDanger,
        cursorColor = AuthFocus,
        errorCursorColor = AuthDanger,
        focusedContainerColor = AuthBrandSurface,
        unfocusedContainerColor = AuthBrandSurface,
        disabledContainerColor = MPBrand.SurfaceSoft,
        errorContainerColor = AuthBrandSurface
    )

/** Gold/navy auth CTA colors for Login, Register, and profile-setup primary actions. */
@Composable
internal fun authPrimaryButtonColors() =
    ButtonDefaults.buttonColors(
        containerColor = AuthPrimaryAction,
        contentColor = AuthOnPrimaryAction,
        disabledContainerColor = AuthPrimaryAction.copy(alpha = 0.38f),
        disabledContentColor = AuthOnPrimaryAction.copy(alpha = 0.58f)
    )

