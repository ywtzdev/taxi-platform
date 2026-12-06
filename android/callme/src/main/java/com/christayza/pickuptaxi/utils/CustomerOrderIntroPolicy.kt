package com.christayza.pickuptaxi.utils

/** Keep normal App order intros unchanged. Both Customer ID families use cus.wav. */
object CustomerOrderIntroPolicy {
    fun isCustomer(displayId: String, customerPortalOrder: Boolean = false): Boolean =
        customerPortalOrder || Regex("^CS-[MD]\\d+$", RegexOption.IGNORE_CASE).matches(displayId.trim())
}
