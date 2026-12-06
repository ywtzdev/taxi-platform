package com.christayza.pickuptaxi.ui.screens.customer

import android.content.Context
import com.google.android.gms.maps.model.LatLng
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.christayza.pickuptaxi.feature.locations.SavedLocation
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.taxi.core.ui.screens.customer.YangonSearchPolicy

internal data class CustomerPlace(val name: String, val subtitle: String, val point: LatLng)
internal data class CustomerPlaceSuggestion(val name: String, val subtitle: String, val point: LatLng? = null, val placeId: String? = null)
internal class CustomerPlaceSearchSession

// No Places, geocoder, ORS, HTTP or business-function calls.
internal object CustomerPlaceSearch {
    private fun cleanName(value: String) = value.trim().take(160).takeUnless {
        it.isBlank() || it.equals("Current Location", true) || it.equals("Pinned location", true) || it.equals("Selected location", true)
    }
    fun coordinateName(point: LatLng): String = String.format(Locale.US, "%.5f, %.5f", point.latitude, point.longitude)
    private fun valid(point: LatLng) = point.latitude.isFinite() && point.longitude.isFinite() && point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0
    private fun parsePoint(row: JSONObject): LatLng? {
        val p = LatLng(row.optDouble("lat", Double.NaN), row.optDouble("lng", Double.NaN))
        return p.takeIf { valid(it) }
    }
    fun offlineSavedLocations(context: Context): List<SavedLocation> {
        val key = ownerKey() ?: return emptyList()
        val cached = context.getSharedPreferences("callme_saved_search_v2", Context.MODE_PRIVATE).getString(key, null)
        val data = cached?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyList()
        val rows = data.optJSONArray("locations") ?: JSONArray()
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val p = parsePoint(row) ?: return@mapNotNull null
            val name = cleanName(row.optString("name")) ?: return@mapNotNull null
            SavedLocation(row.optString("id"), name, p.latitude, p.longitude, "", row.optBoolean("featured"))
        }
    }
    fun cacheSavedRows(rows: List<SavedLocation>, replace: Boolean = true, epoch: String) {
        val context = SessionEventGate.appContext() ?: return
        SessionEventGate.runIfCurrent(epoch) {
            synchronized(this) {
                val values = if (replace) rows else (offlineSavedLocations(context).filterNot { old -> rows.any { it.id == old.id } } + rows)
                writeSavedCache(context, values)
            }
        }
    }
    fun cacheSavedUpsert(row: SavedLocation, epoch: String) = cacheSavedRows(listOf(row), replace = false, epoch = epoch)
    fun cacheSavedDelete(id: String, epoch: String) {
        val context = SessionEventGate.appContext() ?: return
        SessionEventGate.runIfCurrent(epoch) {
            synchronized(this) { writeSavedCache(context, offlineSavedLocations(context).filterNot { it.id == id }) }
        }
    }
    private fun writeSavedCache(context: Context, rows: List<SavedLocation>) {
        val out = JSONArray()
        rows.filter { it.id.isNotBlank() && it.name.isNotBlank() && valid(LatLng(it.latitude, it.longitude)) }.forEach {
            out.put(JSONObject().put("id", it.id).put("name", it.name).put("lat", it.latitude).put("lng", it.longitude).put("featured", it.featured))
        }
        val key = ownerKey() ?: return
        context.getSharedPreferences("callme_saved_search_v2", Context.MODE_PRIVATE).edit()
            .putString(key, JSONObject().put("schema", 2).put("savedAtMillis", System.currentTimeMillis()).put("locations", out).toString()).apply()
    }
    fun cachedSaved(context: Context): List<CustomerPlace> = runCatching { offlineSavedLocations(context).map {
        CustomerPlace(it.name, "သိမ်းထားသော နေရာ • Offline", LatLng(it.latitude, it.longitude))
    } }.getOrDefault(emptyList())
    suspend fun refreshSaved(context: Context, epoch: String): List<CustomerPlace> = withContext(Dispatchers.IO) {
        SessionEventGate.requireCurrent(epoch)
        com.christayza.pickuptaxi.feature.locations.SavedLocationRepository.list().getOrThrow()
        SessionEventGate.requireCurrent(epoch)
        offlineSavedLocations(context).map { CustomerPlace(it.name, "သိမ်းထားသော နေရာ • Offline", LatLng(it.latitude, it.longitude)) }
    }
    fun localMatches(query: String, rows: List<CustomerPlace>): List<CustomerPlaceSuggestion> = rows
        .map { it to YangonSearchPolicy.score(query, it.name, it.subtitle) }.filter { it.second >= 0 }
        .sortedBy { it.second }.map { it.first }.distinctBy { coordinateName(it.point) }.take(8)
        .map { CustomerPlaceSuggestion(it.name, it.subtitle, it.point) }
    suspend fun predictions(context: Context, query: String, point: LatLng, epoch: String, session: CustomerPlaceSearchSession): List<CustomerPlaceSuggestion> {
        SessionEventGate.requireCurrent(epoch)
        val saved = localMatches(query, cachedSaved(context))
        val rows = YangonSearchPolicy.savedFirst(saved) {
            OfflineYangonPlaces.search(context, query).map { CustomerPlaceSuggestion(it.name, it.subtitle, it.point) }
        }
        SessionEventGate.requireCurrent(epoch)
        return rows
    }
    suspend fun resolveSuggestion(context: Context, row: CustomerPlaceSuggestion, epoch: String, session: CustomerPlaceSearchSession): CustomerPlace {
        SessionEventGate.requireCurrent(epoch)
        val p = row.point ?: error("OFFLINE_COORDINATES_MISSING")
        check(valid(p)); return CustomerPlace(row.name, row.subtitle, p)
    }
    suspend fun resolveName(context: Context, point: LatLng, epoch: String): String {
        if (!SessionEventGate.isCurrent(epoch)) return coordinateName(point)
        val nearby = try { OfflineYangonPlaces.nearbyName(context, point) }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { null }
        return if (SessionEventGate.isCurrent(epoch)) nearby ?: coordinateName(point) else coordinateName(point)
    }
    fun searchError(error: Throwable): String = "ဖုန်းထဲက ရန်ကုန်နေရာစာရင်းကို ဖွင့်မရသေးပါ။ Offline data ပါသည့် APK ကို စစ်ပါ။"
    fun frequent(context: Context): List<CustomerPlace> {
        val owner = ownerKey() ?: return emptyList()
        val raw = context.getSharedPreferences("callme_place_frequency_v1", Context.MODE_PRIVATE).getString(owner, "[]")
        val rows = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optLong("count", 0) > 0 && parsePoint(it) != null && cleanName(it.optString("name")) != null }
            .sortedWith(compareByDescending<JSONObject> { it.optLong("count", 0) }.thenByDescending { it.optLong("last", 0) })
            .take(5).mapNotNull { row -> parsePoint(row)?.let { CustomerPlace(row.optString("name"), row.optString("subtitle"), it) } }
    }
    private fun rememberFrequency(context: Context, place: CustomerPlace, epoch: String) {
        val owner = ownerKey() ?: return
        SessionEventGate.runIfCurrent(epoch) {
            synchronized(this) {
                val prefs = context.getSharedPreferences("callme_place_frequency_v1", Context.MODE_PRIVATE)
                val rows = runCatching { JSONArray(prefs.getString(owner, "[]")) }.getOrDefault(JSONArray())
                val items = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.toMutableList()
                fun matches(row: JSONObject): Boolean {
                    val p = parsePoint(row) ?: return false
                    return kotlin.math.abs(p.latitude - place.point.latitude) < 0.0001 &&
                        kotlin.math.abs(p.longitude - place.point.longitude) < 0.0001
                }
                val old = items.firstOrNull { matches(it) }
                items.removeAll { matches(it) }
                items.add(JSONObject().put("name", place.name).put("subtitle", place.subtitle)
                    .put("lat", place.point.latitude).put("lng", place.point.longitude)
                    .put("count", (old?.optLong("count", 0) ?: 0L).coerceIn(0L, Long.MAX_VALUE - 1L) + 1L)
                    .put("last", System.currentTimeMillis()))
                val out = JSONArray()
                items.sortedWith(compareByDescending<JSONObject> { it.optLong("count", 0) }.thenByDescending { it.optLong("last", 0) })
                    .forEach { out.put(it) }
                prefs.edit().putString(owner, out.toString()).apply()
            }
        }
    }
    private fun ownerKey(): String? {
        val owner = SessionEventGate.snapshot() ?: return null
        val identity = owner.userId.ifBlank { owner.phone }
        if (identity.isBlank()) return null
        val backendOwner = com.christayza.pickuptaxi.BuildConfig.APPWRITE_ENDPOINT + "|" +
            com.christayza.pickuptaxi.BuildConfig.APPWRITE_PROJECT_ID + "|" + identity + "|" + owner.role
        return MessageDigest.getInstance("SHA-256").digest(backendOwner.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun recent(context: Context): List<CustomerPlace> {
        val owner = ownerKey() ?: return emptyList()
        val rows = runCatching { JSONArray(context.getSharedPreferences("callme_place_recent_v1", Context.MODE_PRIVATE).getString(owner,"[]")) }.getOrDefault(JSONArray())
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val name = cleanName(row.optString("name")) ?: return@mapNotNull null
            val p = parsePoint(row) ?: return@mapNotNull null
            if (!valid(p)) null else CustomerPlace(name,row.optString("subtitle").take(240),p)
        }.take(12)
    }
    fun rememberSelection(context: Context, place: CustomerPlace, epoch: String) {
        if (!SessionEventGate.isCurrent(epoch) || !valid(place.point) || cleanName(place.name) == null) return
        val owner = ownerKey() ?: return
        rememberFrequency(context, place, epoch)
        val items = (listOf(place) + recent(context).filterNot { it.name.equals(place.name,true) &&
            kotlin.math.abs(it.point.latitude-place.point.latitude)<0.0001 && kotlin.math.abs(it.point.longitude-place.point.longitude)<0.0001 }).take(12)
        val rows = JSONArray()
        items.forEach { rows.put(JSONObject().put("name",it.name).put("subtitle",it.subtitle).put("lat",it.point.latitude).put("lng",it.point.longitude)) }
        SessionEventGate.runIfCurrent(epoch) {
            context.getSharedPreferences("callme_place_recent_v1",Context.MODE_PRIVATE).edit().putString(owner,rows.toString()).apply()
        }
    }
}
