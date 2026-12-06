package com.christayza.pickuptaxi.feature.finance.domain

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
        .filterNot(::isDirectTransfer)
        .filter { it.status != "pending" }
        .sortedByDescending { it.timestamp }
        .toList()

    fun directTransferHistory(records: List<TopUpRecord>): List<TopUpRecord> = records
        .asSequence()
        .filter(::isDirectTransfer)
        .filter { it.status != "pending" }
        .sortedByDescending { it.timestamp }
        .toList()

    fun pendingDriverWalletDeposits(records: List<TopUpRecord>): List<TopUpRecord> = records
        .asSequence()
        .filter { it.status == "pending" }
        .filter { it.type.equals("deposit", ignoreCase = true) }
        .filterNot(::isDirectTransfer)
        .sortedByDescending { it.timestamp }
        .toList()
}
