package com.taxi.core.utils

object CustomerContactPolicy {
    fun dialPhone(assignedPhone: String): String? {
        val value = assignedPhone.trim()
        if (!value.matches(Regex("[+0-9 ()-]+"))) return null
        val compact = value.replace(Regex("[ ()-]"), "")
        return compact.takeIf { it.matches(Regex("[+]?[0-9]{5,15}")) }
    }
}
