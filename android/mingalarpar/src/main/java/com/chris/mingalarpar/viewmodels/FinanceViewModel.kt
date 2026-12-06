package com.chris.mingalarpar.viewmodels

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chris.mingalarpar.repository.FinanceRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.taxi.core.models.TopUpRecord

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

    private val _depositHistory = MutableStateFlow<List<TopUpRecord>>(emptyList())
    val depositHistory: StateFlow<List<TopUpRecord>> = _depositHistory.asStateFlow()

    private val _depositHistoryLoading = MutableStateFlow(false)
    val depositHistoryLoading: StateFlow<Boolean> = _depositHistoryLoading.asStateFlow()

    fun resetState() {
        _uiState.value = FinanceUIState.Idle
    }

    fun submitDeposit(userId: String, phone: String, amount: Int, driverName: String, slipBitmap: Bitmap, accountRole: String = "Driver") {
        if (userId.isBlank() || phone.isBlank()) {
            _uiState.value = FinanceUIState.Error(
                "အကောင့် ID / ဖုန်းနံပါတ် မပြည့်စုံသေးပါ။ App ကိုပြန်ဝင်ပြီးမှ ငွေသွင်းပါ။"
            )
            return
        }

        if (userId.trim().isBlank() || phone.trim().isBlank()) {
            _uiState.value = FinanceUIState.Error("အကောင့် ID မပြည့်စုံသဖြင့် ငွေသွင်းတောင်းဆိုမှုကို မပို့ပါ။")
            return
        }
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _uiState.value = FinanceUIState.Loading
            val result = FinanceRepository.submitBankDeposit(userId, phone, amount, driverName, slipBitmap, accountRole)
            result.onSuccess {
                _uiState.value = FinanceUIState.Success(it)
            }.onFailure {
                _uiState.value = FinanceUIState.Error(it.message ?: "အမှားအယွင်းဖြစ်ပေါ်နေပါသည်")
            }
        }
    }

    fun applyRedeemCode(code: String, userPhone: String, userId: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _uiState.value = FinanceUIState.Loading
            val result = FinanceRepository.applyRedeemCode(code, userPhone, userId)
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

    fun loadDepositHistory(userId: String, userPhone: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _depositHistoryLoading.value = true
            runCatching {
                FinanceRepository.fetchDepositHistory(userId, userPhone)
            }.onSuccess {
                _depositHistory.value = it
            }
            _depositHistoryLoading.value = false
        }
    }

    fun loadRedeemHistory(userPhone: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            val history = FinanceRepository.fetchRedeemHistory(userPhone)
            _redeemHistory.value = history
        }
    }
}