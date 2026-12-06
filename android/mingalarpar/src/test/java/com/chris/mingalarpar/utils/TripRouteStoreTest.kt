package com.chris.mingalarpar.utils

import com.google.android.gms.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TripRouteStoreTest {

    @Test
    fun compactSamplesHandlesEmptyListWithoutThrowing() {
        assertTrue(TripRouteStore.compactSamples(emptyList()).isEmpty())
    }

    @Test
    fun compactSamplesPreservesFinalSampleAndReducesCount() {
        val samples = (0 until 2_050).map { idx ->
            TripRouteStore.Sample(
                segmentId = idx / 500,
                point = LatLng(16.8 + idx * 0.0001, 96.1 + idx * 0.0001),
                fixTimeMs = 1_700_000_000_000L + idx * 1_000L,
                elapsedRealtimeNanos = idx * 1_000_000_000L,
                accuracyMeters = 8.5f,
                cumulativeDistanceKm = idx * 0.015
            )
        }
        val reduced = TripRouteStore.compactSamples(samples)
        assertTrue(reduced.size <= 2_000)
        assertTrue(reduced.size < samples.size)
        assertEquals(samples.last(), reduced.last())
        assertEquals(samples.first(), reduced.first())
    }

    @Test
    fun formatAndParseV3RoundTripsValidSampleAndRejectsCorruptLines() {
        val sample = TripRouteStore.Sample(
            segmentId = 2,
            point = LatLng(16.8409123, 96.1735456),
            fixTimeMs = 1_730_000_123_456L,
            elapsedRealtimeNanos = 987_654_321L,
            accuracyMeters = 6.25f,
            cumulativeDistanceKm = 4.123456
        )
        val encoded = TripRouteStore.formatV3(sample)
        val decoded = TripRouteStore.parseV3(encoded)
        assertNotNull(decoded)
        assertEquals(sample.segmentId, decoded!!.segmentId)
        assertEquals(sample.point.latitude, decoded.point.latitude, 1e-6)
        assertEquals(sample.point.longitude, decoded.point.longitude, 1e-6)
        assertEquals(sample.fixTimeMs, decoded.fixTimeMs)
        assertEquals(sample.elapsedRealtimeNanos, decoded.elapsedRealtimeNanos)
        assertEquals(sample.accuracyMeters, decoded.accuracyMeters, 0.01f)
        assertEquals(sample.cumulativeDistanceKm, decoded.cumulativeDistanceKm, 1e-6)

        assertNull(TripRouteStore.parseV3("corrupt,line"))
        assertNull(TripRouteStore.parseV3("0,999.0,96.1,1,1,5.0,0.0"))
    }

    @Test
    fun loadSamplesFromDirReadsValidEntriesAndSkipsCorruptLines() {
        val tempDir = Files.createTempDirectory("trip_route_store_test").toFile()
        try {
            val s1 = TripRouteStore.Sample(0, LatLng(16.80, 96.15), 1000L, 1000L, 5f, 0.0)
            val s2 = TripRouteStore.Sample(1, LatLng(16.81, 96.16), 2000L, 2000L, 6f, 1.2)
            File(tempDir, "active_trip_route_v3.csv").writeText(
                listOf(TripRouteStore.formatV3(s1), "bad-line", TripRouteStore.formatV3(s2)).joinToString("\n")
            )
            val loaded = TripRouteStore.loadSamplesFromDir(tempDir)
            assertEquals(2, loaded.size)
            assertEquals(0, loaded[0].segmentId)
            assertEquals(1, loaded[1].segmentId)
            assertEquals(1.2, loaded[1].cumulativeDistanceKm, 1e-6)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
