package com.chris.mingalarpar.repository

import com.chris.mingalarpar.utils.AppwriteClient
import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

enum class PersonalReportRange(val displayLabel: String) {
    TODAY("Today"),
    WEEK("1W"),
    MONTH("1M"),
    THREE_MONTHS("3M"),
    SIX_MONTHS("6M")
}

data class PersonalReportSummary(
    val range: PersonalReportRange,
    val startAt: Long,
    val endAt: Long,

    val totalTrips: Int,
    val totalKilometers: Double,
    val appTrips: Int,
    val manualTrips: Int,
    val meterTrips: Int,
    val dongTrips: Int,

    val totalFare: Long,
    val appOrderFare: Long,
    val manualFare: Long,

    val appOrderDeductions: Long,
    val manualDeductions: Long,
    val totalDeductions: Long,

    val appOrderNetFare: Long,
    val manualNetFare: Long,
    val netFareAfterDeductions: Long,

    val appCommissionPaid: Long,
    val adminCommissionPaid: Long,
    val driverCommissionPaid: Long,
    val domeFeePaid: Long,
    val customCommissionReceiptOnly: Long
)

object PersonalReportRepository {
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 100
    private const val CACHE_MS = 60_000L

    private val reportFields = listOf(
        "distance",
        "cost",
        "timestamp",
        "isManualTrip",
        "isDongOrder",
        "appCommission",
        "serviceFee",
        "customServiceFee",
        "isAdminOrder",
        "adminOrderCommission",
        "domeFee"
    )

