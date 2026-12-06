package com.chris.mingalarpar.utils

import android.content.Context
import android.location.Location
import android.util.Log
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.*

/** MINGALARPAR_GPS_TRACKING_V3 durable segmented trip route journal. */
object TripRouteStore {
    private const val LEGACY_FILE_NAME = "active_trip_route_v24.csv"
    private const val V3_FILE_NAME = "active_trip_route_v3.csv"
    private const val MAX_POINTS = 2_000
    private val lock = Any()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher + AppCoroutineScopes.guard)

    data class Sample(
        val segmentId: Int,
        val point: LatLng,
        val fixTimeMs: Long,
        val elapsedRealtimeNanos: Long,
        val accuracyMeters: Float,
        val cumulativeDistanceKm: Double
    )

    private var stateInitialized = false
    private var generation = 0L
    private var pointCount = 0
    private val cachedSamples = mutableListOf<Sample>()
    private var cachedLegacyPoints: List<LatLng> = emptyList()
    private var lastSampleCache: Sample? = null

    private fun appDir(context: Context): File =
        (context.applicationContext ?: context).noBackupFilesDir

    private fun legacyFile(dir: File) = File(dir, LEGACY_FILE_NAME)
    private fun v3File(dir: File) = File(dir, V3_FILE_NAME)
    private fun legacyFile(context: Context) = legacyFile(appDir(context))
    private fun v3File(context: Context) = v3File(appDir(context))

    /** Instantaneous thread-safe read of the in-memory route points without blocking on disk I/O. */
    fun readPoints(): List<LatLng> = synchronized(lock) {
        if (cachedSamples.isNotEmpty()) cachedSamples.map { it.point } else cachedLegacyPoints
    }

    fun reset(context: Context, initial: Location?, cumulativeDistanceKm: Double = 0.0) {
        val dir = appDir(context)
        val initialSample: Sample?
        val expectedGen: Long
        synchronized(lock) {
            generation += 1
            expectedGen = generation
            stateInitialized = true
            pointCount = 0
            cachedSamples.clear()
            cachedLegacyPoints = emptyList()
            lastSampleCache = null
            initialSample = initial?.takeIf(::isValid)?.let { loc ->
                buildSample(
                    location = loc,
                    cumulativeDistanceKm = cumulativeDistanceKm.coerceAtLeast(0.0),
                    breakBefore = false
                )?.also { sample ->
                    cachedSamples.add(sample)
                    lastSampleCache = sample
                    pointCount = cachedSamples.size
                }
            }
        }
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            runCatching { legacyFile(dir).delete() }
            runCatching { v3File(dir).delete() }
            if (initialSample != null && isCurrentGeneration(expectedGen)) {
                writeAppendFiles(dir, initialSample)
            }
        }
    }

    /** Backward-compatible reset used by older call sites. */
    fun reset(context: Context, points: List<LatLng>) {
        val dir = appDir(context)
        val seededSamples: List<Sample>
        val expectedGen: Long
        synchronized(lock) {
            generation += 1
            expectedGen = generation
            stateInitialized = true
            pointCount = 0
            cachedSamples.clear()
            cachedLegacyPoints = emptyList()
            lastSampleCache = null
            points.filter(::isValid).takeLast(MAX_POINTS).forEach { point ->
                val sample = buildSampleFromPoint(
                    point = point,
                    fixTimeMs = 0L,
                    elapsedRealtimeNanos = 0L,
                    accuracyMeters = GpsTripPolicy.MAX_ACCURACY_METERS,
                    cumulativeDistanceKm = 0.0,
                    breakBefore = false
                )
                if (sample != null) {
                    cachedSamples.add(sample)
                    lastSampleCache = sample
                    pointCount = cachedSamples.size
                }
            }
            seededSamples = cachedSamples.toList()
        }
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            runCatching { legacyFile(dir).delete() }
            runCatching { v3File(dir).delete() }
            if (seededSamples.isNotEmpty() && isCurrentGeneration(expectedGen)) {
                rewriteFiles(dir, seededSamples)
            }
        }
    }

    fun appendLocation(
        context: Context,
        location: Location,
        cumulativeDistanceKm: Double,
        breakBefore: Boolean
    ) {
        if (!isValid(location)) return
        val dir = appDir(context)
        val sample: Sample?
        val compactedSnapshot: List<Sample>?
        val expectedGen: Long
        synchronized(lock) {
            expectedGen = generation
            sample = appendInternalLocked(location, cumulativeDistanceKm.coerceAtLeast(0.0), breakBefore)
            compactedSnapshot = if (sample != null && pointCount > MAX_POINTS) {
                val reduced = compactSamples(cachedSamples)
                updateCache(reduced)
                reduced
            } else {
                null
            }
        }
        if (sample == null) return
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            if (compactedSnapshot != null) {
                rewriteFiles(dir, compactedSnapshot)
            } else {
                writeAppendFiles(dir, sample)
            }
        }
    }

    /** Legacy point append remains for non-meter compatibility. */
    fun append(context: Context, point: LatLng) {
        if (!isValid(point)) return
        val dir = appDir(context)
        val sample: Sample?
        val compactedSnapshot: List<Sample>?
        val expectedGen: Long
        synchronized(lock) {
            expectedGen = generation
            sample = buildSampleFromPoint(
                point = point,
                fixTimeMs = 0L,
                elapsedRealtimeNanos = 0L,
                accuracyMeters = GpsTripPolicy.MAX_ACCURACY_METERS,
                cumulativeDistanceKm = lastSampleCache?.cumulativeDistanceKm ?: 0.0,
                breakBefore = false
            )?.also { built ->
                cachedSamples.add(built)
                cachedLegacyPoints = emptyList()
                lastSampleCache = built
                pointCount = cachedSamples.size
                stateInitialized = true
            }
            compactedSnapshot = if (sample != null && pointCount > MAX_POINTS) {
                val reduced = compactSamples(cachedSamples)
                updateCache(reduced)
                reduced
            } else {
                null
            }
        }
        if (sample == null) return
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            if (compactedSnapshot != null) {
                rewriteFiles(dir, compactedSnapshot)
            } else {
                writeAppendFiles(dir, sample)
            }
        }
    }

    /** Non-blocking route restoration on the serialized IO writer dispatcher. */
    suspend fun loadSegmentsAsync(context: Context): Pair<List<List<LatLng>>, Sample?> = withContext(ioDispatcher) {
        val dir = appDir(context)
        val samples = loadSamplesFromDir(dir)
        val legacy = if (samples.isEmpty()) loadLegacyFromDir(dir) else emptyList()
        synchronized(lock) {
            if (samples.isNotEmpty()) {
                if (cachedSamples.isEmpty()) {
                    updateCache(samples)
                }
                val segments = samples.groupBy { it.segmentId }.toSortedMap().values
                    .map { rows -> rows.map { it.point } }
                    .filter { it.isNotEmpty() }
                segments to samples.lastOrNull()
            } else {
                if (!stateInitialized) {
                    stateInitialized = true
                    pointCount = legacy.size
                    cachedLegacyPoints = legacy
                    lastSampleCache = null
                }
                (if (legacy.isEmpty()) emptyList() else listOf(legacy)) to null
            }
        }
    }

    fun load(context: Context): List<LatLng> = synchronized(lock) {
        if (stateInitialized) {
            return@synchronized if (cachedSamples.isNotEmpty()) {
                cachedSamples.map { it.point }
            } else {
                cachedLegacyPoints
            }
        }
        val samples = loadSamplesInternal(context)
        if (samples.isNotEmpty()) {
            updateCache(samples)
            return@synchronized samples.map { it.point }
        }
        val legacy = loadLegacy(context)
        stateInitialized = true
        pointCount = legacy.size
        cachedSamples.clear()
        cachedLegacyPoints = legacy
        lastSampleCache = null
        legacy
    }

    fun loadSegments(context: Context): List<List<LatLng>> = synchronized(lock) {
        if (stateInitialized) {
            return@synchronized if (cachedSamples.isNotEmpty()) {
                cachedSamples.groupBy { it.segmentId }.toSortedMap().values
                    .map { rows -> rows.map { it.point } }
                    .filter { it.isNotEmpty() }
            } else if (cachedLegacyPoints.isEmpty()) {
                emptyList()
            } else {
                listOf(cachedLegacyPoints)
            }
        }
        val samples = loadSamplesInternal(context)
        if (samples.isEmpty()) {
            val legacy = loadLegacy(context)
            stateInitialized = true
            pointCount = legacy.size
            cachedSamples.clear()
            cachedLegacyPoints = legacy
            lastSampleCache = null
            return@synchronized if (legacy.isEmpty()) emptyList() else listOf(legacy)
        }
        updateCache(samples)
        samples.groupBy { it.segmentId }.toSortedMap().values
            .map { rows -> rows.map { it.point } }
            .filter { it.isNotEmpty() }
    }

    fun lastSample(context: Context): Sample? = synchronized(lock) {
        ensureState(context)
        lastSampleCache
    }

    fun clear(context: Context) {
        val dir = appDir(context)
        val expectedGen: Long
        synchronized(lock) {
            generation += 1
            expectedGen = generation
            stateInitialized = true
            pointCount = 0
            cachedSamples.clear()
            cachedLegacyPoints = emptyList()
            lastSampleCache = null
        }
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            runCatching { legacyFile(dir).delete() }
                .onFailure { runCatching { Log.w("TripRouteStore", "Could not clear legacy route journal", it) } }
            runCatching { v3File(dir).delete() }
                .onFailure { runCatching { Log.w("TripRouteStore", "Could not clear V3 route journal", it) } }
        }
    }

    private fun isCurrentGeneration(expected: Long): Boolean = synchronized(lock) { generation == expected }

    private fun ensureState(context: Context) {
        if (stateInitialized) return
        val samples = loadSamplesInternal(context)
        if (samples.isNotEmpty()) {
            updateCache(samples)
        } else {
            val legacy = loadLegacy(context)
            stateInitialized = true
            pointCount = legacy.size
            cachedSamples.clear()
            cachedLegacyPoints = legacy
            lastSampleCache = null
        }
    }

    private fun updateCache(samples: List<Sample>) {
        stateInitialized = true
        cachedSamples.clear()
        cachedSamples.addAll(samples)
        cachedLegacyPoints = emptyList()
        pointCount = samples.size
        lastSampleCache = samples.lastOrNull()
    }

    private fun buildSample(
        location: Location,
        cumulativeDistanceKm: Double,
        breakBefore: Boolean
    ): Sample? = buildSampleFromPoint(
        point = LatLng(location.latitude, location.longitude),
        fixTimeMs = location.time,
        elapsedRealtimeNanos = location.elapsedRealtimeNanos,
        accuracyMeters = if (location.hasAccuracy()) location.accuracy else GpsTripPolicy.MAX_ACCURACY_METERS,
        cumulativeDistanceKm = cumulativeDistanceKm,
        breakBefore = breakBefore
    )

    private fun buildSampleFromPoint(
        point: LatLng,
        fixTimeMs: Long,
        elapsedRealtimeNanos: Long,
        accuracyMeters: Float,
        cumulativeDistanceKm: Double,
        breakBefore: Boolean
    ): Sample? {
        val last = lastSampleCache
        if (last != null && !breakBefore && distanceMeters(last.point, point) < 2.0) return null
        val segmentId = when {
            last == null -> 0
            breakBefore -> last.segmentId + 1
            else -> last.segmentId
        }
        return Sample(
            segmentId = segmentId,
            point = point,
            fixTimeMs = fixTimeMs,
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            accuracyMeters = accuracyMeters,
            cumulativeDistanceKm = cumulativeDistanceKm
        )
    }

    private fun appendInternalLocked(
        location: Location,
        cumulativeDistanceKm: Double,
        breakBefore: Boolean
    ): Sample? {
        val sample = buildSample(location, cumulativeDistanceKm, breakBefore) ?: return null
        cachedSamples.add(sample)
        cachedLegacyPoints = emptyList()
        lastSampleCache = sample
        pointCount = cachedSamples.size
        stateInitialized = true
        return sample
    }

    private fun writeAppendFiles(dir: File, sample: Sample) {
        runCatching {
            val v3 = v3File(dir)
            val legacy = legacyFile(dir)
            v3.parentFile?.mkdirs()
            legacy.parentFile?.mkdirs()
            v3.appendText(formatV3(sample) + "\n")
            legacy.appendText(formatPoint(sample.point) + "\n")
        }.onFailure {
            runCatching { Log.w("TripRouteStore", "Could not append route sample", it) }
        }
    }

    private fun rewriteFiles(dir: File, samples: List<Sample>) {
        runCatching {
            val v3 = v3File(dir)
            val legacy = legacyFile(dir)
            v3.parentFile?.mkdirs()
            legacy.parentFile?.mkdirs()
            v3.bufferedWriter().use { writer ->
                samples.forEach { writer.append(formatV3(it)).append('\n') }
            }
            legacy.bufferedWriter().use { writer ->
                samples.forEach { writer.append(formatPoint(it.point)).append('\n') }
            }
        }.onFailure {
            runCatching { Log.w("TripRouteStore", "Could not compact route journal", it) }
        }
    }

    private fun compactIfNeeded(context: Context) {
        if (pointCount <= MAX_POINTS) return
        val samples = loadSamplesInternal(context)
        if (samples.isEmpty()) {
            updateCache(emptyList())
            return
        }
        val reduced = compactSamples(samples)
        val dir = appDir(context)
        val expectedGen = generation
        updateCache(reduced)
        ioScope.launch {
            if (!isCurrentGeneration(expectedGen)) return@launch
            rewriteFiles(dir, reduced)
        }
    }

    internal fun compactSamples(samples: List<Sample>): List<Sample> {
        if (samples.isEmpty()) return emptyList()
        return (samples.filterIndexed { index, _ -> index % 2 == 0 } + samples.last())
            .distinctBy { listOf(it.segmentId, it.fixTimeMs, it.point.latitude, it.point.longitude) }
            .takeLast(MAX_POINTS)
    }

    private fun loadSamplesInternal(context: Context): List<Sample> = loadSamplesFromDir(appDir(context))

    private fun loadLegacy(context: Context): List<LatLng> = loadLegacyFromDir(appDir(context))

    internal fun loadSamplesFromDir(dir: File): List<Sample> {
        val file = v3File(dir)
        if (!file.exists()) return emptyList()
        return runCatching {
            file.useLines { lines -> lines.mapNotNull(::parseV3).toList().takeLast(MAX_POINTS) }
        }.getOrDefault(emptyList())
    }

    internal fun loadLegacyFromDir(dir: File): List<LatLng> {
        val file = legacyFile(dir)
        if (!file.exists()) return emptyList()
        return runCatching {
            file.useLines { lines -> lines.mapNotNull(::parsePoint).toList().takeLast(MAX_POINTS) }
        }.getOrDefault(emptyList())
    }

    internal fun formatV3(sample: Sample): String = String.format(
        Locale.US,
        "%d,%.7f,%.7f,%d,%d,%.2f,%.6f",
        sample.segmentId,
        sample.point.latitude,
        sample.point.longitude,
        sample.fixTimeMs,
        sample.elapsedRealtimeNanos,
        sample.accuracyMeters,
        sample.cumulativeDistanceKm
    )

    internal fun parseV3(raw: String): Sample? = runCatching {
        val p = raw.trim().split(',')
        if (p.size != 7) return@runCatching null
        val lat = p[1].toDouble()
        val lng = p[2].toDouble()
        if (!GpsTripPolicy.validCoordinate(lat, lng)) return@runCatching null
        val point = LatLng(lat, lng)
        Sample(
            segmentId = p[0].toInt().coerceAtLeast(0),
            point = point,
            fixTimeMs = p[3].toLong(),
            elapsedRealtimeNanos = p[4].toLong(),
            accuracyMeters = p[5].toFloat().coerceAtLeast(0f),
            cumulativeDistanceKm = p[6].toDouble().coerceAtLeast(0.0)
        )
    }.getOrNull()

    private fun formatPoint(point: LatLng): String =
        String.format(Locale.US, "%.7f,%.7f", point.latitude, point.longitude)

    private fun parsePoint(raw: String): LatLng? = runCatching {
        val p = raw.trim().split(',')
        if (p.size != 2) return@runCatching null
        val lat = p[0].toDouble()
        val lng = p[1].toDouble()
        if (!GpsTripPolicy.validCoordinate(lat, lng)) return@runCatching null
        LatLng(lat, lng)
    }.getOrNull()

    private fun distanceMeters(a: LatLng, b: LatLng): Double {
        val earthRadius = 6_371_000.0
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val hav = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
        return 2 * earthRadius * asin(sqrt(hav.coerceIn(0.0, 1.0)))
    }

    private fun isValid(location: Location): Boolean =
        isValid(LatLng(location.latitude, location.longitude))

    private fun isValid(point: LatLng): Boolean = GpsTripPolicy.validCoordinate(point.latitude, point.longitude)
}
