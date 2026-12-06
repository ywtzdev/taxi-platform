package com.chris.mingalarpar.ui.components.orders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.chris.mingalarpar.utils.AppSyncCoordinator
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object OrderAlertPolicy {
    const val TTL_MS: Long = 120_000L
    fun expiresAt(order: RideOrder): Long = if (order.alertExpiresAt > 0L) order.alertExpiresAt else order.timestamp + TTL_MS
    fun isOpen(order: RideOrder, now: Long = com.chris.mingalarpar.utils.ServerClock.now()): Boolean =
        order.status == "pending" && !order.iceOrder && expiresAt(order) > now
    fun key(order: RideOrder): String = "${order.id}:${order.alertRevision}"
}

object ScheduledOrderDraftState {
    val enabled = mutableStateOf(false)
    val scheduledAt = mutableStateOf(0L)
    fun reset() { enabled.value = false; scheduledAt.value = 0L }
}

private fun fmt(epoch: Long): String = if (epoch <= 0L) "Date / Time ရွေးပါ" else
    SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(epoch))

@Composable
fun ScheduledOrderControls() {
    val context = LocalContext.current
    val enabled = ScheduledOrderDraftState.enabled.value
    val selected = ScheduledOrderDraftState.scheduledAt.value
    Column(modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = enabled, onCheckedChange = {
                ScheduledOrderDraftState.enabled.value = it
                if (!it) ScheduledOrderDraftState.scheduledAt.value = 0L
            })
            Text(com.chris.mingalarpar.utils.AppText.t("Scheduled order", "ကြိုတင် အော်ဒါ"), fontWeight = FontWeight.Bold)
        }
        if (enabled) {
            OutlinedButton(onClick = {
                val base = Calendar.getInstance()
                if (selected > System.currentTimeMillis()) base.timeInMillis = selected
                DatePickerDialog(context, { _, y, m, d ->
                    val chosen = Calendar.getInstance().apply {
                        set(Calendar.YEAR, y); set(Calendar.MONTH, m); set(Calendar.DAY_OF_MONTH, d)
                    }
                    TimePickerDialog(context, { _, h, min ->
                        chosen.set(Calendar.HOUR_OF_DAY, h); chosen.set(Calendar.MINUTE, min)
                        chosen.set(Calendar.SECOND, 0); chosen.set(Calendar.MILLISECOND, 0)
                        ScheduledOrderDraftState.scheduledAt.value = chosen.timeInMillis
                    }, base.get(Calendar.HOUR_OF_DAY), base.get(Calendar.MINUTE), false).show()
                }, base.get(Calendar.YEAR), base.get(Calendar.MONTH), base.get(Calendar.DAY_OF_MONTH)).show()
            },
                shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape) { Text(fmt(selected)) }
            if (selected in 1..System.currentTimeMillis()) {
                Text(com.chris.mingalarpar.utils.AppText.t("Select a future date and time.", "အနာဂတ် ရက်စွဲ / အချိန်ကို ရွေးပါ။"), color = com.chris.mingalarpar.ui.theme.MPBrand.Danger, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun ScheduledOrderBadge(order: RideOrder) {
    if (!order.isScheduled) return
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEDE7F6)),
    shape = com.chris.mingalarpar.ui.theme.MPBrand.CardShape) {
        Text(
            text = "⏰ ကြိုတင် Order • ${fmt(order.scheduledAt)}",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            color = Color(0xFF5E35B1), fontWeight = FontWeight.Bold, fontSize = 12.sp
        )
    }
}

@Composable
fun CreatorOrderLifecyclePanel(order: RideOrder) {
    if (order.status != "pending" || order.iceOrder) {
        if (order.isScheduled) ScheduledOrderBadge(order)
        return
    }
    val context = LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
        if (order.isScheduled) ScheduledOrderBadge(order)
        // The creator lock control and lock status are intentionally absent.

        if (order.isLocked == true) {
            androidx.compose.material3.Text(
                "🔒 Lock ထားပါသည် — Unlock မလုပ်မချင်း Repeat/Accept မလုပ်နိုင်ပါ။",
                color = com.chris.mingalarpar.ui.theme.MPBrand.Red,
                fontSize = 12.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        }
        CreatorOrderLockButton(order)
        androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(6.dp))
        val remindBusy = androidx.compose.runtime.remember(order.id) { mutableStateOf(false) }
        OutlinedButton(
            enabled = !order.isLocked && !remindBusy.value,
            onClick = {
                if (remindBusy.value) return@OutlinedButton
                remindBusy.value = true
                scope.launch {
                    try {
                        runCatching { V39BusinessApi.call("RE_ALERT_ORDER", JSONObject().put("orderId", order.id)) }
                            .onSuccess {
                                Toast.makeText(context, com.chris.mingalarpar.utils.AppText.t("This order will be reminded again for 2 minutes.", "ဤအော်ဒါကို ၂ မိနစ် ပြန်သတိပေးနေပါသည်။"), Toast.LENGTH_SHORT).show()
                                AppSyncCoordinator.requestOrderRefresh(order.id, "CREATOR_RE_ALERT")
                            }
                            .onFailure { Toast.makeText(context, it.message ?: com.chris.mingalarpar.utils.AppText.t("Unable to send the reminder.", "ပြန်သတိပေးမှု မအောင်မြင်ပါ။"), Toast.LENGTH_LONG).show() }
                    } finally {
                        remindBusy.value = false
                    }
                }
            },
            shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
        ) {
            Text(
                if (remindBusy.value) com.chris.mingalarpar.utils.AppText.t("Sending reminder...", "ပြန်သတိပေးနေသည်…")
                else com.chris.mingalarpar.utils.AppText.t("🔔 Remind again", "🔔 ပြန်သတိပေး")
            )
        }
    
    }
}

@androidx.compose.runtime.Composable
private fun CreatorOrderLockButton(order: com.taxi.core.models.RideOrder) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()

    // Avoid delegated MutableState here so this helper does not depend on
    // Compose getValue/setValue delegate imports in the host source file.
    val busyState = androidx.compose.runtime.remember(order.id, order.isLocked) {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val currentlyLocked = order.isLocked == true

    androidx.compose.material3.OutlinedButton(
        enabled = !busyState.value,
        onClick = {
            if (busyState.value) return@OutlinedButton
            busyState.value = true
            scope.launch {
                runCatching {
                    com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                        "SET_ORDER_LOCK",
                        org.json.JSONObject()
                            .put("orderId", order.id)
                            .put("locked", !currentlyLocked)
                    )
                }.onSuccess {
                    android.widget.Toast.makeText(
                        context,
                        if (currentlyLocked) "Order Unlock လုပ်ပြီးပါပြီ။" else "Order Lock လုပ်ပြီးပါပြီ။",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }.onFailure { error ->
                    android.widget.Toast.makeText(
                        context,
                        error.message ?: "Lock/Unlock မအောင်မြင်ပါ။",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
                busyState.value = false
            }
        },
        shape = com.chris.mingalarpar.ui.theme.MPBrand.ButtonShape
    ) {
        androidx.compose.material3.Text(
            if (busyState.value) "လုပ်ဆောင်နေသည်…"
            else if (currentlyLocked) "🔓 Unlock"
            else "🔒 Lock"
        )
    }
}
