package com.taxi.core.ui.screens.customer

import java.text.Normalizer
import java.util.Locale

/** Pure ranking/search policy. No SDK, network, account or global mutable state. */
object YangonSearchPolicy {
    private val separators = Regex("[\\p{P}\\p{Z}\\p{S}\\s]+")
    fun normalized(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, "").map { c ->
            if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt())
                Character.digit(c, 10).toString() else c.toString()
        }.joinToString("")
    // Bidirectional aliases must retrieve the actual Burmese-named index rows,
    // not only English words embedded in unrelated bus-stop names.
    private val aliasGroups = listOf(
        listOf("လှည်းတန်း", "hledan", "hle dan"),
        listOf("လှည်းကူးမြို့", "လှည်းကူး", "hlegu", "hle gu"),
        listOf("လှိုင်", "hlaing"),
        listOf("လှိုင်သာယာ", "hlaingtharyar", "hlaingthayar", "hlaingthaya"),
        listOf("ရွှေတိဂုံဘုရား", "ရွှေတိဂုံစေတီ", "ရွှေတိဂုံ", "shwedagonpagoda", "shwedagon"),
        listOf("ဆူးလေဘုရား", "ဆူးလေစေတီ", "ဆူးလေ", "sulepagoda", "sulepaya", "sule"),
        listOf("ရန်ကုန်လေဆိပ်", "ရန်ကုန်အပြည်ပြည်ဆိုင်ရာလေဆိပ်", "မင်္ဂလာဒုံလေဆိပ်", "yangoninternationalairport", "yangonairport", "Yangon International Airport Terminal 3"),
        listOf("မြန်မာပလာဇာ", "myanmarplaza")
    ).map { group -> group.map(::normalized).distinct() }
    fun names(name: String): List<String> {
        val n = normalized(name)
        return (listOf(n) + aliasGroups.filter { n in it }.flatten()).distinct()
    }
    fun queryExpansions(query: String): List<String> {
        val q = normalized(query)
        if (q.isBlank()) return emptyList()
        return (listOf(q) + aliasGroups.filter { group -> group.any { it.startsWith(q) } }.flatten()).distinct()
    }
    fun score(query: String, name: String, subtitle: String = ""): Int {
        val q = normalized(query)
        if (q.isBlank()) return 0
        return names(name).mapNotNull {
            when { it == q -> 0; it.startsWith(q) -> 1; it.contains(q) -> 2; else -> null }
        }.minOrNull() ?: if (normalized(subtitle).contains(q)) 3 else -1
    }
    // Ranking hints, not fabricated POIs/coordinates. Real rows still come from the licensed index.
    fun importance(name: String, subtitle: String): Int {
        val popular = when (normalized(name)) {
            "yangoninternationalairportterminal3" -> 600 // existing OSM terminal node, not invented coordinates
            "လှည်းတန်း" -> 1004
            "လှည်းကူးမြို့" -> 1003
            "လှိုင်" -> 1002
            "လှိုင်သာယာ" -> 1001
            else -> 0
        }
        val category = when {
            listOf(" • city", " • town", " • suburb").any { subtitle.contains(it) } -> 500
            listOf("hospital", "airport", "university", "supermarket", "mall", "place_of_worship").any { subtitle.contains(it) } -> 200
            subtitle.contains("bus_stop") || subtitle.contains("traffic_signals") -> -50
            else -> 0
        }
        return popular + category
    }
    /** Destination data stays lazy: saved matches must not even invoke the regional engine. */
    suspend fun <T> savedFirst(saved: List<T>, regional: suspend () -> List<T>): List<T> =
        if (saved.isNotEmpty()) saved else regional()
}
