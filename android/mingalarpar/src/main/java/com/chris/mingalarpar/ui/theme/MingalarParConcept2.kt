package com.chris.mingalarpar.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Approved Mingalar Par Taxi Group visual tokens.
 *
 * Compatibility names from the previous Concept 3 theme are deliberately retained because
 * they are used throughout the existing Compose source. New code should prefer the semantic
 * aliases (PrimaryAction, Navigation, Danger, Vip, Dong, and the operational state colors).
 */
object MPBrand {
    // Exact approved brand colors.
    val Red = Color(0xFFC81E1E)
    val Blue = Color(0xFFC81E1E)
    val Gold = Color(0xFFFFC107)
    val Navy = Color(0xFF7D1111)

    // Compatibility shades retained for existing callers.
    val RedDark = Color(0xFFA81717)
    val RedDeep = Color(0xFF7D1111)
    val SoftRed = Color(0xFFFFF0F0)
    val RedMist = Color(0xFFFFF8F8)
    val SoftBlue = Color(0xFFFFF0F0)
    val SoftGold = Color(0xFFFFF8E1)

    val White = Color(0xFFFFFFFF)
    val Ink = Navy
    val Dark = Ink
    val Muted = Color(0xFF64748B)
    val SoftBackground = Color(0xFFF8FAFC)
    val SurfaceSoft = Color(0xFFF1F5F9)
    val Divider = Color(0xFFDCE5F0)

    val Success = Color(0xFF12B76A)
    val Warning = Gold
    val Error = Color(0xFFE32636)

    // Semantic aliases for new UI. These prevent one overloaded "primary" color from being
    // reused for actions, navigation, destructive states, and order types.
    val Surface = White
    val Background = SoftBackground
    val LightBackground = SoftBackground
    val Border = Divider
    val SecondaryText = Muted
    val Chrome = Navy
    val Navigation = Blue
    val OnNavigation = White
    val PrimaryAction = Gold
    val OnPrimaryAction = Navy
    val Danger = Error
    val Vip = Color(0xFF7C3AED)
    val Dong = Color(0xFFF97316)
    val Idle = Color(0xFF9CA3AF)
    val Normal = Blue
    val Driving = Success
    val Free = Gold
    val Offline = Danger
    val Pickup = Blue
    val Destination = Red

    // Approved component geometry.
    val CardShape = RoundedCornerShape(18.dp)
    val HeroShape = RoundedCornerShape(26.dp)
    val ButtonShape = RoundedCornerShape(26.dp)
    val FieldShape = RoundedCornerShape(14.dp)
    val ChipShape = RoundedCornerShape(50.dp)

    val AppBarHeight = 64.dp
    val MainButtonHeight = 52.dp
    val MinimumTouchTarget = 48.dp
    val BottomNavigationHeight = 72.dp
}
