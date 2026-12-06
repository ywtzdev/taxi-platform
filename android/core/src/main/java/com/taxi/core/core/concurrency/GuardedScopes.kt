package com.taxi.core.core.concurrency

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/**
 * rememberCoroutineScope() whose coroutines cannot crash the app: a SupervisorJob under the composition's
 * job (so everything is still cancelled when the screen leaves) plus AppCoroutineScopes.guard.
 */
@Composable
fun rememberGuardedCoroutineScope(): CoroutineScope {
    val composition = rememberCoroutineScope()
    return remember(composition) {
        CoroutineScope(composition.coroutineContext + SupervisorJob(composition.coroutineContext[Job]) + AppCoroutineScopes.guard)
    }
}
