package com.christayza.pickuptaxi.feature.settings

import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object SpecialOrderSettingsPolicy {
    val myanmarZone: TimeZone get() = TimeZone.getTimeZone("Asia/Yangon")
    fun allowed(role: String): Boolean = role.replace(" ", "").replace("_", "").lowercase(Locale.ROOT) in setOf("admin", "superadmin", "adminrole", "superadminrole")
    fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long = Calendar.getInstance(myanmarZone).apply {
        isLenient = false; clear(); set(year, month, day, hour, minute, 0)
    }.timeInMillis
}
data class SpecialPriceSession(val id: String, val startAtMs: Long, val endAtMs: Long, val types: Set<String>, val amountKs: Int) {
    fun json(): JSONObject = JSONObject().put("id", id).put("startAtMs", startAtMs).put("endAtMs", endAtMs).put("types", JSONArray(types.sorted())).put("amountKs", amountKs)
}
data class SpecialOrderSettings(val revision: Long, val sessions: List<SpecialPriceSession>, val customerOfferTimeoutSeconds: Int)
object SpecialOrderSettingsRepository {
    private fun parse(result: JSONObject): SpecialOrderSettings {
        val revision = result.getLong("revision"); require(revision >= 0)
        val seconds = result.getInt("customerOfferTimeoutSeconds"); require(seconds in 1..60)
        val array = result.getJSONArray("sessions"); require(array.length() <= 64)
        val sessions = (0 until array.length()).map { index ->
            val s = array.getJSONObject(index); val types = s.getJSONArray("types")
            SpecialPriceSession(s.getString("id"), s.getLong("startAtMs"), s.getLong("endAtMs"),
                (0 until types.length()).map { types.getString(it) }.toSet(), s.getInt("amountKs"))
        }
        return SpecialOrderSettings(revision, sessions, seconds)
    }
    suspend fun load(): SpecialOrderSettings = parse(V39BusinessApi.call("SPECIAL_PRICE_SETTINGS_GET"))
    suspend fun saveSession(session: SpecialPriceSession, expectedRevision: Long): SpecialOrderSettings = parse(V39BusinessApi.call("SPECIAL_PRICE_SESSION_SAVE", JSONObject().put("expectedRevision", expectedRevision).put("session", session.json())))
    suspend fun deleteSession(id: String, expectedRevision: Long): SpecialOrderSettings = parse(V39BusinessApi.call("SPECIAL_PRICE_SESSION_DELETE", JSONObject().put("expectedRevision", expectedRevision).put("id", id)))
    suspend fun saveTimeout(seconds: Int, expectedRevision: Long): SpecialOrderSettings = parse(V39BusinessApi.call("CUSTOMER_ORDER_SETTINGS_UPDATE", JSONObject().put("expectedRevision", expectedRevision).put("seconds", seconds)))
}
