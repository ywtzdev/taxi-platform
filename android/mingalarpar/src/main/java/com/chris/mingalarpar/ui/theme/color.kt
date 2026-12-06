package com.chris.mingalarpar.ui.theme

/**
 * Legacy aliases kept source-compatible with the existing app.
 *
 * PrimaryColor is intentionally the approved interaction blue. Gold is exposed separately as
 * PrimaryActionColor so main calls to action can use gold with navy content. SecondaryColor must
 * remain white: existing source frequently treats it as content drawn on PrimaryColor.
 */
val PrimaryColor = MPBrand.Blue
val SecondaryColor = MPBrand.White

val BackgroundColor = MPBrand.SoftBackground
val SurfaceColor = MPBrand.White
val TextPrimary = MPBrand.Ink
val TextMuted = MPBrand.Muted
val OutlineColor = MPBrand.Divider
val SurfaceVariantColor = MPBrand.SurfaceSoft

// New semantic aliases for explicit visual intent.
val PrimaryActionColor = MPBrand.PrimaryAction
