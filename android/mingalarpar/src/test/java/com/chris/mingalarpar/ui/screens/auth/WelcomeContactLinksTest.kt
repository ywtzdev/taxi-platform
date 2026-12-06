package com.chris.mingalarpar.ui.screens.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WelcomeContactLinksTest {

    @Test
    fun mingalarparContactLinksMatchOwnerSpecification() {
        assertEquals("viber://chat?number=%2B959000000111", MingalarparContactLinks.VIBER_URI)
        assertEquals("viber://contact?number=%2B959000000111", MingalarparContactLinks.VIBER_FALLBACK_URI)
        assertEquals("viber://add?number=959000000111", MingalarparContactLinks.VIBER_ADD_URI)
        assertEquals("https://t.me/+959000000111", MingalarparContactLinks.TELEGRAM_URL)
        assertEquals("https://t.me/+nHC3fPQ5owg5YTQ9", MingalarparContactLinks.IN_APP_TELEGRAM_GROUP_URL)
        assertEquals("https://on.zello.com/5683oxq", MingalarparContactLinks.ZELLO_URL)
        assertEquals(
            "https://www.tiktok.com/@mingalarpartaxi?_r=1&_t=ZS-9BrjIzabqNw",
            MingalarparContactLinks.TIKTOK_URL
        )
    }

    @Test
    fun mingalarparContactLinksDoNotContainCallMeInfo() {
        val allLinks = listOf(
            MingalarparContactLinks.VIBER_URI,
            MingalarparContactLinks.VIBER_FALLBACK_URI,
            MingalarparContactLinks.VIBER_ADD_URI,
            MingalarparContactLinks.TELEGRAM_URL,
            MingalarparContactLinks.IN_APP_TELEGRAM_GROUP_URL,
            MingalarparContactLinks.ZELLO_URL,
            MingalarparContactLinks.TIKTOK_URL
        ).joinToString(" ")
        assertFalse(allLinks.contains("9000000110"))
        assertFalse(allLinks.contains("uulgbkm"))
    }
}
