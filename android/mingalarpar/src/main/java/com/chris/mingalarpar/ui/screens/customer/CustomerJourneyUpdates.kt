package com.chris.mingalarpar.ui.screens.customer

import androidx.compose.runtime.*
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppSyncCoordinator
import com.chris.mingalarpar.utils.AppwriteClient
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/**
 *
 * Low-data Customer invalidation:
 * - no collection-wide UserAccount / TopUpRecord / Wallet / RideOrder / TripRecord / ChatMessage listeners;
 * - exact RideOrder document channels only for currently active Customer orders;
 * - subscriptions exist only while the app is foreground;
 * - a bounded 60-second repair read remains only while a trip/deposit is actively changing.
 *
 * This keeps lifecycle correctness without making every Customer phone receive unrelated project events.
 */
@Composable
internal fun CustomerJourneyUpdates(
    userId: String,
    @Suppress("UNUSED_PARAMETER") phone: String,
    orderIds: Set<String> = emptySet(),
    repairActive: Boolean,
    onRefresh: suspend () -> Unit
) {
    val foreground by AppSyncCoordinator.isForeground.collectAsState()
    val refresh by rememberUpdatedState(onRefresh)
    val trackedOrderIds = remember(orderIds) {
        orderIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8) // hard bound; normal Customer flow has only one active order.
            .toSet()
    }
    val signals = remember(userId) { Channel<Unit>(Channel.CONFLATED) }

    // Initial foreground refresh plus coalesced realtime/repair invalidations.
    LaunchedEffect(signals, foreground) {
        if (!foreground || userId.isBlank()) return@LaunchedEffect
        signals.trySend(Unit)
        for (ignored in signals) {
            delay(250L)
            while (signals.tryReceive().isSuccess) { /* coalesce a burst */ }
            refresh()
        }
    }

    // Only active lifecycle/pending-wallet screens use a tiny repair poll.
    LaunchedEffect(foreground, repairActive, userId) {
        if (!foreground || !repairActive || userId.isBlank()) return@LaunchedEffect
        while (true) {
            delay(60_000L)
            signals.trySend(Unit)
        }
    }

    DisposableEffect(signals) { onDispose { signals.close() } }

    // Exact document subscriptions are detached whenever the app leaves foreground.
    DisposableEffect(userId, trackedOrderIds, foreground, signals) {
        if (!foreground || userId.isBlank() || trackedOrderIds.isEmpty()) {
            onDispose { }
        } else {
            val subscriptions = trackedOrderIds.mapNotNull { orderId ->
                runCatching {
                    AppRealtimeHub.subscribe(
                        "databases.${AppwriteClient.DATABASE_ID}.collections.${AppwriteClient.COL_ORDERS}.documents.$orderId"
                    ) {
                        signals.trySend(Unit)
                    }
                }.getOrNull()
            }
            onDispose {
                subscriptions.forEach { runCatching { it.close() } }
            }
        }
    }
}
