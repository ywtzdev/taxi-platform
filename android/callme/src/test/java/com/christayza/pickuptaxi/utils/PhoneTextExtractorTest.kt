package com.christayza.pickuptaxi.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneTextExtractorTest {
    @Test fun nameStuckToNumber() = assertEquals("0900000108", PhoneTextExtractor.extract("Koye0900000108"))
    @Test fun internationalWithSpaces() = assertEquals("09789456123", PhoneTextExtractor.extract("Ma Su +95 9 789 456 123 Hledan"))
    @Test fun dashes() = assertEquals("09000000105", PhoneTextExtractor.extract("call 09-254-021-535 now"))
    @Test fun myanmarDigits() = assertEquals("09000000105", PhoneTextExtractor.extract("ဖုန်း ၀၉၂၅၄၀၂၁၅၃၅"))
    @Test fun plainDigits() = assertEquals("0900000111", PhoneTextExtractor.extract("0900000111"))
    @Test fun noNumber() = assertNull(PhoneTextExtractor.extract("Ko Ye Hledan"))
}
