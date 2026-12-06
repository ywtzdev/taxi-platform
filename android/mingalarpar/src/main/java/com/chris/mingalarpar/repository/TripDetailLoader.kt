package com.chris.mingalarpar.repository

import com.taxi.core.models.RoutePoint
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.utils.AppwriteClient
import com.taxi.core.utils.TripAuditCodec
import com.chris.mingalarpar.utils.SessionEventGate
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

object TripDetailLoader {
    private val documentIds = ConcurrentHashMap<String, String>()
    private fun key(id: String) = SessionEventGate.snapshot()?.let { "${it.epoch}|$id" }
    fun clearSessionCache() = documentIds.clear()

    fun rememberDocumentId(customId: String, documentId: String) {
        if (customId.isNotBlank() && documentId.isNotBlank()) key(customId)?.let { documentIds[it] = documentId }
    }

    fun documentIdFor(receiptId: String): String? = key(receiptId)?.let { documentIds[it] }

    suspend fun load(trip: TripRecord): TripRecord {
        val owner = SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
        val documentId = documentIdFor(trip.id) ?: return trip
        val document = AppwriteClient.databases.getDocument(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_TRIPS,
            documentId = documentId
        )
        val data = document.data
        SessionEventGate.requireCurrent(owner.epoch)
        val storedOrderId = (data["customId"] as? String)?.takeIf { it.isNotBlank() } ?: document.id
        check(storedOrderId == trip.id && data["driverId"] == trip.driverId) {
            "Receipt detail belongs to another order or driver"
        }
        val extraPayload = TripAuditCodec.decode(data["extraChargesMap"] as? String)
        return trip.copy(
            routePath = parseRoute(data["routePath"] as? String),
            extraChargesMap = extraPayload.extraCounts,
            extraChargesRemovedMap = parseIntMap(data["extraChargesRemovedMap"] as? String),
            // A map refresh must not erase the settled receipt already on screen.
            fareAuditJson = trip.fareAuditJson.ifBlank { extraPayload.fareAuditJson },
            settlementVersion = trip.settlementVersion.ifBlank { extraPayload.settlementVersion }
        )
    }

    private fun parseRoute(raw: String?): List<RoutePoint> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { index ->
                val point = array.getJSONObject(index)
                RoutePoint(point.getDouble("lat"), point.getDouble("lng"))
            }
        }.getOrDefault(emptyList())
    }

    private fun parseIntMap(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            val output = mutableMapOf<String, Int>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                output[key] = json.optInt(key, 0)
            }
            output.toMap()
        }.getOrDefault(emptyMap())
    }
}
