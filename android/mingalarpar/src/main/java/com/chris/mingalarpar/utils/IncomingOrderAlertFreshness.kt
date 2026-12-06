package com.chris.mingalarpar.utils

/**
 * Freshness boundary for in-app incoming order alerts (`OrderAutoPlayer`).
 *
 * Pending orders already carry an authoritative server alert deadline (`alertExpiresAt` / 120s TTL)
 * and per-user `DispatchOffer` authorization. Suppressing an open pending offer behind `appStartTime`
 * hid the first order after a fresh login whenever an order arrived slightly before login, released
 * after the STAFF 30s window, was re-alerted, or hit phone clock skew.
 */
object IncomingOrderAlertFreshness {
    fun isPendingAlertFresh(alertOpen: Boolean): Boolean = alertOpen

    /** Accepted/frozen transient toast cards only flash for orders newer than this session start. */
    fun isTransientStatusFresh(orderTimestamp: Long, sessionStartTime: Long): Boolean =
        orderTimestamp > sessionStartTime
}
