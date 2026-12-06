package com.taxi.core.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Deterministic killed-state FCM ingress pipeline shared by both apps:
 *   1. [initSessionGate]
 *   2. [restoreForBackground] (only when session gate is closed, bounded by [restoreTimeoutMs])
 *   3. [acceptsPush] (strict recipient binding + active session epoch)
 *   4. [dispatch] inside [runIfCurrent] (high-priority notification/sound + overlay FGS)
 *
 * Captures monotonic per-step timings so debug-gated logs can confirm delivery stays within
 * FCM's ~10 s execution budget.
 */
object FcmPushPipeline {
    const val RESTORE_TIMEOUT_MS: Long = 5_000L
    const val FCM_BUDGET_MS: Long = 10_000L

    enum class RestoreOutcome {
        ALREADY_ACTIVE,
        RESTORED,
        FAILED,
        TIMEOUT
    }

    data class Result(
        val initMs: Long,
        val restoreMs: Long,
        val restoreOutcome: RestoreOutcome,
        val acceptsMs: Long,
        val accepted: Boolean,
        val dispatchMs: Long,
        val dispatched: Boolean,
        val totalMs: Long,
        val withinBudget: Boolean
    )

    fun execute(
        restoreTimeoutMs: Long = RESTORE_TIMEOUT_MS,
        budgetMs: Long = FCM_BUDGET_MS,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        initSessionGate: () -> Unit,
        isSessionActive: () -> Boolean,
        restoreForBackground: suspend () -> Boolean,
        acceptsPush: () -> Boolean,
        currentEpoch: () -> String?,
        runIfCurrent: (String, () -> Unit) -> Boolean,
        dispatch: () -> Unit,
        onTimings: (Result) -> Unit = {}
    ): Result {
        val totalStart = clockMs()

        val initStart = clockMs()
        initSessionGate()
        val initMs = (clockMs() - initStart).coerceAtLeast(0L)

        val restoreStart = clockMs()
        val restoreOutcome = if (isSessionActive()) {
            RestoreOutcome.ALREADY_ACTIVE
        } else {
            val restored = runBlocking(ioDispatcher) {
                withTimeoutOrNull(restoreTimeoutMs) {
                    try {
                        restoreForBackground()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            when (restored) {
                null -> RestoreOutcome.TIMEOUT
                true, false -> if (isSessionActive()) RestoreOutcome.RESTORED else RestoreOutcome.FAILED
            }
        }
        val restoreMs = (clockMs() - restoreStart).coerceAtLeast(0L)

        val acceptsStart = clockMs()
        val accepted = acceptsPush()
        val epoch = if (accepted) currentEpoch()?.takeIf { it.isNotBlank() } else null
        val acceptsMs = (clockMs() - acceptsStart).coerceAtLeast(0L)

        val dispatchStart = clockMs()
        var dispatched = false
        if (accepted && epoch != null) {
            dispatched = runIfCurrent(epoch, dispatch)
        }
        val dispatchMs = (clockMs() - dispatchStart).coerceAtLeast(0L)

        val totalMs = (clockMs() - totalStart).coerceAtLeast(0L)
        val result = Result(
            initMs = initMs,
            restoreMs = restoreMs,
            restoreOutcome = restoreOutcome,
            acceptsMs = acceptsMs,
            accepted = accepted && epoch != null,
            dispatchMs = dispatchMs,
            dispatched = dispatched,
            totalMs = totalMs,
            withinBudget = totalMs <= budgetMs
        )
        onTimings(result)
        return result
    }
}
