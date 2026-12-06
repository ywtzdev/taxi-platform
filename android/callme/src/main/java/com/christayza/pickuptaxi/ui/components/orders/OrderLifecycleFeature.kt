package com.christayza.pickuptaxi.ui.components.orders

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.christayza.pickuptaxi.utils.AppSyncCoordinator
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object OrderAlertPolicy {
    const val TTL_MS: Long = 120_000L
    fun expiresAt(order: RideOrder): Long = if (order.alertExpiresAt > 0L) order.alertExpiresAt else order.timestamp + TTL_MS
    fun isOpen(order: RideOrder, now: Long = com.christayza.pickuptaxi.utils.ServerClock.now()): Boolean =
        order.status == "pending" && !order.iceOrder && expiresAt(order) > now
    fun key(order: RideOrder): String = "${order.id}:${order.alertRevision}"
    fun ignoreKey(order: RideOrder): String = key(order)
    fun isIgnored(ignoredKeys: Collection<String>, order: RideOrder): Boolean = ignoreKey(order) in ignoredKeys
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
            Text("ကြိုတင် Order", fontWeight = FontWeight.Bold)
        }
        if (enabled) {
            OutlinedButton(onClick = {
                val base = Calendar.getInstance()
                if (selected > com.christayza.pickuptaxi.utils.ServerClock.now()) base.timeInMillis = selected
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
            }) { Text(fmt(selected)) }
            if (selected in 1..com.christayza.pickuptaxi.utils.ServerClock.now()) {
                Text("အနာဂတ် Date / Time ကိုရွေးပါ။", color = Color.Red, fontSize = 12.sp)
            }
        }
    }
}

@Composable
fun ScheduledOrderBadge(order: RideOrder) {
    if (!order.isScheduled) return
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEDE7F6))) {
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
    var busy by remember(order.id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
        if (order.isScheduled) ScheduledOrderBadge(order)
        if (order.isLocked) Text("🔒 Lock ထားပါသည် — Unlock မလုပ်မချင်း လက်ခံ၍မရပါ။", color = Color(0xFFC62828), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    if (busy) return@Button
                    busy = true
                    scope.launch {
                        try {
                            runCatching {
                                V39BusinessApi.call("SET_ORDER_LOCK", JSONObject().put("orderId", order.id).put("locked", !order.isLocked))
                            }.onSuccess {
                                Toast.makeText(context, if (order.isLocked) "Order Unlock လုပ်ပြီးပါပြီ။" else "Order Lock လုပ်ပြီးပါပြီ။", Toast.LENGTH_SHORT).show()
                                AppSyncCoordinator.requestOrderRefresh(order.id, "CREATOR_LOCK")
                            }.onFailure { Toast.makeText(context, it.message ?: "Lock/Unlock မအောင်မြင်ပါ။", Toast.LENGTH_LONG).show() }
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "လုပ်ဆောင်နေသည်…" else if (order.isLocked) "🔓 Unlock" else "🔒 Lock") }
            // This panel already exits for non-pending/ice orders.
            // Existing !order.isLocked UI gate and V39 creator authority stay intact.

            OutlinedButton(
                enabled = !busy && !order.isLocked,
                onClick = {
                    if (busy) return@OutlinedButton
                    busy = true
                    scope.launch {
                        try {
                            runCatching { V39BusinessApi.call("RE_ALERT_ORDER", JSONObject().put("orderId", order.id)) }
                                .onSuccess {
                                    Toast.makeText(context, "ဒီ Order ကို ၂ မိနစ် ပြန်သတိပေးနေပါပြီ။", Toast.LENGTH_SHORT).show()
                                    AppSyncCoordinator.requestOrderRefresh(order.id, "CREATOR_RE_ALERT")
                                }
                                .onFailure { Toast.makeText(context, it.message ?: "ပြန်သတိပေးမှု မအောင်မြင်ပါ။", Toast.LENGTH_LONG).show() }
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "လုပ်ဆောင်နေသည်…" else "🔁 Repeat") }
        }
    }
}
