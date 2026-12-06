package com.christayza.pickuptaxi.utils

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Order times (posted at, alert window, accept lock, offer expiry) are database/server
 * times. A phone whose clock is off by a minute compared them with its own clock: orders looked old (no popup),
 * the accept lock opened early or late. Every server response carries its time (HTTP "Date"); the phone keeps
 * the difference and order timing uses [now] instead of the phone clock.
 */
object ServerClock {
    @Volatile private var offsetMs = 0L
    @Volatile private var known = false
    private val format = ThreadLocal.withInitial {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
    }

    /** Server time in epoch ms (phone time until the first server answer). */
    fun now(): Long = System.currentTimeMillis() + offsetMs

    fun offsetMs(): Long = offsetMs

    private val isoFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
    }

    /** Called with a response's Date header and the phone times the request was sent and answered. */
    fun observe(dateHeader: String?, sentAtMs: Long, receivedAtMs: Long) {
        if (dateHeader.isNullOrBlank()) return
        val server = runCatching { format.get()!!.parse(dateHeader)?.time }.getOrNull() ?: return
        // The header has whole seconds: the real time is on average half a second later.
        record(server + 500, sentAtMs, receivedAtMs)
    }

    /** Business calls: the execution's "\$createdAt" is the server time of the answer (milliseconds). */
    fun observeIso(iso: String?, sentAtMs: Long, receivedAtMs: Long) {
        if (iso.isNullOrBlank()) return
        val server = runCatching { isoFormat.get()!!.parse(iso)?.time }.getOrNull() ?: return
        record(server, sentAtMs, receivedAtMs)
    }

    private fun record(serverMs: Long, sentAtMs: Long, receivedAtMs: Long) {
        val rtt = receivedAtMs - sentAtMs
        if (rtt < 0 || rtt > 3_000) return // a slow answer says little about the time
        val sample = serverMs - (sentAtMs + rtt / 2)
        // Ignore sub-second jitter; follow real changes (the user corrects the phone clock, etc.).
        if (!known || kotlin.math.abs(sample - offsetMs) > 1_500) {
            offsetMs = sample
            known = true
        }
    }
}
