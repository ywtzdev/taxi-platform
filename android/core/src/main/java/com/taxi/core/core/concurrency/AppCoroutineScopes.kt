package com.taxi.core.core.concurrency

import com.taxi.core.core.logging.AppLog
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application-owned coroutine scopes for work that must not be tied to a
 * Compose recomposition or a short-lived Activity instance.
 *
 */
object AppCoroutineScopes {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        runCatching { AppLog.e("AppCoroutineScopes", "Uncaught background coroutine failure", throwable) }
        runCatching { com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(throwable) }
    }

    /** Add to any coroutine context so an escaped exception is logged + reported instead of killing the app. */
    val guard: CoroutineExceptionHandler get() = exceptionHandler

    val application: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + exceptionHandler
    )

    val io: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + exceptionHandler
    )

    fun launchIo(block: suspend CoroutineScope.() -> Unit): Job = io.launch(block = block)
}
