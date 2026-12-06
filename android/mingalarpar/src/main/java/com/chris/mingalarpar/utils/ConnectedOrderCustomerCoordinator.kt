package com.chris.mingalarpar.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.taxi.core.backend.V39BackendException
import com.chris.mingalarpar.core.backend.V39BusinessApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 *
 * Server lock success precedes the deterministic private-chat event and dialer.
 * For an already-departed current order, the server deliberately returns success
 * without re-acquiring connectedOrderId; the phone call remains usable.
 */
object ConnectedOrderCustomerCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard)

    fun connectAndDial(
        context: Context,
        orderId: String,
        customerPhone: String,
        driverUserId: String,
        driverPhone: String,
        driverName: String
    ) {
        val appContext = context.applicationContext
        val normalizedOrderId = orderId.trim()
        val normalizedCustomerPhone = customerPhone.trim()
        if (normalizedOrderId.isBlank() || normalizedCustomerPhone.isBlank()) {
            Toast.makeText(appContext, "Customer phone number မရှိပါ။", Toast.LENGTH_SHORT).show()
            return
        }

        scope.launch {
            try {
                V39BusinessApi.call(
                    action = "CONNECT_ORDER_CUSTOMER",
                    payload = JSONObject().put("orderId", normalizedOrderId)
                )

                PrivateChatSystemEventCoordinator.enqueueCustomerContacting(
                    orderId = normalizedOrderId,
                    driverUserId = driverUserId.trim(),
                    driverPhone = driverPhone.trim(),
                    driverName = driverName.trim().ifBlank { "Driver" }
                )

                withContext(Dispatchers.Main.immediate) {
                    val dial = Intent(
                        Intent.ACTION_DIAL,
                        Uri.parse("tel:${Uri.encode(normalizedCustomerPhone)}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { appContext.startActivity(dial) }
                        .onFailure {
                            Toast.makeText(appContext, "Phone app ဖွင့်မရပါ။", Toast.LENGTH_SHORT).show()
                        }
                }
            } catch (t: Throwable) {
                val message = when ((t as? V39BackendException)?.code) {
                    "CONNECTED_ORDER_CONFLICT" ->
                        "အခြား App Order တစ်ခုကို Customer နှင့် ချိတ်ဆက်ထားပြီးဖြစ်ပါသည်။"
                    "CONNECTED_ORDER_STATE_INVALID" ->
                        "ဒီ Order ကို Customer နှင့် ချိတ်ဆက်နိုင်သည့်အခြေအနေ မဟုတ်တော့ပါ။"
                    "CONNECTED_ORDER_STATE_CHANGED" ->
                        "Order အခြေအနေပြောင်းသွားပါသည်။ ထပ်မံကြိုးစားပါ။"
                    "ORDER_DRIVER_MISMATCH" ->
                        "ဒီ Order သည် သင့်လက်ခံထားသော Order မဟုတ်ပါ။"
                    "LOW_ORDER_WALLET_1500" ->
                        "Customer ချိတ်ဆက်ရန် ငွေလက်ကျန် အနည်းဆုံး ၁၅၀၀ ကျပ် လိုအပ်ပါသည်။"
                    "LOW_ORDER_WALLET_3000", "LOW_DRIVER_WALLET_2000" ->
                        "ငွေလက်ကျန် ၃၀၀၀ ကျပ်အောက် ဖြစ်နေသဖြင့် ငွေထပ်မံဖြည့်သွင်းပေးပါ။"
                    else -> t.message?.takeIf { it.isNotBlank() }
                        ?: "Customer နှင့် ချိတ်ဆက်မှု မအောင်မြင်ပါ။"
                }
                withContext(Dispatchers.Main.immediate) {
                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
