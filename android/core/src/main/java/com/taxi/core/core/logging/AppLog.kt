package com.taxi.core.core.logging

import android.util.Log
import com.taxi.core.BuildConfig

/**
 * Centralized production-safe logging.
 *
 * Debug builds keep stack traces for development. Release builds keep only a
 * redacted event description, preventing phone numbers, URLs, coordinates and
 * credentials from being written to logcat by this wrapper.
 */
object AppLog {
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.d(tag, sanitizeForLog(message))
    }

    fun i(tag: String, message: String) {
        if (BuildConfig.DEBUG) Log.i(tag, sanitizeForLog(message))
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        val safe = sanitizeForLog(message)
        if (BuildConfig.DEBUG && error != null) Log.w(tag, safe, error) else Log.w(tag, safe)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        val safe = sanitizeForLog(message)
        if (BuildConfig.DEBUG && error != null) Log.e(tag, safe, error) else Log.e(tag, safe)
    }
}

private val phonePattern = Regex("(?<!\\d)(?:\\+?95|0)?9\\d{7,10}(?!\\d)")
private val coordinatePattern = Regex("(?<!\\d)-?\\d{1,3}\\.\\d{4,}\\s*[,/]\\s*-?\\d{1,3}\\.\\d{4,}(?!\\d)")
private val urlPattern = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
private val secretPattern = Regex(
    "(?i)(api[_-]?key|token|password|passcode|authorization|secret)\\s*[:=]\\s*[^\\s,;]+"
)

fun sanitizeForLog(message: String): String = message
    .replace(secretPattern) { match -> "${match.groupValues[1]}=<redacted>" }
    .replace(phonePattern, "<phone>")
    .replace(coordinatePattern, "<coordinates>")
    .replace(urlPattern, "<url>")
    .take(1_000)
