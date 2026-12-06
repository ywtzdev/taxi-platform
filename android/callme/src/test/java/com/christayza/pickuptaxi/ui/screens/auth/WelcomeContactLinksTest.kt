package com.christayza.pickuptaxi.ui.screens.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WelcomeContactLinksTest {

    @Test
    fun callMeContactLinksMatchOwnerSpecification() {
        assertEquals("viber://chat?number=%2B959000000101", CallMeContactLinks.VIBER_URI)
        assertEquals("viber://contact?number=%2B959000000101", CallMeContactLinks.VIBER_FALLBACK_URI)
        assertEquals("viber://add?number=959000000101", CallMeContactLinks.VIBER_ADD_URI)
        assertEquals("https://t.me/+959000000101", CallMeContactLinks.TELEGRAM_URL)
        assertEquals("https://on.zello.com/uulgbkm", CallMeContactLinks.ZELLO_URL)
    }

    @Test
    fun callMeContactLinksDoNotContainMingalarparInfo() {
        val allLinks = listOf(
            CallMeContactLinks.VIBER_URI,
            CallMeContactLinks.VIBER_FALLBACK_URI,
            CallMeContactLinks.VIBER_ADD_URI,
            CallMeContactLinks.TELEGRAM_URL,
            CallMeContactLinks.ZELLO_URL
        ).joinToString(" ")
        assertFalse(allLinks.contains("9000000111"))
        assertFalse(allLinks.contains("5683oxq"))
    }
}
