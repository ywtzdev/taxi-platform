package com.christayza.pickuptaxi.core.backend

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.christayza.pickuptaxi.ui.screens.driver.dispatch.SmartDispatchOfferStore
import com.christayza.pickuptaxi.utils.AppRealtimeHub
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Private wake-up for Call Me Smart Dispatch offers (parity with Mingalarpar).
 * DISPATCH_MY_OFFERS remains authoritative; this only eliminates the 5-10s poll lag
 * when a fresh login misses or delays its first FCM push.
 */
@Composable
fun DispatchOfferRealtimeEffect(userId: String, offline: Boolean) {
    val context = LocalContext.current.applicationContext
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    DisposableEffect(epoch, userId, offline) {
        val owner = SessionEventGate.snapshot()
        if (offline || owner == null || owner.userId != userId || epoch.isBlank()) {
            return@DisposableEffect onDispose {}
        }
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate +
                com.taxi.core.core.concurrency.AppCoroutineScopes.guard
        )
        val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val channel = "databases.${AppwriteClient.DATABASE_ID}.collections.DispatchOffer.documents"
        val subscription = AppRealtimeHub.subscribe(channel) { event ->
            val data = event.payload as? Map<*, *> ?: return@subscribe
            if (data["userId"]?.toString() != owner.userId || !SessionEventGate.isCurrent(owner.epoch)) {
                return@subscribe
            }
            val id = data["orderId"]?.toString().orEmpty()
            if (id.isBlank() || id.length > 128) return@subscribe
            val status = data["status"]?.toString().orEmpty().uppercase()
            if (!pending.add(id)) return@subscribe
            scope.launch {
                try {
                    if (!SessionEventGate.isCurrent(owner.epoch)) return@launch
                    SmartDispatchOfferStore.refreshFromBackend(context, listOf(id))
                    if (status in setOf("OFFERED", "CLAIMED") && SessionEventGate.isCurrent(owner.epoch)) {
                        AppSyncCoordinator.requestOrderRefresh(id, "RT_DISPATCH_OFFER")
                    }
                } finally {
                    pending.remove(id)
                }
            }
        }
        onDispose {
            subscription.close()
            scope.cancel()
        }
    }
}
