package com.christayza.pickuptaxi.feature.settings

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/** One time-of-day slot, Myanmar time, 24 h "HH:mm". end <= start = runs past midnight. */
data class ActiveUserBoostSlot(val start: String, val end: String, val amount: Int)

data class ActiveUserBoostSettings(
    val enabled: Boolean = false,
    /** Amount in force when read (servers before the slots feature only send this). */
    val amount: Int = 0,
    /** Amount outside every slot. */
    val defaultAmount: Int = amount,
    val slots: List<ActiveUserBoostSlot> = emptyList()
) {
    /** The amount for this moment, computed on the phone so slot changes need no server call. */
    fun amountAt(nowMs: Long = System.currentTimeMillis()): Int {
        if (slots.isEmpty()) return amount
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply { timeInMillis = nowMs }
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        for (slot in slots) {
            val a = minutes(slot.start) ?: continue
            val b = minutes(slot.end) ?: continue
            val inside = if (a < b) now in a until b else now >= a || now < b
            if (inside) return slot.amount
        }
        return defaultAmount
    }

    companion object {
        fun minutes(hhmm: String): Int? {
            val parts = hhmm.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
            return if (parts.size == 2 && h in 0..23 && m in 0..59) h * 60 + m else null
        }
    }
}

object ActiveUserSettingsRepository {
    private val _settings = MutableStateFlow(ActiveUserBoostSettings())
    val settings: StateFlow<ActiveUserBoostSettings> = _settings.asStateFlow()

    private fun parse(result: JSONObject): ActiveUserBoostSettings {
        val amount = result.optInt("amount", 0).coerceIn(0, 9_999)
        val slotsJson = result.optJSONArray("slots") ?: JSONArray()
        val slots = (0 until slotsJson.length()).mapNotNull { i ->
            val o = slotsJson.optJSONObject(i) ?: return@mapNotNull null
            ActiveUserBoostSlot(o.optString("start"), o.optString("end"), o.optInt("amount", 0).coerceIn(0, 9_999))
        }
        return ActiveUserBoostSettings(
            enabled = result.optBoolean("enabled", false),
            amount = amount,
            defaultAmount = if (result.has("defaultAmount")) result.optInt("defaultAmount", 0).coerceIn(0, 9_999) else amount,
            slots = slots
        )
    }

    suspend fun refresh(): ActiveUserBoostSettings {
        val value = parse(V39BusinessApi.call(action = "ACTIVE_USER_SETTINGS_GET"))
        _settings.value = value
        return value
    }

    suspend fun save(enabled: Boolean, defaultAmount: Int, slots: List<ActiveUserBoostSlot>): ActiveUserBoostSettings {
        val payload = JSONObject()
            .put("enabled", enabled)
            .put("amount", defaultAmount.coerceIn(0, 9_999))
            .put("slots", JSONArray().apply {
                slots.forEach { put(JSONObject().put("start", it.start).put("end", it.end).put("amount", it.amount)) }
            })
        val value = parse(V39BusinessApi.call(action = "ACTIVE_USER_SETTINGS_UPDATE", payload = payload))
        _settings.value = value
        return value
    }
}
