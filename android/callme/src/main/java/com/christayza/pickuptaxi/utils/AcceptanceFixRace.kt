package com.christayza.pickuptaxi.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

/** Race genuine fix sources; null/errors cannot beat another source's valid fix. */
internal suspend fun <T : Any> firstUsableAcceptanceFix(
    timeoutMs: Long,
    sources: List<suspend () -> T?>
): T? = supervisorScope {
    val results = Channel<Result<T?>>(sources.size.coerceAtLeast(1))
    val jobs = sources.map { source -> launch {
        val result = try { Result.success(source()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure<T?>(failure) }
        results.send(result)
    } }
    try {
        withTimeoutOrNull(timeoutMs) {
            var firstFailure: Throwable? = null
            repeat(sources.size) {
                val result = results.receive()
                result.getOrNull()?.let { return@withTimeoutOrNull it }
                if (firstFailure == null) firstFailure = result.exceptionOrNull()
            }
            firstFailure?.let { throw it }
            null
        }
    } finally {
        jobs.forEach { it.cancel() }
        results.cancel()
    }
}
