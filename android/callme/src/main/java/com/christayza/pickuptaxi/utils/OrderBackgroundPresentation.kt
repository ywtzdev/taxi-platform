package com.christayza.pickuptaxi.utils

internal object OrderBackgroundPresentation {
    fun visibleForAudio(foreground: Boolean,interactive: Boolean,keyguardLocked: Boolean): Boolean =
        foreground && interactive && !keyguardLocked
}
