package com.christayza.pickuptaxi.repository

import com.taxi.core.models.RoutePoint
import com.taxi.core.models.TripRecord
import com.christayza.pickuptaxi.utils.AppwriteClient
import com.taxi.core.utils.TripAuditCodec
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

object TripDetailLoader {
    private val documentIds = ConcurrentHashMap<String, String>()

    fun rememberDocumentId(customId: String, documentId: String) {
        if (customId.isNotBlank() && documentId.isNotBlank()) documentIds[customId] = documentId
    }

    suspend fun load(trip: TripRecord): TripRecord {
        val documentId = documentIds[trip.id] ?: return trip
        val document = AppwriteClient.databases.getDocument(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_TRIPS,
            documentId = documentId
        )
        val data = document.data
        val extraPayload = TripAuditCodec.decode(data["extraChargesMap"] as? String)
        return trip.copy(
            routePath = parseRoute(data["routePath"] as? String),
            extraChargesMap = extraPayload.extraCounts,
            extraChargesRemovedMap = parseIntMap(data["extraChargesRemovedMap"] as? String),
            fareAuditJson = extraPayload.fareAuditJson,
            settlementVersion = extraPayload.settlementVersion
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
