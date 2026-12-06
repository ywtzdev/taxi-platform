package com.christayza.pickuptaxi.utils

import android.content.Context
import android.util.Log
import com.google.android.gms.maps.model.LatLng
import java.io.File
import java.util.Locale
import kotlin.math.*

/** Persistent active-trip route journal.
 *
 * The meter's in-memory polyline disappears when Android kills the process or
 * the app is removed from Recents. This small JSONL-like journal survives that
 * process restart and is deleted only after the trip is completed/cancelled.
 */
object TripRouteStore {
    private const val FILE_NAME = "active_trip_route_v24.csv"
    private const val MAX_POINTS = 2_000
    private val lock = Any()
    private var pointCount = -1
    private var lastPoint: LatLng? = null

    private fun routeFile(context: Context): File =
        File(context.noBackupFilesDir, FILE_NAME)

    fun reset(context: Context, points: List<LatLng>) = synchronized(lock) {
        val valid = points.filter(::isValid).takeLast(MAX_POINTS)
        val file = routeFile(context)
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { writer ->
            valid.forEach { point ->
                writer.append(format(point)).append('\n')
            }
        }
        pointCount = valid.size
        lastPoint = valid.lastOrNull()
    }

    fun append(context: Context, point: LatLng, breakBefore: Boolean = false) = synchronized(lock) {
        if (!isValid(point)) return@synchronized
        val file = routeFile(context)
        file.parentFile?.mkdirs()
        if (pointCount < 0 || lastPoint == null) {
            val existing = loadInternal(file)
            pointCount = existing.size
            lastPoint = existing.lastOrNull()
        }
        if (!breakBefore && lastPoint?.let { distanceMeters(it, point) < 2.0 } == true) return@synchronized
        file.appendText((if (breakBefore) "\n" else "") + format(point) + "\n")
        pointCount += 1
        lastPoint = point
        if (pointCount > MAX_POINTS) compact(file)
    }

    fun load(context: Context): List<LatLng> = synchronized(lock) {
        val file = routeFile(context)
        if (!file.exists()) {
            pointCount = 0
            return@synchronized emptyList()
        }
        val result = loadInternal(file)
        pointCount = result.size
        lastPoint = result.lastOrNull()
        result
    }

    fun clear(context: Context) = synchronized(lock) {
        runCatching { routeFile(context).delete() }
            .onFailure { Log.w("TripRouteStore", "Could not clear route journal", it) }
        pointCount = 0
        lastPoint = null
    }

    fun loadSegments(context: Context): List<List<LatLng>> = synchronized(lock) {
        readSegments(routeFile(context))
    }

    private fun readSegments(file: File): List<List<LatLng>> {
        if (!file.exists()) return emptyList()
        val segments = mutableListOf<MutableList<LatLng>>()
        var current = mutableListOf<LatLng>()
        file.forEachLine { line ->
            if (line.isBlank()) {
                if (current.isNotEmpty()) segments.add(current)
                current = mutableListOf()
            } else parse(line)?.let { current.add(it) }
        }
        if (current.isNotEmpty()) segments.add(current)
        return segments
    }

    private fun compact(file: File) {
        val segments = readSegments(file).map { points ->
            (points.filterIndexed { index, _ -> index % 2 == 0 } + points.last()).distinct()
        }
        val compacted = segments.flatten().takeLast(MAX_POINTS)
        var remaining = compacted.size
        val kept = segments.asReversed().map { segment ->
            segment.takeLast(remaining).also { remaining -= it.size }
        }.filter { it.isNotEmpty() }.asReversed()
        file.bufferedWriter().use { writer ->
            kept.forEachIndexed { index, points ->
                if (index > 0) writer.append('\n')
                points.forEach { writer.append(format(it)).append('\n') }
            }
        }
        pointCount = compacted.size
        lastPoint = compacted.lastOrNull()
    }

    private fun loadInternal(file: File): List<LatLng> =
        if (!file.exists()) emptyList() else file.useLines { lines ->
            lines.mapNotNull(::parse).toList().takeLast(MAX_POINTS)
        }

    private fun format(point: LatLng): String =
        String.format(Locale.US, "%.7f,%.7f", point.latitude, point.longitude)

    private fun parse(raw: String): LatLng? = runCatching {
        val parts = raw.trim().split(',')
        if (parts.size != 2) return@runCatching null
        val point = LatLng(parts[0].toDouble(), parts[1].toDouble())
        point.takeIf(::isValid)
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

    private fun isValid(point: LatLng): Boolean =
        point.latitude in -90.0..90.0 &&
            point.longitude in -180.0..180.0 &&
            !(point.latitude == 0.0 && point.longitude == 0.0)
}
