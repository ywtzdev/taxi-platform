package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.utils.SessionEventGate

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.utils.OrderEventBus
import com.christayza.pickuptaxi.utils.ScheduledReminderAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class StaffCancellationFinanceChoice(val wireValue: String) {
    COMPENSATE_2000("COMPENSATE_2000"),
    DEDUCT_COMMISSIONS("DEDUCT_COMMISSIONS"),
    NO_FEE("NO_FEE")
}

data class StaffCancellationFinancePreview(
    val orderId: String,
    val displayId: String,
    val driverUserId: String,
    val driverName: String,
    val compensationAmount: Int,
    val appCommission: Int,
    val adminCommission: Int,
    val deductionAmount: Int
)

data class StaffCancellationFinanceResult(
    val orderId: String,
    val choice: StaffCancellationFinanceChoice,
    val amount: Int,
    val walletDelta: Int,
    val duplicate: Boolean
)

object StaffOrderCancellationRepository {
    suspend fun preview(orderId: String): StaffCancellationFinancePreview =
        withContext(Dispatchers.IO) {
            val result = V39BusinessApi.call(
                action = "STAFF_CANCEL_FINANCE_PREVIEW",
                payload = JSONObject().put("orderId", orderId)
            )
            StaffCancellationFinancePreview(
                orderId = result.optString("orderId"),
                displayId = result.optString("displayId"),
                driverUserId = result.optString("driverUserId"),
                driverName = result.optString("driverName"),
                compensationAmount = result.optInt("compensationAmount", 2000),
                appCommission = result.optInt("appCommission", 0),
                adminCommission = result.optInt("adminCommission", 0),
                deductionAmount = result.optInt("deductionAmount", 0)
            )
        }

    suspend fun cancel(
        orderId: String,
        choice: StaffCancellationFinanceChoice,
        preview: StaffCancellationFinancePreview?,
        expectedSessionEpoch: String? = SessionEventGate.snapshot()?.epoch
    ): StaffCancellationFinanceResult = withContext(Dispatchers.IO) {
        SessionEventGate.requireCurrent(expectedSessionEpoch)
        require(choice == StaffCancellationFinanceChoice.NO_FEE || preview != null) {
            "Review the current fee before confirming"
        }
        val result = V39BusinessApi.call(
            action = "STAFF_CANCEL_ORDER_WITH_FINANCE",
            expectedSessionEpoch = expectedSessionEpoch,
            payload = JSONObject()
                .put("orderId", orderId)
                .put("financeChoice", choice.wireValue)
                .put("operationKey", "staff-cancel-finance:$orderId")
                .apply {
                    if (choice != StaffCancellationFinanceChoice.NO_FEE && preview != null) {
                        put("expectedAppCommission", preview.appCommission)
                        put("expectedAdminCommission", preview.adminCommission)
                    }
                }
        )
        val appliedChoice = runCatching {
            StaffCancellationFinanceChoice.valueOf(result.optString("choice"))
        }.getOrDefault(choice)

        // The backend commit is already complete here. Local audio/sync cleanup
        // is best-effort and must never turn a committed operation into a UI failure.
        runCatching { ScheduledReminderAudio.cancelOrder(orderId) }
        runCatching { OrderEventBus.triggerOrderSync(orderId, "LOCAL_STAFF_FINANCE_CANCELLED") }

        StaffCancellationFinanceResult(
            orderId = result.optString("orderId", orderId),
            choice = appliedChoice,
            amount = result.optInt("amount", 0),
            walletDelta = result.optInt("walletDelta", 0),
            duplicate = result.optBoolean("duplicate", false)
        )
    }
}
