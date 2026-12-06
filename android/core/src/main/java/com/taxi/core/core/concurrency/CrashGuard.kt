package com.taxi.core.core.concurrency

import com.taxi.core.core.logging.AppLog
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs a system callback (push delivery, broadcast) so an unexpected exception is logged and reported to
 * Crashlytics as non-fatal instead of killing the app. Cancellation still propagates.
 */
object CrashGuard {
    inline fun <T> run(tag: String, block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        runCatching { AppLog.e(tag, "Recovered from an unexpected failure", error) }
        runCatching { com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error) }
        null
    }
}
