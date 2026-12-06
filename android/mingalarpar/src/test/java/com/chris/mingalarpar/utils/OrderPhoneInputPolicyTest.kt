package com.chris.mingalarpar.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class OrderPhoneInputPolicyTest {
    @Test fun extractsPhoneFromNameAndNumber() =
        assertEquals("0900000110", OrderPhoneInputPolicy.extractPhone("Ko Kyaw 0900000110"))

    @Test fun extractsFormattedLocalPhone() =
        assertEquals("0900000110", OrderPhoneInputPolicy.extractPhone("Ko Kyaw 09 182-993-33"))

    @Test fun convertsPlus95ToLocal09() =
        assertEquals("0900000110", OrderPhoneInputPolicy.extractPhone("Ko Kyaw +95 9 182 993 33"))

    @Test fun convertsMyanmarDigits() =
        assertEquals("0900000110", OrderPhoneInputPolicy.extractPhone("ကိုကျော် ၀၉၁၈၂၉၉၃၃၃"))

    @Test fun keepsPartialManualTyping() =
        assertEquals("0918", OrderPhoneInputPolicy.extractPhone("0918"))
}
