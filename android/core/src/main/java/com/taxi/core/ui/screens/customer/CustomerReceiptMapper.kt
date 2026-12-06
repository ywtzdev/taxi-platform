package com.taxi.core.ui.screens.customer

import com.taxi.core.models.TripRecord
import com.taxi.core.models.RoutePoint
import com.taxi.core.utils.TripAuditCodec
import org.json.JSONObject
import org.json.JSONArray

/** Maps the exact authorized settlement record with the same codec as Driver receipts. */
object CustomerReceiptMapper {
    fun map(receipt: JSONObject): TripRecord {
        val data = mutableMapOf<String, Any>()
        val keys = receipt.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!receipt.isNull(key)) data[key] = receipt.get(key)
        }
        val documentId = receipt.getString("id")
            val routeList = mutableListOf<RoutePoint>()
            try {
                val rArrayStr = data["routePath"] as? String
                if (!rArrayStr.isNullOrEmpty()) {
                    val rArray = JSONArray(rArrayStr)
                    for (i in 0 until rArray.length()) {
                        val pt = rArray.getJSONObject(i)
                        routeList.add(RoutePoint(pt.getDouble("lat"), pt.getDouble("lng")))
                    }
                }
            } catch (_: Exception) {}

            val extraPayload = TripAuditCodec.decode(data["extraChargesMap"] as? String)

            val rmMap = mutableMapOf<String, Int>()
            try {
                val rmObjStr = data["extraChargesRemovedMap"] as? String
                if (!rmObjStr.isNullOrEmpty()) {
                    val rmObj = JSONObject(rmObjStr)
                    val keys = rmObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        rmMap[key] = rmObj.getInt(key)
                    }
                }
            } catch (_: Exception) {}

            return TripRecord(
                id = documentId,
                driverPhone = data["driverPhone"] as? String ?: "",
                driverName = data["driverName"] as? String ?: "",
                driverId = data["driverId"] as? String ?: "",
                carNo = data["carNo"] as? String ?: "",
                startPoint = data["startPoint"] as? String ?: "",
                endPoint = data["endPoint"] as? String ?: "",
                startLat = (data["startLat"] as? Number)?.toDouble() ?: 0.0,
                startLng = (data["startLng"] as? Number)?.toDouble() ?: 0.0,
                endLat = (data["endLat"] as? Number)?.toDouble() ?: 0.0,
                endLng = (data["endLng"] as? Number)?.toDouble() ?: 0.0,
                distance = (data["distance"] as? Number)?.toDouble() ?: 0.0,
                cost = (data["cost"] as? Number)?.toInt() ?: 0,
                date = data["date"] as? String ?: "",
                timestamp = (data["timestamp"] as? Number)?.toLong() ?: 0L,
                startTime = (data["startTime"] as? Number)?.toLong() ?: 0L,
                endTime = (data["endTime"] as? Number)?.toLong() ?: 0L,
                waitingFare = (data["waitingFare"] as? Number)?.toInt() ?: 0,
                distanceFare = (data["distanceFare"] as? Number)?.toInt() ?: 0,
                isManualTrip = data["isManualTrip"] as? Boolean ?: false,
                isDongOrder = data["isDongOrder"] as? Boolean ?: false,
                dongPrice = (data["dongPrice"] as? Number)?.toInt() ?: 0,
                visibleOrderId = data["visibleOrderId"] as? String ?: "",
                demandFare = (data["demandFare"] as? Number)?.toInt() ?: 0,
                locations = (data["locations"] as? Number)?.toInt() ?: 2,
                minusStops = (data["minusStops"] as? Number)?.toInt() ?: 0,
                minusDemandFare = (data["minusDemandFare"] as? Number)?.toInt() ?: 0,
                totalExtraChargesFare = (data["totalExtraChargesFare"] as? Number)?.toInt() ?: 0,
                serviceFee = (data["serviceFee"] as? Number)?.toInt() ?: 0,
                customServiceFee = (data["customServiceFee"] as? Number)?.toInt() ?: 0,
                appCommission = (data["appCommission"] as? Number)?.toInt() ?: 0,
                isAdminOrder = data["isAdminOrder"] as? Boolean ?: false,
                adminOrderCommission = (data["adminOrderCommission"] as? Number)?.toInt() ?: 0,
                domeFee = (data["domeFee"] as? Number)?.toInt() ?: 0,
                fareAuditJson = extraPayload.fareAuditJson,
                settlementVersion = extraPayload.settlementVersion,
                orderDisplayIdV2 = data["orderDisplayIdV2"] as? String ?: "",
                orderIdSchemeVersion = (data["orderIdSchemeVersion"] as? Number)?.toInt() ?: 0,
                routePath = routeList,
                extraChargesMap = extraPayload.extraCounts,
                extraChargesRemovedMap = rmMap
            )
    }
}
