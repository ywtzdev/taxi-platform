package com.chris.mingalarpar.core.orders

import android.content.Context
import com.chris.mingalarpar.core.backend.V39BusinessApi
import com.taxi.core.backend.V39BackendException
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.chris.mingalarpar.utils.SessionEventGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Customer-only server timer. Actual audio completion acknowledges once; retries never renew the deadline. */
object CustomerOfferWindow {
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("customer_offer_window_v1", Context.MODE_PRIVATE)
    private fun key(id: String) = "${SessionEventGate.snapshot()?.userId.orEmpty()}:$id"

    internal fun localDeadline(serverDeadline: Long, serverNow: Long, localNow: Long): Long =
        localNow + (serverDeadline - serverNow).coerceAtLeast(0L)

    fun observe(context: Context, id: String, acceptAt: Long, expiresAt: Long, completedAt: Long, serverNow: Long) {
        if (expiresAt <= 0L || completedAt == 0L && confirmed(context, id)) return
        val now = System.currentTimeMillis()
        val clock = serverNow.takeIf { it > 0L } ?: now
        val p = prefs(context); val k = key(id)
        // A repeated refresh cannot move the server's original expiry. Only audio acknowledgment changes it.
        val same = p.getLong("$k:serverExpiry", 0L) == expiresAt
        val expiry = localDeadline(expiresAt, clock, now)
        val accept = localDeadline(acceptAt, clock, now)
        p.edit().putLong("$k:serverExpiry", expiresAt)
            .putLong("$k:expiry", if (same) minOf(expiry, p.getLong("$k:expiry", expiry)) else expiry)
            .putLong("$k:accept", if (same) minOf(accept, p.getLong("$k:accept", accept)) else accept)
            .putBoolean("$k:confirmed", completedAt > 0L || same && p.getBoolean("$k:confirmed", false)).apply()
    }
    fun visible(context: Context, id: String, now: Long = System.currentTimeMillis()): Boolean =
        prefs(context).getLong("${key(id)}:expiry", Long.MAX_VALUE) > now
    fun confirmed(context: Context, id: String): Boolean = prefs(context).getBoolean("${key(id)}:confirmed", false)
    fun acceptAt(context: Context, id: String): Long = prefs(context).getLong("${key(id)}:accept", Long.MAX_VALUE)
    fun revoke(context: Context, id: String) { prefs(context).edit().putLong("${key(id)}:expiry", 0L).apply() }

    fun completePresentation(context: Context, id: String) {
        val owner = SessionEventGate.snapshot() ?: return
        if (confirmed(context, id) || !visible(context, id)) return
        val flight = "${owner.epoch}:$id"
        if (!pending.add(flight)) return
        val app = context.applicationContext
        AppCoroutineScopes.io.launch {
            try {
                val payload = JSONObject().put("orderId", id).put("operationKey", "customer-audio:$id:${owner.userId}")
                repeat(4) { attempt ->
                    SessionEventGate.requireCurrent(owner.epoch)
                    try {
                        val r = V39BusinessApi.call("CUSTOMER_OFFER_AUDIO_COMPLETE", payload, expectedSessionEpoch = owner.epoch)
                        SessionEventGate.requireCurrent(owner.epoch)
                        observe(app, id, r.getLong("acceptNotBefore"), r.getLong("expiresAt"), r.getLong("customerAudioCompletedAt"), r.getLong("serverNow"))
                        return@launch
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (e is V39BackendException && e.code == "CUSTOMER_OFFER_EXPIRED") { revoke(app, id); return@launch }
                        if (attempt == 3 || !SessionEventGate.isCurrent(owner.epoch)) return@launch
                        delay(500L * (attempt + 1))
                    }
                }
            } finally { pending.remove(flight) }
        }
    }
}
