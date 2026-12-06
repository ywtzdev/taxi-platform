package com.taxi.core.utils

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class CustomerRegistrationAlert(
    val requestId: String,
    val name: String,
    val phone: String,
    val userId: String
)

object CustomerRegistrationAlertCoordinator {
    private val _alerts = MutableSharedFlow<CustomerRegistrationAlert>(
        replay = 0,
        extraBufferCapacity = 16
    )
    val alerts = _alerts.asSharedFlow()

    private val recent = LinkedHashSet<String>()

    fun handlePush(data: Map<String, String>) {
        if (!data["action"].orEmpty().equals("CUSTOMER_ACCOUNT_CREATED", ignoreCase = true)) return
        val requestId = data["requestId"].orEmpty()
        val userId = data["userId"].orEmpty()
        val phone = data["phone"].orEmpty()
        val name = data["customerName"].orEmpty().ifBlank {
            data["name"].orEmpty().ifBlank { "Customer" }
        }
        val eventId = data["eventId"].orEmpty()
        val key = eventId.ifBlank { "$requestId|$userId|$phone" }
        synchronized(recent) {
            if (!recent.add(key)) return
            while (recent.size > 64) {
                val iterator = recent.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
        _alerts.tryEmit(
            CustomerRegistrationAlert(
                requestId = requestId,
                name = name,
                phone = phone,
                userId = userId
            )
        )
    }
}
