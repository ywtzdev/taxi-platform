package com.taxi.core.core.notification

import com.taxi.core.brand.Brand
import com.taxi.core.core.domain.AccountRole

/**
 * Pure notification routing boundary.
 *
 * Android navigation strings and Appwrite payload values intentionally remain
 * unchanged. Keeping the decision table here makes creator/staff/taker routing
 * independently testable without starting Compose or Appwrite.
 */
data class NotificationIdentity(
    val userId: String,
    val phone: String,
    val role: String
) {
    val accountRole: AccountRole = AccountRole.fromWire(role)
    val isStaff: Boolean = accountRole.receivesStaffNotifications
    val homeRoute: String = accountRole.homeRoute
    val manageUsersRoute: String = accountRole.manageUsersRoute ?: "ADMIN_MANAGE_USERS"
}

object NotificationRoutingPolicy {
    fun shouldHidePreviousAccountItem(ownerPhone: String, identity: NotificationIdentity): Boolean =
        ownerPhone.isNotBlank() && identity.phone.isNotBlank() && ownerPhone != identity.phone

    fun shouldSuppressAcceptedForTaker(
        identity: NotificationIdentity,
        acceptedUserId: String,
        acceptedPhone: String
    ): Boolean =
        identity.userId.isNotBlank() && identity.userId == acceptedUserId ||
            identity.phone.isNotBlank() && identity.phone == acceptedPhone

    fun acceptedRoute(identity: NotificationIdentity, creatorPhone: String): String = when {
        identity.phone.isNotBlank() && identity.phone == creatorPhone -> "CUSTOMER_ORDERS_SCREEN"
        identity.isStaff -> "ADMIN_HISTORY_ORDERS"
        else -> identity.homeRoute
    }

    fun localPushRoute(
        action: String,
        orderId: String,
        creatorPhone: String,
        identity: NotificationIdentity
    ): String = when (action) {
        "SYNC_ORDER", "NEW_ORDER", "ORDER_NEW" -> "ACTIVE_ORDERS"
        "ORDER_ACCEPTED" -> acceptedRoute(identity, creatorPhone)
        "ORDER_FROZEN" -> if (identity.isStaff) "ICE_ORDERS" else "CUSTOMER_ORDERS_SCREEN"
        "ORDER_CANCELLED" -> if (identity.isStaff) "ADMIN_HISTORY_ORDERS" else identity.homeRoute
        "CHAT_MESSAGE" -> if (orderId.isNotBlank()) {
            "PRIVATE_CHAT_SCREEN_WITH_ID/$orderId"
        } else {
            "CHAT_SCREEN"
        }
        "WALLET_EVENT" -> Brand.config.walletScreenRoute
        "REGISTRATION_PENDING" -> identity.manageUsersRoute
        "CUSTOMER_ACCOUNT_CREATED" ->
            if (Brand.config.routesCustomerAccountCreated) "CUSTOMER_MANAGEMENT_SCREEN" else identity.homeRoute
        "REGISTRATION_APPROVED", "APP_UPDATE_AVAILABLE" -> identity.homeRoute
        else -> identity.homeRoute
    }
}
