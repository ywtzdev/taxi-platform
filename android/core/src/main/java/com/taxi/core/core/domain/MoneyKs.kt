package com.taxi.core.core.domain

/**
 * Non-negative Myanmar Kyat value used at Android/domain boundaries.
 * Existing Appwrite fields remain Int/Number for production compatibility.
 */
@JvmInline
value class MoneyKs private constructor(val value: Long) {
    fun toIntClamped(): Int = value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    operator fun plus(other: MoneyKs): MoneyKs = of(
        try {
            Math.addExact(value, other.value)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
    )

    fun minusFloorZero(other: MoneyKs): MoneyKs = of(value - other.value)

    companion object {
        val ZERO: MoneyKs = MoneyKs(0L)

        fun of(value: Long): MoneyKs = MoneyKs(value.coerceAtLeast(0L))

        fun fromWire(value: Any?): MoneyKs = when (value) {
            is Number -> of(value.toLong())
            is String -> of(value.trim().replace(",", "").toLongOrNull() ?: 0L)
            else -> ZERO
        }
    }
}
