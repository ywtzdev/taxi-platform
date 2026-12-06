package com.chris.mingalarpar.feature.chat

import com.chris.mingalarpar.utils.SessionEventGate
import io.appwrite.exceptions.AppwriteException
import java.security.MessageDigest

/** Redacted, bounded diagnostics. No phone numbers, raw IDs, messages, URLs or tokens in logcat. */
object ChatProbe {
    private val last = linkedMapOf<String, String>()
    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    @Synchronized fun record(phase: String, channel: String?, outcome: String, rows: Int) {
        val stamp = SessionEventGate.snapshot()
        val owner = stamp?.let { hash(it.phone + "\n" + it.userId) } ?: "NO_SESSION"
        val scope = channel?.let(::hash) ?: "ALL"
        val key = "$owner:$scope:$phase"
        val value = "$outcome:${rows.coerceAtLeast(0)}"
        if (last[key] == value) return
        last[key] = value
        while (last.size > 64) last.remove(last.keys.first())
        android.util.Log.i("MPChatProof", "phase=$phase account=$owner scope=$scope outcome=$outcome rows=${rows.coerceAtLeast(0)}")
    }
    fun errorText(problem: Throwable): String {
        val code = (problem as? AppwriteException)?.code
        val kind = if (problem.cause is kotlinx.coroutines.TimeoutCancellationException) "TIMEOUT" else "OTHER"
        return ChatOutcome.errorText(code, kind)
    }
    fun failure(phase: String, channel: String?, problem: Throwable) {
        val code = (problem as? AppwriteException)?.code
        record(phase, channel, code?.let { "HTTP_$it" } ?: "READ_FAILED", 0)
    }
}
