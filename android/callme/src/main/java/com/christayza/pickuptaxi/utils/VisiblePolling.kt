package com.christayza.pickuptaxi.utils

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle

/** UI request polling resumes immediately; trip GPS/FCM/audio services remain independent. */
@Composable
internal fun visiblePollingAllowed(epoch: String): Boolean {
    val owner=LocalLifecycleOwner.current
    val state by owner.lifecycle.currentStateFlow.collectAsState()
    val foreground by AppSyncCoordinator.isForeground.collectAsState()
    return epoch.isNotBlank() && foreground && state.isAtLeast(Lifecycle.State.RESUMED)
}
