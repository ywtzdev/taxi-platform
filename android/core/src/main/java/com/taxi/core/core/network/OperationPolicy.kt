package com.taxi.core.core.network

import com.taxi.core.core.error.toAppFailure
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/**
 * Central timeout/retry policy for Android-side operations.
 * Non-idempotent financial mutations intentionally use one attempt only.
 */
data class OperationPolicy(
    val timeoutMs: Long,
    val maxAttempts: Int = 1,
    val initialDelayMs: Long = 400L,
    val multiplier: Double = 2.0,
    val maxDelayMs: Long = 3_000L
) {
    init {
        require(timeoutMs > 0)
        require(maxAttempts > 0)
        require(initialDelayMs >= 0)
        require(multiplier >= 1.0)
        require(maxDelayMs >= initialDelayMs)
    }
}

object OperationPolicies {
    val CriticalMutation = OperationPolicy(timeoutMs = 20_000L, maxAttempts = 1)
    val RegistrationMutation = OperationPolicy(timeoutMs = 30_000L, maxAttempts = 1)
    val IdempotentMutation = OperationPolicy(timeoutMs = 15_000L, maxAttempts = 2)
    val Settlement = OperationPolicy(timeoutMs = 55_000L, maxAttempts = 1)
    val Read = OperationPolicy(timeoutMs = 15_000L, maxAttempts = 3)
}

class OperationExecutor {
    suspend fun <T> execute(
        policy: OperationPolicy,
        block: suspend (attempt: Int) -> T
    ): Result<T> {
        var lastFailure: Throwable? = null
        var nextDelay = policy.initialDelayMs

        repeat(policy.maxAttempts) { index ->
            val attempt = index + 1
            try {
                return Result.success(withTimeout(policy.timeoutMs) { block(attempt) })
            } catch (error: TimeoutCancellationException) {
                lastFailure = error
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastFailure = error
            }

            val failure = requireNotNull(lastFailure)
            val canRetry = attempt < policy.maxAttempts && failure.toAppFailure().retryable
            if (!canRetry) return Result.failure(failure)

            if (nextDelay > 0) delay(nextDelay)
            nextDelay = (nextDelay * policy.multiplier)
                .roundToLong()
                .coerceAtMost(policy.maxDelayMs)
        }

        return Result.failure(lastFailure ?: IllegalStateException("Operation failed"))
    }
}
