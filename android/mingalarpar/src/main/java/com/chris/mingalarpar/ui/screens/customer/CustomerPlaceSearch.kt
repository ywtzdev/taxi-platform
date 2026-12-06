package com.chris.mingalarpar.ui.screens.customer

import android.content.Context
import com.google.android.gms.maps.model.LatLng
import com.chris.mingalarpar.BuildConfig
import com.chris.mingalarpar.feature.locations.SavedLocationRepository
import com.chris.mingalarpar.utils.SessionEventGate
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.taxi.core.ui.screens.customer.YangonSearchPolicy

internal data class CustomerPlace(val name: String, val subtitle: String, val point: LatLng)

/** Saved data is app/backend/account scoped; only regional OSM data is shared. */
internal object CustomerPlaceSearch {
    private fun key(): String? {
        val owner = SessionEventGate.snapshot() ?: return null
        val value = BuildConfig.APPWRITE_ENDPOINT + "|" + BuildConfig.APPWRITE_PROJECT_ID + "|" + owner.userId.ifBlank { owner.phone }
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun cachedSaved(context: Context): List<CustomerPlace> {
        val owner = key() ?: return emptyList()
        val raw = context.getSharedPreferences("mingalar_saved_search_v1", Context.MODE_PRIVATE).getString(owner, "[]")
        return runCatching {
            val rows = JSONArray(raw)
            buildList {
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    val lat = row.getDouble("lat")
                    val lng = row.getDouble("lng")
                    if (lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0)
                        add(CustomerPlace(row.getString("name"), "သိမ်းထားသော နေရာ", LatLng(lat, lng)))
                }
            }
        }.getOrDefault(emptyList())
    }
    suspend fun refreshSaved(context: Context, epoch: String): List<CustomerPlace> = withContext(Dispatchers.IO) {
        SessionEventGate.requireCurrent(epoch)
        val owner = key() ?: error("SESSION_CLOSED")
        val rows = SavedLocationRepository.list().getOrThrow().map {
            CustomerPlace(it.name, "သိမ်းထားသော နေရာ", LatLng(it.latitude, it.longitude))
        }
        SessionEventGate.requireCurrent(epoch)
        check(owner == key())
        val encoded = JSONArray()
        rows.forEach { encoded.put(JSONObject().put("name", it.name).put("lat", it.point.latitude).put("lng", it.point.longitude)) }
        check(SessionEventGate.runIfCurrent(epoch) {
            check(owner == key())
            context.getSharedPreferences("mingalar_saved_search_v1", Context.MODE_PRIVATE).edit().putString(owner, encoded.toString()).apply()
        }) { "SESSION_CLOSED" }
        rows
    }
    fun savedMatches(query: String, saved: List<CustomerPlace>): List<CustomerPlace> = saved
        .map { it to YangonSearchPolicy.score(query, it.name, it.subtitle) }
        .filter { it.second >= 0 }.sortedBy { it.second }.map { it.first }
        .distinctBy { Triple(it.name, it.point.latitude, it.point.longitude) }.take(12)
    suspend fun search(context: Context, query: String, saved: List<CustomerPlace>, epoch: String): List<CustomerPlace> {
        SessionEventGate.requireCurrent(epoch)
        val rows = YangonSearchPolicy.savedFirst(savedMatches(query, saved)) { OfflineYangonPlaces.search(context, query) }
        SessionEventGate.requireCurrent(epoch)
        return rows
    }
}
