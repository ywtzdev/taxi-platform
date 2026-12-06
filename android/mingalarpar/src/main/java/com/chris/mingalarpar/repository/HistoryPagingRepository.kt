package com.chris.mingalarpar.repository

import com.taxi.core.models.RideOrder
import com.taxi.core.models.TripRecord
import com.chris.mingalarpar.utils.AppwriteClient
import com.taxi.core.utils.TripAuditCodec
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 *
 * Independent, on-demand history paging. This intentionally does not enlarge the
 * realtime/current-order caches used by the meter/dashboard. Screens request the
 * next page only after the user opens history, scrolls, or explicitly searches.
 */
object HistoryPagingRepository {
    const val PAGE_SIZE = 30

    data class OrderPage(
        val items: List<RideOrder>,
        val nextCursorDocumentId: String?,
        val hasMore: Boolean
    )

    data class TripPage(
        val items: List<TripRecord>,
        val nextCursorDocumentId: String?,
        val hasMore: Boolean
    )

    suspend fun loadOrdersPage(
        afterDocumentId: String?,
        beforeTimestamp: Long? = null,
        creatorPhone: String? = null,
        pageSize: Int = PAGE_SIZE
    ): OrderPage = withContext(Dispatchers.IO) {
        val bounded = pageSize.coerceIn(10, 100)

        suspend fun request(includeCreatorFilter: Boolean, useCursor: Boolean) = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_ORDERS,
            queries = buildList {
                if (includeCreatorFilter && !creatorPhone.isNullOrBlank()) {
                    add(Query.equal("createdBy", creatorPhone.trim()))
                }
                if (!useCursor && beforeTimestamp != null && beforeTimestamp > 0L) {
                    add(Query.lessThan("timestamp", beforeTimestamp))
                }
                add(Query.orderDesc("timestamp"))
                if (useCursor && !afterDocumentId.isNullOrBlank()) add(Query.cursorAfter(afterDocumentId))
                add(Query.limit(bounded))
            }
        )

        // Some restored environments may not have a historical createdBy index.
        // Fail open to a paged unfiltered scan, then filter locally. The cursor still
        // advances on the server page, so the caller can eventually reach all data.
        val result = if (!creatorPhone.isNullOrBlank()) {
            runCatching { request(includeCreatorFilter = true, useCursor = !afterDocumentId.isNullOrBlank()) }
                .recoverCatching { request(includeCreatorFilter = true, useCursor = false) }
                .recoverCatching { request(includeCreatorFilter = false, useCursor = !afterDocumentId.isNullOrBlank()) }
                .getOrElse { request(includeCreatorFilter = false, useCursor = false) }
        } else {
            runCatching { request(includeCreatorFilter = false, useCursor = !afterDocumentId.isNullOrBlank()) }
                .getOrElse { request(includeCreatorFilter = false, useCursor = false) }
        }

        val rows = result.documents
        val mapped = rows.map { document ->
            OrderDocumentMapper.fromWire(document.data, document.id)
        }.let { orders ->
            if (creatorPhone.isNullOrBlank()) orders
            else orders.filter { it.createdBy.trim() == creatorPhone.trim() }
        }

        OrderPage(
            items = mapped,
            nextCursorDocumentId = rows.lastOrNull()?.id,
            hasMore = rows.size >= bounded
        )
    }

    suspend fun loadTripsPage(
        afterDocumentId: String?,
        beforeTimestamp: Long? = null,
        driverPhone: String? = null,
        pageSize: Int = PAGE_SIZE
    ): TripPage = withContext(Dispatchers.IO) {
        val bounded = pageSize.coerceIn(10, 100)
        val serverCursor = afterDocumentId?.let { TripDetailLoader.documentIdFor(it) ?: it }

        suspend fun request(includeDriverFilter: Boolean, useCursor: Boolean) = AppwriteClient.databases.listDocuments(
            databaseId = AppwriteClient.DATABASE_ID,
            collectionId = AppwriteClient.COL_TRIPS,
            queries = buildList {
                if (includeDriverFilter && !driverPhone.isNullOrBlank()) {
                    add(Query.equal("driverPhone", driverPhone.trim()))
                }
                if (!useCursor && beforeTimestamp != null && beforeTimestamp > 0L) {
                    add(Query.lessThan("timestamp", beforeTimestamp))
                }
                add(Query.orderDesc("timestamp"))
                if (useCursor && !afterDocumentId.isNullOrBlank()) add(Query.cursorAfter(requireNotNull(serverCursor)))
                add(Query.limit(bounded))
            }
        )

        val result = if (!driverPhone.isNullOrBlank()) {
            runCatching { request(includeDriverFilter = true, useCursor = !afterDocumentId.isNullOrBlank()) }
                .recoverCatching { request(includeDriverFilter = true, useCursor = false) }
                .recoverCatching { request(includeDriverFilter = false, useCursor = !afterDocumentId.isNullOrBlank()) }
                .getOrElse { request(includeDriverFilter = false, useCursor = false) }
        } else {
            runCatching { request(includeDriverFilter = false, useCursor = !afterDocumentId.isNullOrBlank()) }
                .getOrElse { request(includeDriverFilter = false, useCursor = false) }
        }

        val rows = result.documents
        val mapped = rows.map { document -> mapTrip(document.data, document.id) }
            .let { trips ->
                if (driverPhone.isNullOrBlank()) trips
                else trips.filter { it.driverPhone.trim() == driverPhone.trim() }
            }

        TripPage(
            items = mapped,
            nextCursorDocumentId = rows.lastOrNull()?.id,
            hasMore = rows.size >= bounded
        )
    }

    private fun mapTrip(data: Map<String, Any>, documentId: String): TripRecord {
        val receiptId = (data["customId"] as? String)?.takeIf { it.isNotBlank() } ?: documentId
        TripDetailLoader.rememberDocumentId(receiptId, documentId)
        val audit = TripAuditCodec.decode(data["extraChargesMap"] as? String)
        return TripRecord(
        id = receiptId,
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
        appCommission = (data["appCommission"] as? Number)?.toInt() ?: 0,
        customServiceFee = (data["customServiceFee"] as? Number)?.toInt() ?: 0,
        isAdminOrder = data["isAdminOrder"] as? Boolean ?: false,
        adminOrderCommission = (data["adminOrderCommission"] as? Number)?.toInt() ?: 0,
        domeFee = (data["domeFee"] as? Number)?.toInt() ?: 0,
        orderDisplayIdV2 = data["orderDisplayIdV2"] as? String ?: "",
        orderIdSchemeVersion = (data["orderIdSchemeVersion"] as? Number)?.toInt() ?: 0,
        fareAuditJson = audit.fareAuditJson,
        settlementVersion = audit.settlementVersion,
        extraChargesMap = audit.extraCounts
        )
    }
}
