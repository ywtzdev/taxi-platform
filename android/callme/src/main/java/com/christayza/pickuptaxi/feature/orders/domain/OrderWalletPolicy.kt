package com.christayza.pickuptaxi.feature.orders.domain

/**
 *
 * A balance of exactly 2,000 Ks is sufficient. Wallet balance affects only
 * creation of a new real order/manual trip and acceptance of an offered order.
 * It must never suppress incoming real/fake order alerts or block the lifecycle
 * of an order that has already been accepted.
 */
object OrderWalletPolicy {
    const val MIN_CREATE_ACCEPT_BALANCE_KS: Int = 2_000

    fun canCreateOrAccept(balanceKs: Int): Boolean =
        balanceKs >= MIN_CREATE_ACCEPT_BALANCE_KS
}
