package com.chris.mingalarpar.utils

/** Same-origin redeliveries do not restart an acknowledged alert. No network or global session state. */
class SosAlertLedger(token: String = "", seen: List<String> = emptyList()) {
    var activeToken: String = token; private set
    private val receipts = linkedSetOf<String>().apply { addAll(seen.takeLast(128)) }
    data class Decision(val duplicate: Boolean, val alreadyActive: Boolean, val token: String)
    fun accept(key: String, newToken: String): Decision {
        require(key.isNotBlank() && newToken.isNotBlank())
        if (key in receipts) return Decision(true, activeToken.isNotBlank(), activeToken)
        val wasActive = activeToken.isNotBlank()
        receipts.add(key)
        while (receipts.size > 128) receipts.remove(receipts.first())
        if (!wasActive) activeToken = newToken
        return Decision(false, wasActive, activeToken)
    }
    fun acknowledge(token: String): Boolean {
        if (token.isBlank() || activeToken != token) return false
        activeToken = ""
        return true
    }
    fun seenKeys(): List<String> = receipts.toList()
}
