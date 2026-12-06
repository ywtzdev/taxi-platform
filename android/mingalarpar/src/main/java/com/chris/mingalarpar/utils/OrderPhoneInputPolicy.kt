package com.chris.mingalarpar.utils

/**
 * Order phone-field normalizer.
 *
 * A pasted contact line such as "Ko Kyaw 0900000110" becomes "0900000110".
 * It also accepts spaces/dashes/parentheses, +95 mobile form and Myanmar digits.
 * Partial manual typing stays usable by falling back to digits-only input.
 */
object OrderPhoneInputPolicy {
    private val fullPhone = Regex("(?:\\+?95[\\s().-]*|0)9(?:[\\s().-]*[0-9]){7,9}")

    fun extractPhone(raw: String, maxDigits: Int = 11): String {
        val ascii = raw.map(::asciiDigit).joinToString("")
        val matched = fullPhone.find(ascii)?.value
        if (matched != null) {
            val compact = matched.filter(Char::isDigit)
            return if (compact.startsWith("95") && compact.length >= 9) {
                ("0" + compact.removePrefix("95")).take(maxDigits)
            } else {
                compact.take(maxDigits)
            }
        }
        return ascii.filter(Char::isDigit).take(maxDigits)
    }

    private fun asciiDigit(ch: Char): Char = when (ch) {
        '၀' -> '0'; '၁' -> '1'; '၂' -> '2'; '၃' -> '3'; '၄' -> '4'
        '၅' -> '5'; '၆' -> '6'; '၇' -> '7'; '၈' -> '8'; '၉' -> '9'
        else -> ch
    }
}
