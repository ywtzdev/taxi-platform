package com.christayza.pickuptaxi.ui.screens.customer

import java.text.Normalizer
import java.util.Locale

internal object CallMePlaceMatcher {
    private val separators = Regex("[\\p{P}\\p{Z}\\p{S}\\s]+")
    fun normalized(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, "").map { c -> if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt()) Character.digit(c, 10).toString() else c.toString() }.joinToString("")
    private val aliases = mapOf(
        "shwedagonpagoda" to listOf("ရွှေတိဂုံ", "ရွှေတိဂုံဘုရား", "shwe dagon"),
        "sulepagoda" to listOf("ဆူးလေ", "ဆူးလေဘုရား"),
        "yangoninternationalairport" to listOf("ရန်ကုန်လေဆိပ်", "မင်္ဂလာဒုံလေဆိပ်", "yangon airport"),
        "myanmarplaza" to listOf("မြန်မာပလာဇာ")
    )
    fun score(query: String, name: String, subtitle: String): Int {
        val q = normalized(query)
        if (q.isEmpty()) return 0
        val names = listOf(name) + aliases[normalized(name)].orEmpty()
        val matches = names.map { normalized(it) }.mapNotNull {
            when { it == q -> 0; it.startsWith(q) -> 1; it.contains(q) -> 2; else -> null }
        }
        return matches.minOrNull() ?: if (normalized(subtitle).contains(q)) 3 else -1
    }
    fun shouldUseGoogle(query: String, requestedQuery: String?): Boolean =
        query.trim().length >= 2 && requestedQuery == query.trim()
}
