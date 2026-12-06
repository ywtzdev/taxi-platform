package com.christayza.pickuptaxi.ui.screens.customer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.google.android.gms.maps.model.LatLng
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.taxi.core.ui.screens.customer.YangonSearchPolicy

/** Licensed regional data only; never contains either app's saved locations. */
internal object OfflineYangonPlaces {
    @Volatile private var opened: SQLiteDatabase? = null
    private fun database(context: Context): SQLiteDatabase = opened ?: synchronized(this) {
        opened ?: run {
            val meta = context.assets.open("callme_yangon_offline.json").bufferedReader().use { JSONObject(it.readText()) }
            check(meta.optString("region") == "MM-06" && meta.optInt("schema") == 1)
            val expected = meta.getString("sha256")
            check(Regex("[a-f0-9]{64}").matches(expected))
            val target = context.getDatabasePath("yangon_places_" + expected.take(20) + ".db")
            target.parentFile?.mkdirs()
            fun digest(file: File): String {
                val md = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
                }
                return md.digest().joinToString("") { "%02x".format(Locale.US, it.toInt() and 255) }
            }
            if (!target.isFile || digest(target) != expected) {
                val tmp = File(target.path + ".partial")
                context.assets.open("callme_yangon_places.db").use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(digest(tmp) == expected) { "REGIONAL_INDEX_CHECKSUM_FAILED" }
                check(tmp.renameTo(target)) { "REGIONAL_INDEX_INSTALL_FAILED" }
            }
            SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READONLY).also { db ->
                db.rawQuery("SELECT value FROM metadata WHERE key='region'", null).use {
                    check(it.moveToFirst() && it.getString(0) == "MM-06")
                }
                opened = db
            }
        }
    }
    suspend fun prepare(context: Context) = withContext(Dispatchers.IO) { database(context); Unit }
    private fun encoded(query: String): String = "u" + query.toByteArray(Charsets.UTF_8)
        .joinToString("") { "%02x".format(Locale.US, it.toInt() and 255) } + "*"
    suspend fun search(context: Context, query: String): List<CustomerPlace> = withContext(Dispatchers.IO) {
        val n = YangonSearchPolicy.normalized(query)
        if (n.isBlank()) return@withContext emptyList()
        val terms = YangonSearchPolicy.queryExpansions(query).joinToString(" OR ") { encoded(it) }
        // Bound candidates AFTER promoting major named areas. Never rank only the
        // first twelve alphabetic bus-stop rows: that hid Hledan/Hlaing entirely.
        val sql = "SELECT p.name,p.subtitle,p.lat,p.lng FROM lookup JOIN places p ON p.id=lookup.place_id " +
            "WHERE lookup.terms MATCH ? ORDER BY CASE WHEN p.norm IN ('လှည်းတန်း','လှည်းကူးမြို့','လှိုင်','လှိုင်သာယာ') THEN 0 ELSE 1 END," +
            "CASE WHEN p.subtitle LIKE '% • town%' OR p.subtitle LIKE '% • suburb%' OR p.subtitle LIKE '% • city%' THEN 0 ELSE 1 END," +
            "p.priority DESC,p.name LIMIT 512"
        val rows = database(context).rawQuery(sql, arrayOf(terms)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(CustomerPlace(cursor.getString(0), cursor.getString(1), LatLng(cursor.getDouble(2), cursor.getDouble(3))))
            }
        }.sortedWith(compareBy<CustomerPlace> {
            YangonSearchPolicy.score(query, it.name, it.subtitle).let { score -> if (score < 0) 4 else score }
        }.thenByDescending { YangonSearchPolicy.importance(it.name, it.subtitle) }.thenBy { it.name })
        val uniqueCoordinates = rows.distinctBy { Triple(YangonSearchPolicy.normalized(it.name), it.point.latitude, it.point.longitude) }
        // Diversity first, then other branches. Coordinates are never fabricated or merged.
        val firstNames = uniqueCoordinates.distinctBy { YangonSearchPolicy.normalized(it.name) }
        (firstNames + uniqueCoordinates.filterNot { it in firstNames }).take(12)
    }
    suspend fun nearbyName(context: Context, point: LatLng): String? = withContext(Dispatchers.IO) {
        val sql = "SELECT name,lat,lng FROM places WHERE lat BETWEEN ? AND ? AND lng BETWEEN ? AND ? LIMIT 200"
        val params = arrayOf((point.latitude - 0.001).toString(), (point.latitude + 0.001).toString(), (point.longitude - 0.001).toString(), (point.longitude + 0.001).toString())
        var best: String? = null
        var distance = 60.0
        database(context).rawQuery(sql, params).use { c ->
            while (c.moveToNext()) {
                val dy = (c.getDouble(1) - point.latitude) * 111195.0
                val dx = (c.getDouble(2) - point.longitude) * 111195.0 * kotlin.math.cos(Math.toRadians(point.latitude))
                val d = kotlin.math.sqrt(dx * dx + dy * dy)
                if (d < distance) { distance = d; best = c.getString(0) }
            }
        }
        best?.let { "$it အနီး" }
    }
}
