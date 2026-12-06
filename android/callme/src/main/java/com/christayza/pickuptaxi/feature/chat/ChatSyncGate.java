package com.christayza.pickuptaxi.feature.chat;

/**
 * CALLME_CHAT_READ_BUDGET_V1.
 * Bounded pending work for one session/query. A request never cancels active IO.
 * The coroutine owner still cancels IO when the session/foreground ends.
 */
public final class ChatSyncGate {
    public static final int NONE = 0;
    public static final int DELTA = 1;
    public static final int FULL = 2;

    private int pending = NONE;

    public static boolean accepts(boolean refreshChat, String reason) {
        // FcmService currently sends order-linked CHAT_MESSAGE via requestOrderRefresh.
        // Its refreshChat flag is false; the reason preserves that repair contract.
        return refreshChat || (reason != null && reason.startsWith("FCM_CHAT_MESSAGE"));
    }

    /** Immutable publisher state; every feed tracks its own observed revisions. */
    public static final class Signal {
        public final long version;
        public final long fullVersion;

        public Signal() { this(0L, 0L); }

        private Signal(long version, long fullVersion) {
            this.version = version;
            this.fullVersion = fullVersion;
        }
    }

    public static Signal advance(Signal current, boolean refreshChat, String reason) {
        if (!accepts(refreshChat, reason)) return current;
        long next = current.version + 1L;
        return new Signal(next, "MANUAL_REFRESH".equals(reason) ? next : current.fullVersion);
    }

    public synchronized void request(boolean full) {
        pending = Math.max(pending, full ? FULL : DELTA);
    }

    public synchronized int take() {
        int result = pending;
        pending = NONE;
        return result;
    }

    public synchronized void clear() {
        pending = NONE;
    }
}
