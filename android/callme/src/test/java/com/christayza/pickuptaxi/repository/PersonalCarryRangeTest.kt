package com.christayza.pickuptaxi.repository

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class PersonalCarryRangeTest {
    @Test fun lifetimeStartsAtEpoch() {
        assertEquals(0L, PersonalReportRepository.bounds(PersonalReportRange.ALL_TIME, 1790000000000L))
    }
    @Test fun todayUsesYangonDayBoundary() {
        val beforeMidnight = Instant.parse("2026-10-26T17:29:59Z").toEpochMilli()
        val afterMidnight = Instant.parse("2026-10-26T17:30:01Z").toEpochMilli()
        assertEquals(Instant.parse("2026-10-25T17:30:00Z").toEpochMilli(),
            PersonalReportRepository.bounds(PersonalReportRange.TODAY, beforeMidnight))
        assertEquals(Instant.parse("2026-10-26T17:30:00Z").toEpochMilli(),
            PersonalReportRepository.bounds(PersonalReportRange.TODAY, afterMidnight))
    }
}
