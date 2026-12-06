package com.chris.mingalarpar.utils

// Pure value validation. UI visibility is NOT a server authorization boundary.
object DistanceIntervalInputPolicy {
    const val DEFAULT_SECONDS = 15
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 30

    fun parse(raw: String): Int? {
        val normalized = raw.trim().map { ch ->
            if (ch in '၀'..'၉') ('0'.code + ch.code - '၀'.code).toChar() else ch
        }.joinToString("")
        if (!Regex("[0-9]{1,2}").matches(normalized)) return null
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
}
