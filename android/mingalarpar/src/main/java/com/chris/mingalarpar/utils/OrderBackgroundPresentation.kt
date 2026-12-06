package com.chris.mingalarpar.utils

internal object OrderBackgroundPresentation {
    fun visibleForAudio(foreground: Boolean, interactive: Boolean, keyguardLocked: Boolean): Boolean =
        foreground && interactive && !keyguardLocked
}
