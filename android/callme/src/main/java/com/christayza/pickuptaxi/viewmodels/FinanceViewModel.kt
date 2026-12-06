package com.christayza.pickuptaxi.viewmodels

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.christayza.pickuptaxi.repository.FinanceRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed class FinanceUIState {
    object Idle : FinanceUIState()
    object Loading : FinanceUIState()
    data class Success(val message: String, val generatedCode: String? = null) : FinanceUIState()
    data class Error(val message: String) : FinanceUIState()
}

class FinanceViewModel : ViewModel() {
    private val _uiState = MutableStateFlow<FinanceUIState>(FinanceUIState.Idle)
    val uiState: StateFlow<FinanceUIState> = _uiState.asStateFlow()

    private val _redeemHistory = MutableStateFlow<List<Map<String, Any>>>(emptyList())
    val redeemHistory: StateFlow<List<Map<String, Any>>> = _redeemHistory.asStateFlow()

    fun resetState() {
        _uiState.value = FinanceUIState.Idle
    }

    fun submitDeposit(userId: String, phone: String, amount: Int, driverName: String, slipBitmap: Bitmap, accountRole: String = "Driver") {
        if (userId.isBlank() || phone.isBlank()) {
            _uiState.value = FinanceUIState.Error(
                "အကောင့်အချက်အလက် မပြည့်စုံသေးပါ။ ပြန်ဝင်ပြီးမှ ငွေသွင်းပါ။"
            )
            return
        }
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _uiState.value = FinanceUIState.Loading
            val result = FinanceRepository.submitBankDeposit(
                userId, phone, amount, driverName, slipBitmap, accountRole
            ) // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — ROLE_AWARE_FINANCE_VM
            result.onSuccess {
                _uiState.value = FinanceUIState.Success(it)
            }.onFailure {
                _uiState.value = FinanceUIState.Error(it.message ?: "အမှားအယွင်းဖြစ်ပေါ်နေပါသည်")
            }
        }
    }

    fun applyRedeemCode(code: String, userPhone: String, userId: String, accountRole: String = "Driver") {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _uiState.value = FinanceUIState.Loading
            val result = if (accountRole.equals("Customer", ignoreCase = true)) {
                runCatching {
                    val response = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        "CUSTOMER_WALLET_REDEEM_CODE",
                        org.json.JSONObject()
                            .put("code", code.trim().uppercase())
                            .put(
                                "operationKey",
                                com.christayza.pickuptaxi.core.backend.V39BusinessApi.operationKey("customer-wallet-redeem")
                            )
                    )
                    "${response.optInt("amount", 0)} Ks Wallet ထဲ ထည့်ပြီးပါပြီ"
                }
            } else {
                FinanceRepository.applyRedeemCode(code, userPhone, userId)
            } // CALLMETAXI_CUSTOMER_CONTRACT_ROOTFIX_V2_LOCAL_V1 — canonical Customer redeem
            result.onSuccess {
                _uiState.value = FinanceUIState.Success(it)
            }.onFailure {
                _uiState.value = FinanceUIState.Error(it.message ?: "Code မှားယွင်းနေပါသည်")
            }
        }
    }

    fun generateRedeemCode(amount: Int, userPhone: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _uiState.value = FinanceUIState.Loading
            val result = FinanceRepository.generateRedeemCode(amount, userPhone)
            result.onSuccess {
                _uiState.value = FinanceUIState.Success("Redeem Code ထုတ်လုပ်ပြီးပါပြီ", generatedCode = it)
                loadRedeemHistory(userPhone)
            }.onFailure {
                _uiState.value = FinanceUIState.Error(it.message ?: "ထုတ်လုပ်မှု မအောင်မြင်ပါ")
            }
        }
    }

    fun loadRedeemHistory(userPhone: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            val history = FinanceRepository.fetchRedeemHistory(userPhone)
            _redeemHistory.value = history
        }
    }
}