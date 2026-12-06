package com.christayza.pickuptaxi.ui.screens.staff

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class TransferRecordsDailyGroupingTest {
    private fun yangonMs(y: Int, m: Int, d: Int, h: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
            set(y, m - 1, d, h, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun groupsByYangonDayWithLabelsAndTotals() {
        val now = yangonMs(2026, 11, 21, 17)
        val days = groupTransferRecordsByDay(
            listOf(
                TransferItemRecord(yangonMs(2026, 11, 21, 10), "RECEIVE", 1500),
                TransferItemRecord(yangonMs(2026, 11, 21, 15), "PAY", 1000),
                TransferItemRecord(yangonMs(2026, 11, 20, 12), "RECEIVE", 2000, settled = true),
                TransferItemRecord(yangonMs(2026, 11, 18, 9), "PAY", 1000, inSettlement = true)
            ),
            nowMs = now
        )
        assertEquals(3, days.size)
        assertEquals("ဒီနေ့ - 21-11-2026", days[0].label)
        assertEquals(1500L, days[0].receiveKs)
        assertEquals(1000L, days[0].payKs)
        assertEquals(2, days[0].count)
        assertEquals("မရှင်းရသေး", days[0].statusLabel)

        assertEquals("မနေ့က - 20-11-2026", days[1].label)
        assertEquals(2000L, days[1].receiveKs)
        assertEquals("ရှင်းပြီး", days[1].statusLabel)

        assertEquals("18-11-2026", days[2].label)
        assertEquals(1000L, days[2].payKs)
        assertEquals("ရှင်းနေဆဲ", days[2].statusLabel)
    }
}
