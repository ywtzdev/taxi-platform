package com.christayza.pickuptaxi.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.taxi.core.feature.finance.domain.AdminCommissionDashboard
import com.taxi.core.feature.finance.domain.CashWithdrawalDraft
import com.taxi.core.feature.finance.domain.CashWithdrawalRequest
import com.christayza.pickuptaxi.repository.FinanceV2RepositoryProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FinanceV2UiState(
    val cashWithdrawals: List<CashWithdrawalRequest> = emptyList(),
    val adminCommission: AdminCommissionDashboard = AdminCommissionDashboard(),
    val isLoading: Boolean = false,
    val message: String? = null,
    val error: String? = null
)

class FinanceV2ViewModel : ViewModel() {
    private val _state = MutableStateFlow(FinanceV2UiState())
    val state: StateFlow<FinanceV2UiState> = _state.asStateFlow()

    fun refresh(cashWithdrawalEnabled: Boolean, adminCommissionEnabled: Boolean) {
        if (!cashWithdrawalEnabled && !adminCommissionEnabled) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, error = null)
            var next = _state.value
            if (cashWithdrawalEnabled) {
                FinanceV2RepositoryProvider.current().loadCashWithdrawals()
                    .onSuccess { next = next.copy(cashWithdrawals = it) }
                    .onFailure { next = next.copy(error = it.message ?: "ငွေထုတ် Request များဖတ်မရပါ") }
            }
            if (adminCommissionEnabled) {
                FinanceV2RepositoryProvider.current().loadAdminCommission()
                    .onSuccess { next = next.copy(adminCommission = it) }
                    .onFailure { next = next.copy(error = it.message ?: "Admin Commission ဖတ်မရပါ") }
            }
            _state.value = next.copy(isLoading = false)
        }
    }

    fun submitCashWithdrawal(draft: CashWithdrawalDraft) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, message = null, error = null)
            FinanceV2RepositoryProvider.current().submitCashWithdrawal(draft)
                .onSuccess { message ->
                    _state.value = _state.value.copy(isLoading = false, message = message)
                    refresh(cashWithdrawalEnabled = true, adminCommissionEnabled = false)
                }
                .onFailure { error ->
                    _state.value = _state.value.copy(isLoading = false, error = error.message)
                }
        }
    }

    fun reviewCashWithdrawal(
        requestId: String,
        approve: Boolean,
        payoutAttachment: String,
        reviewerUserId: String,
        reviewerName: String
    ) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, message = null, error = null)
            FinanceV2RepositoryProvider.current().reviewCashWithdrawal(
                requestId = requestId,
                approve = approve,
                payoutAttachment = payoutAttachment,
                reviewerUserId = reviewerUserId,
                reviewerName = reviewerName
            ).onSuccess { message ->
                _state.value = _state.value.copy(isLoading = false, message = message)
                refresh(cashWithdrawalEnabled = true, adminCommissionEnabled = false)
            }.onFailure { error ->
                _state.value = _state.value.copy(isLoading = false, error = error.message)
            }
        }
    }

    fun requestAdminCommissionClear(amount: Int, requesterUserId: String, requesterName: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, message = null, error = null)
            FinanceV2RepositoryProvider.current().requestAdminCommissionClear(
                amount = amount,
                requesterUserId = requesterUserId,
                requesterName = requesterName
            ).onSuccess { message ->
                _state.value = _state.value.copy(isLoading = false, message = message)
                refresh(cashWithdrawalEnabled = false, adminCommissionEnabled = true)
            }.onFailure { error ->
                _state.value = _state.value.copy(isLoading = false, error = error.message)
            }
        }
    }

    fun approveAdminCommissionClear(requestId: String, adminUserId: String, adminName: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            _state.value = _state.value.copy(isLoading = true, message = null, error = null)
            FinanceV2RepositoryProvider.current().approveAdminCommissionClear(
                requestId = requestId,
                adminUserId = adminUserId,
                adminName = adminName
            ).onSuccess { message ->
                _state.value = _state.value.copy(isLoading = false, message = message)
                refresh(cashWithdrawalEnabled = false, adminCommissionEnabled = true)
            }.onFailure { error ->
                _state.value = _state.value.copy(isLoading = false, error = error.message)
            }
        }
    }

    fun consumeFeedback() {
        _state.value = _state.value.copy(message = null, error = null)
    }
}