    private data class CacheEntry(
        val loadedAt: Long,
        val summary: PersonalReportSummary
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    fun clearSessionCache() = cache.clear()

    suspend fun load(
        phone: String,
        userId: String,
        range: PersonalReportRange,
        force: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): Result<PersonalReportSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val owner = SessionEventGate.snapshot() ?: error("SESSION_NOT_READY")
            val normalizedPhone = phone.trim()
            val normalizedUserId = userId.trim()

            require(normalizedPhone.isNotBlank() || normalizedUserId.isNotBlank()) {
                "User identity is unavailable."
            }

            val (startAt, endAt) = bounds(range, now)
            val cacheKey = "${owner.epoch}|$normalizedPhone|$normalizedUserId|${range.name}|$startAt"
            val cached = cache[cacheKey]

            if (!force && cached != null && now - cached.loadedAt < CACHE_MS) {
                SessionEventGate.requireCurrent(owner.epoch)
                return@runCatching cached.summary
            }

            val scopes = buildList {
                if (normalizedUserId.isNotBlank()) add("driverId" to normalizedUserId)
                if (normalizedPhone.isNotBlank()) add("driverPhone" to normalizedPhone)
            }

            var lastFailure: Throwable? = null
            var rows: List<Map<String, Any>>? = null

            for ((field, value) in scopes) {
                val serverFiltered = runCatching {
                    loadRows(
                        scopeField = field,
                        scopeValue = value,
                        startAt = startAt,
                        endAt = endAt,
                        serverTimeFilter = true
                    )
                }

                if (serverFiltered.isSuccess) {
                    rows = serverFiltered.getOrThrow()
                    break
                }

                lastFailure = serverFiltered.exceptionOrNull()

                // Scoped-only fallback is allowed when the compound timestamp
                // query is unavailable. There is NEVER a global TripRecord scan.
                val scopedOnly = runCatching {
                    loadRows(
                        scopeField = field,
                        scopeValue = value,
                        startAt = startAt,
                        endAt = endAt,
                        serverTimeFilter = false
                    )
                }

                if (scopedOnly.isSuccess) {
                    rows = scopedOnly.getOrThrow()
                    break
                }

                lastFailure = scopedOnly.exceptionOrNull()
            }

            val scopedRows = rows
                ?: throw (
                    lastFailure
                        ?: IllegalStateException("Personal report query is unavailable.")
                )

            val summary = aggregate(scopedRows, range, startAt, endAt)
            SessionEventGate.requireCurrent(owner.epoch)
            cache[cacheKey] = CacheEntry(now, summary)
            summary
        }
    }

    private suspend fun loadRows(
        scopeField: String,
        scopeValue: String,
        startAt: Long,
        endAt: Long,
        serverTimeFilter: Boolean
    ): List<Map<String, Any>> {
        val output = ArrayList<Map<String, Any>>()
        var offset = 0

        repeat(MAX_PAGES) {
            val queries = mutableListOf(
                Query.equal(scopeField, scopeValue)
            )

            if (serverTimeFilter) {
                queries += Query.greaterThan("timestamp", startAt - 1L)
                queries += Query.lessThan("timestamp", endAt)
                queries += Query.orderDesc("timestamp")
            }

            queries += Query.limit(PAGE_SIZE)
            queries += Query.offset(offset)
            queries += Query.select(reportFields)

            val page = AppwriteClient.databases.listDocuments(
                databaseId = AppwriteClient.DATABASE_ID,
                collectionId = AppwriteClient.COL_TRIPS,
                queries = queries
            )

            page.documents.forEach { document ->
                val row = document.data
                val timestamp = (row["timestamp"] as? Number)?.toLong() ?: 0L

                if (serverTimeFilter || timestamp in startAt until endAt) {
                    output += row
                }
            }

            if (page.documents.size < PAGE_SIZE) {
                return output
            }

            offset += page.documents.size
        }

        throw IllegalStateException(
            "Personal report exceeded the bounded 10,000-trip window. Narrow the time range."
        )
    }

    private fun aggregate(
        rows: List<Map<String, Any>>,
        range: PersonalReportRange,
        startAt: Long,
        endAt: Long
    ): PersonalReportSummary {
        var totalKm = 0.0

        var totalFare = 0L
        var appOrderFare = 0L
        var manualFare = 0L

        var appTrips = 0
        var manualTrips = 0
        var meterTrips = 0
        var dongTrips = 0

        var appOrderDeductions = 0L
        var manualDeductions = 0L

        var appCommission = 0L
        var adminCommission = 0L
        var driverCommission = 0L
        var domeFeePaid = 0L
        var customCommission = 0L

        rows.forEach { row ->
            val manual = row["isManualTrip"] as? Boolean ?: false
            val dong = row["isDongOrder"] as? Boolean ?: false
            val adminOrder = row["isAdminOrder"] as? Boolean ?: false

            val fare =
                ((row["cost"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)

            val rowAppCommission =
                ((row["appCommission"] as? Number)?.toLong() ?: 0L)
                    .coerceAtLeast(0L)

            val rowAdminCommission =
                ((row["adminOrderCommission"] as? Number)?.toLong() ?: 0L)
                    .coerceAtLeast(0L)

            val rowDriverCommission =
                ((row["serviceFee"] as? Number)?.toLong() ?: 0L)
                    .coerceAtLeast(0L)

            val rowCustomCommission =
                ((row["customServiceFee"] as? Number)?.toLong() ?: 0L)
                    .coerceAtLeast(0L)

            val rowDomeFee =
                ((row["domeFee"] as? Number)?.toLong() ?: 0L)
                    .coerceAtLeast(0L)

            totalKm +=
                ((row["distance"] as? Number)?.toDouble() ?: 0.0)
                    .coerceAtLeast(0.0)

            totalFare += fare

            if (manual) {
                manualTrips++
                manualFare += fare
            } else {
                appTrips++
                appOrderFare += fare
            }

            if (dong) {
                dongTrips++
            } else {
                meterTrips++
            }

            /*
             * Historical wallet deduction is reconstructed from values persisted
             * with that settled TripRecord. Current pricing settings are not used.
             *
             * Manual:
             *   App Commission + Admin Commission
             *
             * App Dong:
             *   App Commission + Dome Fee +
             *   (Admin Commission for admin order, otherwise Driver Commission)
             *
             * App Admin:
             *   App Commission + Admin Commission
             *
             * App normal:
             *   App Commission + Driver Commission
             *
             * customServiceFee is receipt-only and is NOT wallet deduction.
             */
            val rowDeduction = when {
                manual -> {
                    rowAppCommission + rowAdminCommission
                }

                dong -> {
                    rowAppCommission +
                        rowDomeFee +
                        if (adminOrder) rowAdminCommission else rowDriverCommission
                }

                adminOrder -> {
                    rowAppCommission + rowAdminCommission
                }

                else -> {
                    rowAppCommission + rowDriverCommission
                }
            }

            if (manual) {
                manualDeductions += rowDeduction
            } else {
                appOrderDeductions += rowDeduction
            }

            appCommission += rowAppCommission

            if (manual || adminOrder) {
                adminCommission += rowAdminCommission
            }

            if (!manual && !adminOrder) {
                driverCommission += rowDriverCommission
            }

            if (!manual && dong) {
                domeFeePaid += rowDomeFee
            }

            customCommission += rowCustomCommission
        }

        val totalDeductions = appOrderDeductions + manualDeductions
        val appOrderNetFare = appOrderFare - appOrderDeductions
        val manualNetFare = manualFare - manualDeductions

        return PersonalReportSummary(
            range = range,
            startAt = startAt,
            endAt = endAt,

            totalTrips = rows.size,
            totalKilometers = totalKm,
            appTrips = appTrips,
            manualTrips = manualTrips,
            meterTrips = meterTrips,
            dongTrips = dongTrips,

            totalFare = totalFare,
            appOrderFare = appOrderFare,
            manualFare = manualFare,

            appOrderDeductions = appOrderDeductions,
            manualDeductions = manualDeductions,
            totalDeductions = totalDeductions,

            appOrderNetFare = appOrderNetFare,
            manualNetFare = manualNetFare,
            netFareAfterDeductions = totalFare - totalDeductions,

            appCommissionPaid = appCommission,
            adminCommissionPaid = adminCommission,
            driverCommissionPaid = driverCommission,
            domeFeePaid = domeFeePaid,
            customCommissionReceiptOnly = customCommission
        )
    }

    private fun bounds(
        range: PersonalReportRange,
        now: Long
    ): Pair<Long, Long> {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
        }

        val startAt = when (range) {
            PersonalReportRange.TODAY -> {
                calendar.set(Calendar.HOUR_OF_DAY, 0)
                calendar.set(Calendar.MINUTE, 0)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
                calendar.timeInMillis
            }

            PersonalReportRange.WEEK -> {
                calendar.add(Calendar.DAY_OF_YEAR, -7)
                calendar.timeInMillis
            }

            PersonalReportRange.MONTH -> {
                calendar.add(Calendar.MONTH, -1)
                calendar.timeInMillis
            }

            PersonalReportRange.THREE_MONTHS -> {
                calendar.add(Calendar.MONTH, -3)
                calendar.timeInMillis
            }

            PersonalReportRange.SIX_MONTHS -> {
                calendar.add(Calendar.MONTH, -6)
                calendar.timeInMillis
            }
        }

        return startAt to (now + 1L)
    }
}
