package com.christayza.pickuptaxi.utils

/**
 * Takes the phone number out of any copied text, e.g. "Koye0900000108" -> "0900000108",
 * "+95 9 789 456 123" -> "09789456123" (normalised to the local 09... form). Myanmar digits (၀-၉) work too.
 */
object PhoneTextExtractor {
    private val MYANMAR_NUMBER = Regex("""(?:\+?95[\s\-.]*|0[\s\-.]*)?9(?:[\s\-.]*\d){6,10}""")

    fun extract(text: String): String? {
        val ascii = buildString(text.length) {
            for (c in text) append(if (c in '၀'..'၉') ('0' + (c - '၀')) else c)
        }
        val match = MYANMAR_NUMBER.find(ascii)?.value
        if (match != null) {
            val digits = match.filter(Char::isDigit)
            return when {
                digits.startsWith("959") -> "0" + digits.drop(2)
                digits.startsWith("09") -> digits
                digits.startsWith("9") -> "0$digits"
                else -> digits
            }
        }
        val digits = ascii.filter(Char::isDigit)
        return digits.takeIf { it.length in 6..15 }
    }
}
