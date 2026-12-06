package com.chris.mingalarpar.feature.finance.domain

import com.taxi.core.models.TopUpRecord

/**
 * Compatibility classifier for legacy finance records stored in TopUpRecord.
 * Newer backend phases may add dedicated collections, but old and new apps can
 * continue reading the legacy records during the coexistence window.
 */
object FinanceRecordClassifier {
    private val directTransferMarkers = listOf(
        "superadmin",
        "direct transfer",
        "directtransfer",
        "တိုက်ရိုက်"
    )

    fun isDirectTransfer(record: TopUpRecord): Boolean {
        val method = record.paymentMethod.trim().lowercase()
        return directTransferMarkers.any(method::contains)
    }

    fun normalHistory(records: List<TopUpRecord>): List<TopUpRecord> = records
        .asSequence()
        // Both direct deposits and direct withdrawals are financial mutations
        // and therefore must remain visible in the normal immutable History.
        .filter { it.status != "pending" }
        .sortedByDescending { it.timestamp }
        .toList()

    fun directTransferHistory(records: List<TopUpRecord>): List<TopUpRecord> = records
        .asSequence()
        .filter(::isDirectTransfer)
        .filter { it.status != "pending" }
        .sortedByDescending { it.timestamp }
        .toList()

    fun isPendingDriverWalletDeposit(record: TopUpRecord): Boolean =
        record.status.equals("pending", ignoreCase = true) &&
            (record.type.equals("deposit", ignoreCase = true) ||
                record.type.equals("customer_deposit", ignoreCase = true)) &&
            !isDirectTransfer(record)

    fun pendingDriverWalletDeposits(records: List<TopUpRecord>): List<TopUpRecord> = records
        .asSequence()
        .filter(::isPendingDriverWalletDeposit)
        .sortedByDescending { it.timestamp }
        .toList()

    // A bounded history list may never evict an actionable pending deposit.
    fun retainPendingWhenBounding(
        records: List<TopUpRecord>,
        historyLimit: Int = 1000
    ): List<TopUpRecord> {
        val unique = records.associateBy { it.id }.values
        val pending = unique.filter(::isPendingDriverWalletDeposit)
            .sortedByDescending { it.timestamp }
        val history = unique.filterNot(::isPendingDriverWalletDeposit)
            .sortedByDescending { it.timestamp }
            .take(historyLimit.coerceAtLeast(0))
        return pending + history
    }
}
