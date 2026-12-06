package com.chris.mingalarpar.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chris.mingalarpar.feature.orders.domain.AcceptOrderCommand
import com.chris.mingalarpar.feature.orders.domain.OrderLifecycleUseCase
import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.repository.OrderNotificationRepository
import com.chris.mingalarpar.repository.OrderRepository
import com.chris.mingalarpar.repository.TripRepository
import com.chris.mingalarpar.utils.AppSyncCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class OrderViewModel(
    private val orderRepository: OrderRepository = OrderRepository(),
    private val tripRepository: TripRepository = TripRepository(),
    private val orderLifecycle: OrderLifecycleUseCase = OrderLifecycleUseCase(
        mutations = orderRepository,
        notifications = OrderNotificationRepository()
    )
) : ViewModel() {

    private val _allOrders = MutableStateFlow<List<RideOrder>>(emptyList())
    val allOrders: StateFlow<List<RideOrder>> = _allOrders.asStateFlow()

    private val _allTrips = MutableStateFlow<List<TripRecord>>(emptyList())
    val allTrips: StateFlow<List<TripRecord>> = _allTrips.asStateFlow()

    private val _isOfflineMode = MutableStateFlow(false)
    val isOfflineMode: StateFlow<Boolean> = _isOfflineMode.asStateFlow()

    private val _mutedOrderIds = MutableStateFlow<Set<String>>(emptySet())
    val mutedOrderIds: StateFlow<Set<String>> = _mutedOrderIds.asStateFlow()

    private val _busyActionKeys = MutableStateFlow<Set<String>>(emptySet())
    val busyActionKeys: StateFlow<Set<String>> = _busyActionKeys.asStateFlow()

    init {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            while (isActive) {
                try {
                    orderRepository.getOrdersFlow().collect { _allOrders.value = it }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.e("OrderViewModel", "Order flow collection failed; retrying", error)
                    delay(2_000L)
                }
            }
        }
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            tripRepository.getTripsFlow().collect { _allTrips.value = it }
        }
    }

    fun refreshAll(reason: String = "MANUAL_REFRESH") {
        AppSyncCoordinator.requestFullRefresh(reason, reconnectRealtime = true)
    }

    fun toggleOfflineMode(isOffline: Boolean) {
        _isOfflineMode.value = isOffline
    }

    fun muteOrder(orderId: String) {
        _mutedOrderIds.value = _mutedOrderIds.value + orderId
    }

    fun isOrderMuted(orderId: String): Boolean =
        _isOfflineMode.value || orderId in _mutedOrderIds.value

    private fun beginAction(key: String): Boolean {
        var acquired = false
        _busyActionKeys.update { current ->
            if (key in current) current else {
                acquired = true
                current + key
            }
        }
        return acquired
    }

    private fun endAction(key: String) {
        _busyActionKeys.update { it - key }
    }

    fun isActionBusy(key: String): Boolean = key in _busyActionKeys.value

    fun acceptOrder(
        order: RideOrder,
        phone: String,
        userId: String,
        driverName: String,
        carNo: String,
        isBanned: Boolean,
        onResult: (Boolean, String) -> Unit
    ) {
        if (_isOfflineMode.value) {
            onResult(false, "Offline မုဒ်ဖွင့်ထားသဖြင့် Order လက်ခံ၍မရပါ။")
            return
        }
        if (isBanned) {
            onResult(false, "သင်သည် Admin ထံမှ ဒဏ်ရိုက်ခံထားရသဖြင့် Order လက်ခံခွင့်မရှိပါ။")
            return
        }

        val actionKey = "accept:${order.id}"
        if (!beginAction(actionKey)) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                val result = orderLifecycle.accept(
                AcceptOrderCommand(
                    orderId = order.id,
                    driverPhone = phone,
                    driverId = userId,
                    driverName = driverName,
                    carNo = carNo,
                    isBanned = isBanned
                )
            )
                onResult(result.success, result.message ?: if (result.success) "" else "Error")
            } finally {
                endAction(actionKey)
            }
        }
    }

    fun freezeAndRemoveOrder(
        orderId: String,
        visibleOrderId: String,
        creatorPhone: String = ""
    ) {
        val actionKey = "freeze:$orderId"
        if (!beginAction(actionKey)) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                orderLifecycle.freeze(orderId, visibleOrderId, creatorPhone)
            } finally {
                endAction(actionKey)
            }
        }
    }

    fun cancelOrder(
        order: RideOrder,
        cancelerName: String,
        cancelerRole: String,
        cancelerPhone: String,
        onResult: (Boolean) -> Unit
    ) {
        // Role remains part of the public callback contract for current screens.
        @Suppress("UNUSED_VARIABLE") val preservedRole = cancelerRole
        val actionKey = "cancel:${order.id}"
        if (!beginAction(actionKey)) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                onResult(orderLifecycle.cancel(order, cancelerName, cancelerPhone))
            } finally {
                endAction(actionKey)
            }
        }
    }

    fun completeOrder(orderId: String, finalCost: Int) {
        val actionKey = "complete:$orderId"
        if (!beginAction(actionKey)) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                orderLifecycle.complete(orderId, finalCost)
            } finally {
                endAction(actionKey)
            }
        }
    }

    fun distanceOver100m(orderId: String) {
        val actionKey = "distance:$orderId"
        if (!beginAction(actionKey)) return
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                orderLifecycle.markDistanceThreshold(orderId)
            } finally {
                endAction(actionKey)
            }
        }
    }
}
