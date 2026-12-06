package com.chris.mingalarpar.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Foreground-only recording; one interruption per lease, never another owner's recorder. */
@Composable
fun RecordingSilenceGuard(active: Boolean, leaseId: Long?, onInterrupted: () -> Unit) {
    val stop by rememberUpdatedState(onInterrupted)
    val lifecycleOwner = LocalLifecycleOwner.current
    val interrupted = remember(active, leaseId) { AtomicBoolean(false) }
    fun interruptOwnedRecording() {
        if (RecordingInterruptionPolicy.mayStop(active, leaseId, OrderRecordingAudioFocus.currentLeaseId()) &&
            interrupted.compareAndSet(false, true)) stop()
    }
    DisposableEffect(lifecycleOwner, active, leaseId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) interruptOwnedRecording()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) interruptOwnedRecording()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(active, leaseId) {
        if (active) {
            while (isActive && !interrupted.get()) {
                if (!RecordingInterruptionPolicy.mayStop(active, leaseId, OrderRecordingAudioFocus.currentLeaseId())) break
                if (!OrderRecordingAudioFocus.verifySilence(leaseId)) {
                    interruptOwnedRecording()
                    break
                }
                delay(200L)
            }
        }
    }
}
