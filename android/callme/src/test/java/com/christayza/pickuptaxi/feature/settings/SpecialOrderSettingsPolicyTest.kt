package com.christayza.pickuptaxi.feature.settings
import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone
class SpecialOrderSettingsPolicyTest {
 @Test fun onlyAdminRolesCanEdit() {
  for (r in listOf("Admin", "SuperAdmin", "super_admin", "AdminRole")) assertTrue(SpecialOrderSettingsPolicy.allowed(r))
  for (r in listOf("Monitor", "Driver", "Customer", "")) assertFalse(SpecialOrderSettingsPolicy.allowed(r))
 }
 @Test fun myanmarDateIsIndependentOfDeviceZone() {
  val old=TimeZone.getDefault()
  try {
   val expected=1767223800000L // 2026-01-01 06:00 Myanmar = 2025-12-31 23:30 UTC
   for(zone in listOf("UTC","America/New_York","Asia/Tokyo")) {
    TimeZone.setDefault(TimeZone.getTimeZone(zone))
    assertEquals(expected,SpecialOrderSettingsPolicy.millis(2026,0,1,6,0))
   }
  } finally { TimeZone.setDefault(old) }
 }
 @Test fun invalidCalendarDateRejected() {
  try { SpecialOrderSettingsPolicy.millis(2026,1,30,12,0);fail() } catch(_: IllegalArgumentException) {}
 }
}
