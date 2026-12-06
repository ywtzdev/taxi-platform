package com.christayza.pickuptaxi.repository
import kotlinx.coroutines.withTimeout

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.feature.reports.domain.CommissionReportMetrics
import com.christayza.pickuptaxi.feature.reports.domain.ComprehensiveReport
import com.christayza.pickuptaxi.feature.reports.domain.DirectTransferReportMetrics
import com.christayza.pickuptaxi.feature.reports.domain.OrderReportMetrics
import com.christayza.pickuptaxi.feature.reports.domain.RedeemReportMetrics
import com.christayza.pickuptaxi.feature.reports.domain.ReportDetailCategory
import com.christayza.pickuptaxi.feature.reports.domain.ReportDetailPage
import com.christayza.pickuptaxi.feature.reports.domain.ReportDetailRow
import com.christayza.pickuptaxi.feature.reports.domain.ReportMetric
import com.christayza.pickuptaxi.feature.reports.domain.ReportRankRow
import com.christayza.pickuptaxi.feature.reports.domain.ReportTimelineRow
import com.christayza.pickuptaxi.feature.reports.domain.WalletFlowMetrics
import com.christayza.pickuptaxi.feature.reports.domain.WithdrawalReportMetrics
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

object ComprehensiveReportRepository {
    suspend fun loadSummary(startAt: Long, endAt: Long): Result<ComprehensiveReport> = try {
        val result = withTimeout(45_000L) { V39BusinessApi.call(
            action = "REPORT_SUMMARY",
            payload = JSONObject()
                .put("startAt", startAt)
                .put("endAt", endAt)
        ) }
        Result.success(parseSummary(result))
    } catch (cancelled: CancellationException) {
        // Cancellation is lifecycle control, not a report error. Re-throw it so
        // Compose never renders "The coroutine scope left the composition".
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    suspend fun loadDetails(
        category: ReportDetailCategory,
        startAt: Long,
        endAt: Long,
        cursor: String = "",
        limit: Int = 100
    ): Result<ReportDetailPage> = try {
        val result = withTimeout(45_000L) { V39BusinessApi.call(
            action = "REPORT_DETAILS",
            payload = JSONObject()
                .put("category", category.wireName)
                .put("startAt", startAt)
                .put("endAt", endAt)
                .put("cursor", cursor)
                .put("limit", limit.coerceIn(20, 200))
        ) }
        Result.success(
            ReportDetailPage(
                rows = result.optJSONArray("rows").objects().map(::detailRow),
                nextCursor = result.optString("nextCursor"),
                hasMore = result.optBoolean("hasMore", false),
                totalCount = result.optInt("totalCount", 0)
            )
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private fun parseSummary(result: JSONObject): ComprehensiveReport {
        val wallet = result.optJSONObject("walletFlow") ?: JSONObject()
        val deposits = wallet.optJSONObject("kpayDeposits") ?: JSONObject()
        val redeemInflow = wallet.optJSONObject("redeemInflow") ?: JSONObject()
        val cashOutflow = wallet.optJSONObject("cashWithdrawals") ?: JSONObject()
        val withdrawal = result.optJSONObject("withdrawals") ?: JSONObject()
        val redeem = result.optJSONObject("redeems") ?: JSONObject()
        val commission = result.optJSONObject("commissions") ?: JSONObject()
        val order = result.optJSONObject("orders") ?: JSONObject()
        val direct = result.optJSONObject("directTransfers")

        return ComprehensiveReport(
            startAt = result.optLong("startAt"),
            endAt = result.optLong("endAt"),
            generatedAt = result.optLong("generatedAt"),
            walletFlow = WalletFlowMetrics(
                kpayDeposits = metric(deposits),
                redeemInflow = metric(redeemInflow),
                cashWithdrawals = metric(cashOutflow)
            ),
            depositPending = metric(result.optJSONObject("depositPending")),
            depositRejected = metric(result.optJSONObject("depositRejected")),
            withdrawals = WithdrawalReportMetrics(
                requested = metric(withdrawal.optJSONObject("requested")),
                approved = metric(withdrawal.optJSONObject("approved")),
                pending = metric(withdrawal.optJSONObject("pending")),
                rejected = metric(withdrawal.optJSONObject("rejected"))
            ),
            redeems = RedeemReportMetrics(
                generated = metric(redeem.optJSONObject("generated")),
                usedCodes = metric(redeem.optJSONObject("usedCodes")),
                unusedCodes = metric(redeem.optJSONObject("unusedCodes")),
                actualWalletInflow = metric(redeem.optJSONObject("actualWalletInflow"))
            ),
            commissions = CommissionReportMetrics(
                appEarned = commission.optLong("appEarned"),
                adminEarned = commission.optLong("adminEarned"),
                adminCleared = commission.optLong("adminCleared"),
                adminPendingClear = commission.optLong("adminPendingClear"),
                adminOutstandingCurrent = commission.optLong("adminOutstandingCurrent")
            ),
            orders = OrderReportMetrics(
                createdOrders = order.optInt("createdOrders"),
                cancelledOrders = order.optInt("cancelledOrders"),
                completedTrips = order.optInt("completedTrips"),
                appTrips = order.optInt("appTrips"),
                manualTrips = order.optInt("manualTrips")
            ),
            topOrderCreators = result.optJSONArray("topOrderCreators").objects().map(::rankRow),
            topAllTripDrivers = result.optJSONArray("topAllTripDrivers").objects().map(::rankRow),
            topAppOrderDrivers = result.optJSONArray("topAppOrderDrivers").objects().map(::rankRow),
            appOrderDrivers = result.optJSONArray("appOrderDrivers").objects().map(::rankRow),
            timeline = result.optJSONArray("timeline").objects().map(::timelineRow),
            directTransfers = direct?.let {
                DirectTransferReportMetrics(
                    deposits = metric(it.optJSONObject("deposits")),
                    withdrawals = metric(it.optJSONObject("withdrawals"))
                )
            }
        )
    }

    private fun metric(value: JSONObject?): ReportMetric = ReportMetric(
        count = value?.optInt("count", 0) ?: 0,
        total = value?.optLong("total", 0L) ?: 0L
    )

    private fun rankRow(value: JSONObject): ReportRankRow = ReportRankRow(
        key = value.optString("key"),
        name = value.optString("name").ifBlank { value.optString("key") },
        secondary = value.optString("secondary"),
        total = value.optInt("total"),
        appCount = value.optInt("appCount"),
        manualCount = value.optInt("manualCount"),
        amount = value.optLong("amount")
    )

    private fun timelineRow(value: JSONObject): ReportTimelineRow = ReportTimelineRow(
        key = value.optString("key"),
        label = value.optString("label"),
        walletIn = value.optLong("walletIn"),
        walletOut = value.optLong("walletOut"),
        appCommission = value.optLong("appCommission"),
        adminCommission = value.optLong("adminCommission"),
        orders = value.optInt("orders"),
        trips = value.optInt("trips")
    )

    private fun detailRow(value: JSONObject): ReportDetailRow = ReportDetailRow(
        id = value.optString("id"),
        title = value.optString("title"),
        subtitle = value.optString("subtitle"),
        amount = value.optLong("amount"),
        direction = value.optString("direction"),
        status = value.optString("status"),
        timestamp = value.optLong("timestamp"),
        imageUrl = value.optString("imageUrl"),
        note = value.optString("note")
    )

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) optJSONObject(index)?.let(::add)
        }
    }
}
