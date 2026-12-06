package com.christayza.pickuptaxi.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

enum class MyDepositStatus {
    PENDING,
    APPROVED,
    REJECTED
}

data class MyDepositRecord(
    val id: String,
    val amount: Int,
    val paymentMethod: String,
    val status: MyDepositStatus,
    val timestamp: Long
)

data class MyFinanceOverview(
    val cashWallet: Int,
    val driverWallet: Int,
    val deposits: List<MyDepositRecord>
)

data class MyFinanceOverviewUiState(
    val overview: MyFinanceOverview? = null,
    val isLoading: Boolean = false,
    val error: String? = null
)

class MyFinanceOverviewViewModel : ViewModel() {
    private val _state = MutableStateFlow(MyFinanceOverviewUiState())
    val state: StateFlow<MyFinanceOverviewUiState> = _state.asStateFlow()

    private var generation = 0L

    fun refresh() {
        val request = ++generation
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, error = null)
            runCatching {
                V39BusinessApi.call(
                    action = "MY_FINANCE_OVERVIEW",
                    payload = JSONObject().put("limit", 250)
                ).toOverview()
            }.onSuccess { overview ->
                if (request == generation) {
                    _state.value = MyFinanceOverviewUiState(
                        overview = overview,
                        isLoading = false,
                        error = null
                    )
                }
            }.onFailure { error ->
                if (request == generation) {
                    _state.value = _state.value.copy(
                        isLoading = false,
                        error = error.message ?: "ငွေကြေးအချက်အလက်ကို ဖတ်မရပါ"
                    )
                }
            }
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }
}

private fun JSONObject.toOverview(): MyFinanceOverview = MyFinanceOverview(
    cashWallet = optInt("cashWallet", 0).coerceAtLeast(0),
    driverWallet = optInt("driverWallet", 0).coerceAtLeast(0),
    deposits = optJSONArray("deposits").objects().map { row ->
        MyDepositRecord(
            id = row.optString("\$id").ifBlank { row.optString("id") },
            amount = row.optInt("amount", 0),
            paymentMethod = row.optString("paymentMethod").ifBlank { "KBZPay" },
            status = when (row.optString("status").uppercase()) {
                "APPROVED", "COMPLETED", "COMPLETE" -> MyDepositStatus.APPROVED
                "REJECTED", "REJECT", "CANCELLED", "CANCELED" -> MyDepositStatus.REJECTED
                else -> MyDepositStatus.PENDING
            },
            timestamp = row.optLong("timestamp", 0L)
        )
    }
)

private fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return buildList {
        for (index in 0 until length()) optJSONObject(index)?.let(::add)
    }
}
