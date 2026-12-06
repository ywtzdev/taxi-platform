package com.taxi.core.utils

import org.json.JSONObject

object TripAuditCodec {
    const val RESERVED_KEY = "__callmetaxiFareAuditV13"

    data class Decoded(
        val extraCounts: Map<String, Int>,
        val fareAuditJson: String,
        val settlementVersion: String
    )

    fun decode(raw: String?): Decoded {
        if (raw.isNullOrBlank()) return Decoded(emptyMap(), "", "")
        return runCatching {
            val json = JSONObject(raw)
            val counts = linkedMapOf<String, Int>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == RESERVED_KEY) continue
                val value = json.opt(key) as? Number ?: continue
                counts[key] = value.toInt().coerceAtLeast(0)
            }
            val audit = json.optJSONObject(RESERVED_KEY)
            Decoded(
                extraCounts = counts,
                fareAuditJson = audit?.toString().orEmpty(),
                settlementVersion = audit?.optString("version").orEmpty()
            )
        }.getOrDefault(Decoded(emptyMap(), "", ""))
    }
}
