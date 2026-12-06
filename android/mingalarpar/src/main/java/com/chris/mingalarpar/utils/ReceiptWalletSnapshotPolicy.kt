package com.chris.mingalarpar.utils

import java.security.MessageDigest

/** Immutable, driver/order-bound receipt value. No network or live-wallet dependency. */
object ReceiptWalletSnapshotPolicy {
    private const val MAX_EXACT_JS_INTEGER = 9007199254740991L

    fun tripDocumentId(orderId: String): String = MessageDigest.getInstance("SHA-256")
        .digest(("trip:" + orderId).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(36)

    fun labelFromFields(fields: Map<String, Any?>, driverId: String, orderId: String): String? {
        fun exactInteger(value: Any?): Long? = when (value) {
            is Byte -> value.toLong()
            is Short -> value.toLong()
            is Int -> value.toLong()
            is Long -> value
            else -> null // No boolean, string coercion, truncation, NaN or decimals.
        }
        if (driverId.isBlank() || orderId.isBlank()) return null
        if (exactInteger(fields["version"]) != 1L || fields["driverId"] != driverId ||
            fields["orderId"] != orderId || fields["walletField"] != "balance" ||
            fields["currency"] != "MMK") return null
        if ((fields["driverAccountId"] as? String).isNullOrBlank() ||
            fields["tripDocumentId"] != tripDocumentId(orderId)) return null
        val capturedAt = exactInteger(fields["capturedAt"]) ?: return null
        if (capturedAt <= 0 || capturedAt > MAX_EXACT_JS_INTEGER) return null
        val amount = exactInteger(fields["amount"]) ?: return null
        if (amount < -MAX_EXACT_JS_INTEGER || amount > MAX_EXACT_JS_INTEGER) return null
        // Immutable post-trip UserAccount.balance snapshot; never a commission/deduction label.
        return "Wallet Balance: $amount Ks"
    }

}
