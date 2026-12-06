package com.chris.mingalarpar.utils

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/** Uses the existing durable audio outbox; no second player, no new database mutations. */
object LowWalletAlerts {
    private const val TYPE = "wallet_low_local_v19"
    private const val PREFS = "MingalarparLowWalletV19"
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun revisionTime(value: String): Long = runCatching {
        val normalized = value.replace(Regex("(\\.\\d{3})\\d+"), "$1")
        SimpleDateFormat(if (normalized.contains('.')) "yyyy-MM-dd'T'HH:mm:ss.SSSXXX" else "yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            .apply { isLenient = false }.parse(normalized)?.time ?: 0L
    }.getOrDefault(0L)
    private fun owner(userId: String): com.taxi.core.session.SessionStamp? = SessionEventGate.snapshot()
        ?.takeIf { userId.isNotBlank() && it.userId == userId.trim() && SessionEventGate.isCurrent(it.epoch) }
    private fun prefix(userId: String) = digest(userId.trim())

    /** Null means malformed/old/cross-account data. No default balance of zero. */
    fun observe(context: Context, userId: String, value: Any?, revision: String, source: String): Int? =
        observeAt(context, userId, value, revision, revisionTime(revision), source)
    @Synchronized private fun observeAt(context: Context, userId: String, value: Any?, revision: String, timeMs: Long, source: String): Int? {
        val stamp = owner(userId) ?: return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = prefix(userId)
        val previous = if (prefs.contains("$p.balance")) LowWalletPolicy.Snapshot(
            prefs.getInt("$p.balance", 0), prefs.getString("$p.revision", "").orEmpty(), prefs.getLong("$p.time", 0L)
        ) else null
        val decision = LowWalletPolicy.observe(previous, value, revision, timeMs)
        if (!decision.accepted) return null
        val next = decision.snapshot ?: return null
        // A new low-balance episode starts only after a verified recovery above 3000.
        if (!LowWalletPolicy.shouldWarn(next.balance)) {
            prefs.edit().remove("$p.lowAlertLatchedV31").apply()
            LifecycleSoundPlayer.onWalletRecovered(context, stamp.phone)
        }
        // Do not persist before the request has at least entered the durable sound queue.
        if (decision.warn && !enqueue(context, stamp, "snapshot:$userId:${next.revision}:${next.balance}", source)) return null
        prefs.edit().putInt("$p.balance", next.balance).putString("$p.revision", next.revision)
            .putLong("$p.time", next.timeMs).apply()
        return next.balance
    }

    fun attempt(context: Context, userId: String, value: Any?, reason: String) {
        val stamp = owner(userId) ?: return
        if (LowWalletPolicy.shouldWarn(LowWalletPolicy.amount(value)))
            enqueue(context, stamp, "attempt:$reason:${UUID.randomUUID()}", reason)
    }
    fun attemptCached(context: Context, userId: String, reason: String) {
        val stamp = owner(userId) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = prefix(userId)
        if (prefs.contains("$p.balance")) attempt(context, stamp.userId, prefs.getInt("$p.balance", 0), reason)
    }
    fun settled(context: Context, userId: String, auditJson: String) {
        // Exact committed fare audit, not the phone's arithmetic or a receipt from another driver.
        runCatching {
            val s = JSONObject(auditJson).optJSONObject("driverWalletSnapshotV1") ?: return
            if (s.optString("driverId") != userId || s.optString("walletField") != "balance") return
            val value = LowWalletPolicy.amount(s.opt("amount")) ?: return
            val capturedAt = s.optLong("capturedAt", 0L)
            val tripId = s.optString("tripDocumentId")
            if (capturedAt <= 0L || tripId.isBlank()) return
            observeAt(context, userId, value, "settlement:$tripId", capturedAt, "settlement")
        }.onFailure { Log.w("MPLowWallet", "SETTLEMENT_AUDIO_PROOF_INVALID") }
    }
    fun chat(context: Context, eventId: String, channelId: String, text: String): Boolean {
        // Support-chat history and delayed pushes are not current wallet evidence.
        // Their visible messages remain, but only account balance observations own low-wallet audio.
        return true
    }

    suspend fun verifyLowWalletForPlayback(context: Context, expectedEpoch: String): Boolean? {
        val stamp = SessionEventGate.snapshot()?.takeIf { it.epoch == expectedEpoch && it.userId.isNotBlank() } ?: return false
        return try {
            val rows = com.chris.mingalarpar.utils.AppwriteClient.databases.listDocuments(
                databaseId = com.chris.mingalarpar.utils.AppwriteClient.DATABASE_ID,
                collectionId = com.chris.mingalarpar.utils.AppwriteClient.COL_USERS,
                queries = listOf(io.appwrite.Query.equal("userId", stamp.userId),
                    io.appwrite.Query.limit(2), io.appwrite.Query.select(listOf("userId", "phone", "role", "balance", "customerTripBalance")))
            ).documents
            if (rows.size != 1 || !SessionEventGate.isCurrent(expectedEpoch)) return false
            val row = rows.single()
            val data = row.data
            if (data["userId"]?.toString() != stamp.userId || data["phone"]?.toString() != stamp.phone) return false
            val field = if (data["role"]?.toString().equals("Customer", true)) "customerTripBalance" else "balance"
            val balance = LowWalletPolicy.amount(data[field]) ?: return null
            if (!LowWalletPolicy.shouldWarn(balance)) {
                observe(context, stamp.userId, balance, row.updatedAt, "playback_verified_recovery")
                return false
            }
            LowWalletPolicy.playbackAllowed(balance, true, SessionEventGate.isCurrent(expectedEpoch))
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null } // Unknown/offline balance never authorizes the low sound.
    }
    @Synchronized private fun enqueue(context: Context, stamp: com.taxi.core.session.SessionStamp, id: String, reason: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = prefix(stamp.userId.ifBlank { stamp.phone })
        // One durable gate across realtime snapshots, blocked actions and FCM/chat.
        val knownBalance = if (prefs.contains("$p.balance")) prefs.getInt("$p.balance", 0) else null
        if (!LowWalletPolicy.canQueue(prefs.getBoolean("$p.lowAlertLatchedV31", false), knownBalance, reason == "chat")) return true
        var accepted = false
        SessionEventGate.runIfCurrent(stamp.epoch) {
            accepted = LifecycleSoundPlayer.enqueue(context, TYPE, id, stamp.phone, "Wallet <= 3000")
            if (accepted) prefs.edit().putBoolean("$p.lowAlertLatchedV31", true).apply()
            Log.i("MPLowWallet", "LOW_WAV_QUEUE_ACCEPTED=$accepted source=$reason; audible_completion=player_owned")
        }
        return accepted
    }
}
