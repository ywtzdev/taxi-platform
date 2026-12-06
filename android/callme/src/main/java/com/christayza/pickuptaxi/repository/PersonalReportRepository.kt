package com.christayza.pickuptaxi.repository

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

enum class PersonalReportRange(val displayLabel: String) {
    TODAY("Today"),
    WEEK("1W"),
    MONTH("1M"),
    THREE_MONTHS("3M"),
    SIX_MONTHS("6M"),
    ALL_TIME("ALL")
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
    @Suppress("UNUSED_PARAMETER")
    suspend fun load(phone: String, userId: String, range: PersonalReportRange,
                     force: Boolean = false, now: Long = System.currentTimeMillis()): Result<PersonalReportSummary> = try {
        val startAt = bounds(range, now)
        val result = withTimeout(45_000L) {
            V39BusinessApi.call("REPORT_PERSONAL_CARRY", JSONObject()
                .put("phone", phone.trim()).put("userId", userId.trim())
                .put("startAt", startAt).put("endAt", now + 1L))
        }
        Result.success(PersonalReportSummary(
            range = range, startAt = startAt, endAt = now + 1L,
            totalTrips = result.optInt("totalTrips"),
            totalKilometers = result.optDouble("totalKilometers"),
            appTrips = result.optInt("appTrips"),
            manualTrips = result.optInt("manualTrips"),
            meterTrips = result.optInt("meterTrips"),
            dongTrips = result.optInt("dongTrips"),
            totalFare = result.optLong("totalFare"),
            appOrderFare = result.optLong("appOrderFare"),
            manualFare = result.optLong("manualFare"),
            appOrderDeductions = result.optLong("appOrderDeductions"),
            manualDeductions = result.optLong("manualDeductions"),
            totalDeductions = result.optLong("totalDeductions"),
            appOrderNetFare = result.optLong("appOrderNetFare"),
            manualNetFare = result.optLong("manualNetFare"),
            netFareAfterDeductions = result.optLong("netFareAfterDeductions"),
            appCommissionPaid = result.optLong("appCommissionPaid"),
            adminCommissionPaid = result.optLong("adminCommissionPaid"),
            driverCommissionPaid = result.optLong("driverCommissionPaid"),
            domeFeePaid = result.optLong("domeFeePaid"),
            customCommissionReceiptOnly = result.optLong("customCommissionReceiptOnly")
        ))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }

    internal fun bounds(range: PersonalReportRange, now: Long): Long {
        if (range == PersonalReportRange.ALL_TIME) return 0L
        return Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
            timeInMillis = now
            when (range) {
                PersonalReportRange.TODAY -> {
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }
                PersonalReportRange.WEEK -> add(Calendar.DAY_OF_YEAR, -7)
                PersonalReportRange.MONTH -> add(Calendar.MONTH, -1)
                PersonalReportRange.THREE_MONTHS -> add(Calendar.MONTH, -3)
                PersonalReportRange.SIX_MONTHS -> add(Calendar.MONTH, -6)
                PersonalReportRange.ALL_TIME -> Unit
            }
        }.timeInMillis
    }
}
