package com.chris.mingalarpar.ui.screens.driver.dispatch

/** Display IDs remain strings, so leading zeroes are preserved. */
object DriverSearchPolicy {
    fun normalize(value: String): String = buildString {
        value.forEach { c -> append(if (c in '၀'..'၉') '0' + (c - '၀') else c) }
    }.trim().lowercase(java.util.Locale.ROOT)

    fun matches(name: String, id: String, phone: String, query: String): Boolean {
        val q = normalize(query)
        if (q.isEmpty()) return true
        val fields = listOf(normalize(name), normalize(id), normalize(phone))
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.all { token -> fields.any { it.contains(token) } }) return true
        val compact = q.filter { it.isDigit() || it == '+' }
        return compact.isNotEmpty() && q.all { it.isDigit() || it in "+ -()" } &&
            normalize(phone).filter { it.isDigit() || it == '+' }.contains(compact)
    }
}
