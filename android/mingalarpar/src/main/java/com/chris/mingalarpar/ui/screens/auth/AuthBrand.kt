package com.chris.mingalarpar.ui.screens.auth

import com.chris.mingalarpar.ui.theme.MPBrand

// Compatibility names retained so auth behavior and existing callers stay untouched.
internal val AuthBrandBlack = MPBrand.Navy
internal val AuthBrandMilk = MPBrand.White
internal val AuthBrandSurface = MPBrand.White
internal val AuthBrandLine = MPBrand.Divider
internal val AuthBrandMuted = MPBrand.Muted
internal val AuthBrandGold = MPBrand.Gold
internal val AuthBrandNavy = MPBrand.Navy
internal val AuthBrandCream = MPBrand.SoftBackground

// New semantic aliases. Main auth CTAs must use gold with navy content; AuthBrandNavy remains
// true navy because it is also used for backgrounds, headings, switches, and navigation icons.
internal val AuthPrimaryAction = MPBrand.Gold
internal val AuthOnPrimaryAction = MPBrand.Navy
internal val AuthFocus = MPBrand.Blue
internal val AuthDanger = MPBrand.Danger
