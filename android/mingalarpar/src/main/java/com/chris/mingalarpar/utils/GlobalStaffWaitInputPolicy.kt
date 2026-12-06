package com.chris.mingalarpar.utils

import java.util.Locale

// UI validation is not server-side authorization. Live permissions are separate.
object GlobalStaffWaitInputPolicy {
    const val KEY = "__MP_ORDER_GLOBAL_STAFF_WAIT_SECONDS__"
    const val DISTANCE_KEY = "__MP_ORDER_DISTANCE_WAVE_SECONDS__"
    const val DEFAULT_SECONDS = 30
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 120

    fun parse(raw: String): Int? {
        val normalized = raw.trim().map { ch ->
            if (ch in '၀'..'၉') ('0'.code + ch.code - '၀'.code).toChar() else ch
        }.joinToString("")
        if (!Regex("[0-9]{1,3}").matches(normalized)) return null
        return normalized.toIntOrNull()?.takeIf { it in MIN_SECONDS..MAX_SECONDS }
    }

    fun parseStored(value: Any?): Int? = when (value) {
        is String -> parse(value)
        is Number -> value.toDouble().takeIf {
            it.isFinite() && it >= MIN_SECONDS && it <= MAX_SECONDS && it == it.toInt().toDouble()
        }?.toInt()
        else -> null
    }

    fun storedOrDefault(value: Any?): Int = parseStored(value) ?: DEFAULT_SECONDS

    fun isTimingKey(key: String): Boolean = key == KEY || key == DISTANCE_KEY

    fun mayEdit(role: String?): Boolean {
        val normalized = role.orEmpty().lowercase(Locale.ROOT)
            .filterNot { it.isWhitespace() || it == '_' || it == '-' }.removeSuffix("role")
        return normalized == "admin" || normalized == "superadmin"
    }
}
