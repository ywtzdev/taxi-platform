package com.christayza.pickuptaxi.viewmodels.meter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

/** CALLMETAXI_KM_START_SINGLE_AUTHORITY_V2_1. Call on the meter owner's Main dispatcher. */
internal class MeterTripStartGate(private val ownerScope: CoroutineScope) {
    private var pending: Deferred<Boolean>? = null
    val isBusy: Boolean get() = pending != null

    fun request(
        authorize: suspend () -> Unit,
        commit: () -> Boolean,
        onFailure: (Exception) -> Unit
    ): Deferred<Boolean>? {
        if (pending != null || ownerScope.coroutineContext[Job]?.isActive == false) return null
        lateinit var task: Deferred<Boolean>
        task = ownerScope.async(start = CoroutineStart.LAZY) {
            try {
                authorize()
                commit()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure(error)
                false
            } finally {
                if (pending === task) pending = null
            }
        }
        pending = task
        task.start()
        return task
    }
}
