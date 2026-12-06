package com.chris.mingalarpar.utils

import java.util.Locale

/** Pure, bounded, owner-scoped queue. Acknowledgement occurs only after playback completion. */
class LifecycleSoundOutbox(private val capacity: Int = 256) {
    data class Event(val id: String, val type: String, val owner: String, val createdAt: Long,
        val attempts: Int = 0, val retryAt: Long = 0L)
    data class Receipt(val id: String, val owner: String, val at: Long)
    enum class Offer { ADDED, DUPLICATE, FULL, INVALID }
    private val waiting = mutableListOf<Event>()
    private val done = mutableListOf<Receipt>()
    val pending: List<Event> get() = waiting.toList()
    val receipts: List<Receipt> get() = done.toList()
    init { require(capacity in 1..256) }
    private fun prune(now: Long) {
        waiting.removeAll { now >= it.createdAt && now - it.createdAt >= TTL_MS }
        done.removeAll { now >= it.at && now - it.at >= TTL_MS }
        if (done.size > 4096) done.subList(0, done.size - 4096).clear()
    }
    fun offer(event: Event, now: Long): Offer {
        prune(now)
        if (soundName(event.type) == null || event.id.isBlank() || event.id.length > 256 ||
            !event.owner.matches(Regex("[a-f0-9]{64}")) || event.createdAt < 0 ||
            event.createdAt > now + 30_000L || now - event.createdAt >= TTL_MS ||
            event.attempts !in 0..1000 || event.retryAt < 0) return Offer.INVALID
        if (waiting.any { it.owner == event.owner && it.id == event.id } || done.any { it.owner == event.owner && it.id == event.id }) return Offer.DUPLICATE
        if (waiting.size >= capacity) return Offer.FULL
        waiting += event.copy(type = event.type.trim().lowercase(Locale.ROOT))
        return Offer.ADDED
    }
    fun next(owner: String, now: Long, recording: Boolean): Event? {
        prune(now)
        if (recording) return null
        // Only eligible, same-owner low events leapfrog.
        return waiting.firstOrNull { it.owner == owner && it.retryAt <= now && isLowWallet(it.type) }
            ?: waiting.firstOrNull { it.owner == owner && it.retryAt <= now }
    }
    fun ack(owner: String, id: String, now: Long) {
        if (waiting.removeAll { it.owner == owner && it.id == id }) {
            done += Receipt(id, owner, now); prune(now)
        }
    }
    fun failed(owner: String, id: String, now: Long) {
        val i = waiting.indexOfFirst { it.owner == owner && it.id == id }
        if (i < 0) return
        val current = waiting.removeAt(i)
        val attempts = (current.attempts + 1).coerceAtMost(1000)
        val delay = when (attempts) { 1 -> 2_000L; 2 -> 5_000L; else -> 60_000L }
        waiting += current.copy(attempts = attempts, retryAt = now + delay)
    }
    companion object {
        const val TTL_MS = 86_400_000L
        fun isLowWallet(type: String): Boolean = type.trim().equals("wallet_low_local_v19", ignoreCase = true)
        fun soundName(type: String): String? = when (type.trim().lowercase(Locale.ROOT)) {
            "customer_contacting" -> "customer"
            "driver_arrived" -> "youkshisountsai"
            "trip_departed_driver_v140" -> "satinhtwetkhwar"
            "trip_completed_driver_v140" -> "end"
            // Raw legacy queued events have no verified audience. Keep their ordinary notice; never guess driver.
            "trip_departed", "trip_completed", "trip_departed_notice_v140", "trip_completed_notice_v140" -> TripLifecycleAudioPolicy.NORMAL_NOTIFICATION
            "wallet_low_local_v19" -> "low"
            else -> null
        }
        fun restore(events: List<Event>, receipts: List<Receipt>, now: Long): LifecycleSoundOutbox {
            require(events.size <= 256 && receipts.size <= 4096) { "OUTBOX_LIMIT" }
            val q = LifecycleSoundOutbox()
            for (r in receipts) {
                require(r.id.isNotBlank() && r.id.length <= 256 && r.owner.matches(Regex("[a-f0-9]{64}")) && r.at in 0..(now + 30_000L)) { "OUTBOX_RECEIPT_INVALID" }
                if (now - r.at < TTL_MS) q.done += r
            }
            for (e in events) {
                if (now - e.createdAt >= TTL_MS) continue
                require(q.offer(e, now) == Offer.ADDED) { "OUTBOX_ENTRY_INVALID_OR_DUPLICATE" }
            }
            return q
        }
    }
}
