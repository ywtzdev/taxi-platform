package com.chris.mingalarpar.core.backend

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.chris.mingalarpar.ui.screens.driver.dispatch.SmartDispatchOfferStore
import com.chris.mingalarpar.utils.AppRealtimeHub
import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.*

/** Private wake-up only: the existing Mingalarpar DISPATCH_MY_OFFERS remains authoritative. */
@Composable
fun DispatchOfferRealtimeEffect(userId:String, offline:Boolean) {
    val context=LocalContext.current.applicationContext
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    DisposableEffect(epoch,userId,offline) {
        val owner=SessionEventGate.snapshot()
        if(offline||owner==null||owner.userId!=userId||epoch.isBlank())return@DisposableEffect onDispose{}
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)
        val pending=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val channel="databases.${AppwriteClient.DATABASE_ID}.collections.DispatchOffer.documents"
        val subscription=AppRealtimeHub.subscribe(channel) {event->
            val data=event.payload as? Map<*,*> ?: return@subscribe
            if(data["userId"]!=owner.userId||!SessionEventGate.isCurrent(owner.epoch))return@subscribe
            val id=data["orderId"]?.toString().orEmpty()
            val status=data["status"]?.toString().orEmpty().uppercase()
            if(status !in setOf("OFFERED","CLAIMED")) {
                SmartDispatchOfferStore.revoke(context,id)
                return@subscribe
            }
            if(id.isBlank()||id.length>128||!pending.add(id))return@subscribe
            scope.launch {
                try {
                    if(SessionEventGate.isCurrent(owner.epoch)) {
                        SmartDispatchOfferStore.refreshFromBackend(context,listOf(id))
                        com.chris.mingalarpar.utils.AppSyncCoordinator.requestOrderRefresh(id, "RT_DISPATCH_OFFER")
                    }
                } finally {pending.remove(id)}
            }
        }
        onDispose{subscription.close();scope.cancel()}
    }
}
