package com.chris.mingalarpar.ui.screens.staff

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// MINGALARPAR_AUTO_FREEZE_SETTINGS_UI_V1 (org.json is an Android stub in JVM tests; parsing is covered by the server tests)
class AutoFreezeSettingsApiTest {
    private val off = AutoFreezeRule()

    @Test
    fun validationMatchesServerLimits() {
        val rules = List(4) { off }
        assertNull(AutoFreezeSettingsApi.validate("3", rules))
        assertNull(AutoFreezeSettingsApi.validate("60", listOf(off.copy(enabled = true, from = "22:00", to = "05:00", cancel = true, minutes = "10")) + rules.drop(1)))
        assertNotNull(AutoFreezeSettingsApi.validate("0", rules))
        assertNotNull(AutoFreezeSettingsApi.validate("61", rules))
        assertNotNull(AutoFreezeSettingsApi.validate("", rules))
        assertTrue(AutoFreezeSettingsApi.validate("3", listOf(off.copy(from = "05:00", to = "05:00")) + rules.drop(1))!!.contains("1"))
        assertNotNull(AutoFreezeSettingsApi.validate("3", listOf(off.copy(minutes = "0")) + rules.drop(1)))
        assertNotNull(AutoFreezeSettingsApi.validate("3", listOf(off.copy(to = "24:00")) + rules.drop(1)))
    }
}
