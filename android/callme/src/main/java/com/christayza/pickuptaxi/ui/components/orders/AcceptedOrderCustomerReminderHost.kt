package com.christayza.pickuptaxi.ui.components.orders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.utils.CustomerContactReminderState
import com.christayza.pickuptaxi.utils.GlobalChatListener
import com.christayza.pickuptaxi.utils.PrivateChatSystemEventCoordinator
import com.christayza.pickuptaxi.utils.triggerSystemNotificationAndWakeLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CUSTOMER_CONTACT_REMINDER_TEXT = "Customer နှင့် ချိတ်ဆက်ပေးရန် လိုအပ်ပါသည်"

@Composable
fun AcceptedOrderCustomerReminderHost(currentPhone: String, orders: List<RideOrder>) {
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val jobs = remember { mutableMapOf<String, Job>() }
    val phone = currentPhone.trim()
    val activeOrders = remember(orders, phone) {
        orders.asSequence()
            .filter { !it.isManualTrip }
            .filter { it.status.trim().equals("accepted", ignoreCase = true) }
            .filter { phone.isNotBlank() && it.acceptedBy.trim() == phone }
            .filter { it.customerPhone.isNotBlank() }
            .filter { it.id.isNotBlank() }
            .associateBy { it.id }
    }
    val activeIds = activeOrders.keys

    LaunchedEffect(activeIds) {
        jobs.keys.toList().filterNot(activeIds::contains).forEach { id ->
            jobs.remove(id)?.cancel()
            CustomerContactReminderState.clear(context, id)
        }
        activeOrders.forEach { (id, order) ->
            if (CustomerContactReminderState.wasContacted(context, id) ||
                CustomerContactReminderState.wasReminded(context, id) ||
                jobs[id]?.isActive == true) return@forEach
            val remaining = CustomerContactReminderState.remainingMs(context, id)
            jobs[id] = scope.launch {
                delay(remaining)
                if (!CustomerContactReminderState.wasContacted(context, id) &&
                    !CustomerContactReminderState.wasReminded(context, id)) {
                    // Durable Private Chat row. Existing coordinator is idempotent by order+event.
                    PrivateChatSystemEventCoordinator.enqueueCustomerContactReminder(
                        orderId = id,
                        driverUserId = order.acceptedById,
                        driverPhone = phone,
                        driverName = order.acceptedByName.ifBlank { "Driver" }
                    )
                    // Same existing top banner host.
                    GlobalChatListener.showNormalOrderBanner(
                        CUSTOMER_CONTACT_REMINDER_TEXT,
                        playSound = false
                    )
                    // Driver-local high-priority Android notification.
                    triggerSystemNotificationAndWakeLock(
                        context,
                        "Call Me Taxi",
                        CUSTOMER_CONTACT_REMINDER_TEXT
                    )
                    CustomerContactReminderState.markReminded(context, id)
                }
                jobs.remove(id)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
        }
    }
}
