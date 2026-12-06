package com.christayza.pickuptaxi.viewmodels.meter

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.taxi.core.models.SharedTrackingData
import com.christayza.pickuptaxi.utils.SessionEventGate

/** CALLMETAXI_METER_SINGLE_OWNER_V1
 * The active-trip service and every UI surface use one process lifetime owner.
 * Activity/service destruction must not clear an active meter. Session changes
 * clear the old ViewModel scope while preserving its durable recovery. Process death
 * creates a new store and restores the existing durable meter snapshot.
 */
object MeterRuntime : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    private var ownerEpoch: String? = null
    var serviceAlive: Boolean = false

    fun get(context: Context, startServiceOnRestore: Boolean = true): MeterViewModel {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Meter runtime requires Main" }
        val epoch = SessionEventGate.snapshot()?.epoch.orEmpty()
        if (ownerEpoch != epoch) {
            viewModelStore.clear()
            SharedTrackingData.isTracking = false
            SharedTrackingData.distance = 0.0
            SharedTrackingData.fare = 0
            ownerEpoch = epoch
        }
        return ViewModelProvider(this)[MeterViewModel::class.java].also {
            it.initPersistentTracking(context.applicationContext, startServiceOnRestore)
        }
    }
}
