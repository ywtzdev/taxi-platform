package com.chris.mingalarpar.utils

object PrivateOrderNotificationPolicy {
    private val knownTenants = setOf("callme", "mingalarpar")

    fun stripTenant(value: String?): String {
        val text = value.orEmpty().trim()
        val prefix = text.substringBefore(':').lowercase()
        return if (prefix in knownTenants) text.substringAfter(':').trim() else text
    }

    fun isStaffRole(role: String): Boolean =
        role.trim().lowercase().replace(" ", "").replace("_", "").replace("-", "") in
            setOf("admin", "superadmin", "monitor")

    fun cancelled(status: String, frozen: Boolean = false): Boolean = frozen ||
        status.trim().lowercase() in setOf("cancelled", "canceled", "deleted", "expired", "rejected", "frozen", "archived")

    fun isCompleted(status: String): Boolean =
        status.trim().lowercase() in setOf("completed", "complete")

    fun warningAllowed(
        status: String,
        phone: String,
        driverPhone: String,
        creatorPhone: String,
        transferDriverPhone: String = "",
        transferCreatorPhone: String = ""
    ): Boolean {
        val myPhone = stripTenant(phone)
        if (myPhone.isBlank()) return false
        val driverPhones = setOf(stripTenant(driverPhone), stripTenant(transferDriverPhone)).filter { it.isNotBlank() }
        val creatorPhones = setOf(stripTenant(creatorPhone), stripTenant(transferCreatorPhone)).filter { it.isNotBlank() }
        return status.trim().lowercase() in setOf("accepted", "assigned", "active", "arrived", "waiting", "driver_arrived") &&
            myPhone in driverPhones && myPhone !in creatorPhones
    }

    fun allow(
        status: String,
        frozen: Boolean,
        type: String,
        phone: String,
        driverPhone: String,
        creatorPhone: String,
        customerPhone: String,
        transferCreatorPhone: String = "",
        transferDriverPhone: String = "",
        role: String = "",
        userId: String = "",
        creatorId: String = "",
        driverId: String = ""
    ): Boolean {
        val normalizedType = type.trim().lowercase()
        val staff = isStaffRole(role)
        if (normalizedType == "admin_connect_request") {
            return staff && !cancelled(status, frozen) && !isCompleted(status)
        }
        val myPhone = stripTenant(phone)
        val myUserId = stripTenant(userId)
        if (cancelled(status, frozen) || (myPhone.isBlank() && myUserId.isBlank())) return false

        val cleanDriver = stripTenant(driverPhone)
        val cleanCreator = stripTenant(creatorPhone)
        val cleanCustomer = stripTenant(customerPhone)
        val cleanTransferDriver = stripTenant(transferDriverPhone)
        val cleanTransferCreator = stripTenant(transferCreatorPhone)
        val cleanCreatorId = stripTenant(creatorId)
        val cleanDriverId = stripTenant(driverId)

        return when (normalizedType) {
            "customer_contact_required_warning" -> warningAllowed(
                status, myPhone, cleanDriver, cleanCreator, cleanTransferDriver, cleanTransferCreator
            )
            "customer_contacting" -> (myPhone.isNotBlank() && myPhone in setOf(cleanCreator, cleanTransferCreator)) ||
                (myUserId.isNotBlank() && myUserId == cleanCreatorId)
            else -> {
                val phoneMatch = myPhone.isNotBlank() && myPhone in setOf(
                    cleanDriver, cleanCreator, cleanCustomer, cleanTransferDriver, cleanTransferCreator
                )
                val idMatch = myUserId.isNotBlank() && myUserId in setOf(cleanCreatorId, cleanDriverId)
                phoneMatch || idMatch || (staff && !isCompleted(status))
            }
        }
    }
}
