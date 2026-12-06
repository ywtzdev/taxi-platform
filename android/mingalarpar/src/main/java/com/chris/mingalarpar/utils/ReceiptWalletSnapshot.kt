package com.chris.mingalarpar.utils

import org.json.JSONObject

/** MINGALARPAR_DRIVER_WALLET_RECEIPT_SNAPSHOT_V1 — server audit only, no live wallet. */
object ReceiptWalletSnapshot {
    private const val KEY = "driverWalletSnapshotV1"
    fun label(fareAuditJson: String, driverId: String, orderId: String): String? = runCatching {
        if (fareAuditJson.isBlank()) return@runCatching null
        val snapshot = JSONObject(fareAuditJson).optJSONObject(KEY) ?: return@runCatching null
        val fields = linkedMapOf<String, Any?>()
        val keys = snapshot.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            fields[key] = snapshot.opt(key)
        }
        ReceiptWalletSnapshotPolicy.labelFromFields(fields, driverId, orderId)
    }.getOrNull()
}
