package com.taxi.core.sync

import com.taxi.core.brand.Brand
import kotlinx.coroutines.flow.StateFlow

data class AppSyncRequest(
    val reason: String,
    val orderId: String? = null,
    val refreshOrders: Boolean = true,
    val refreshChat: Boolean = true,
    val refreshTrips: Boolean = true,
    val refreshSettings: Boolean = true,
    val reconnectRealtime: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

/** Narrow port to the host app's AppSyncCoordinator. */
interface SyncPort {
    val isForeground: StateFlow<Boolean>
    val lastRequest: StateFlow<AppSyncRequest>
    val refreshVersion: StateFlow<Long>
    fun requestFullRefresh(reason: String, reconnectRealtime: Boolean = true)
}

/** Process-wide delegate to the host app's installed [SyncPort]. */
object Sync {
    val isForeground: StateFlow<Boolean> get() = Brand.ports.sync.isForeground
    val lastRequest: StateFlow<AppSyncRequest> get() = Brand.ports.sync.lastRequest
    val refreshVersion: StateFlow<Long> get() = Brand.ports.sync.refreshVersion
    fun requestFullRefresh(reason: String, reconnectRealtime: Boolean = true) =
        Brand.ports.sync.requestFullRefresh(reason, reconnectRealtime)
}
