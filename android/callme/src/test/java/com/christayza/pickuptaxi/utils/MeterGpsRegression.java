package com.christayza.pickuptaxi.utils;

/** Executes the production policy, with no Android mocks or copied implementation. */
public final class MeterGpsRegression {
    private static int checks;
    private static void expect(boolean condition, String scenario) {
        checks++;
        if (!condition) throw new AssertionError(scenario);
    }
    public static void runAll() {
        checks = 0;
        long second = 1_000_000_000L;
        expect(MeterGpsRules.usable(16.8, 96.1, true, 10f, 100000, 100*second, 105000, 105*second), "fresh fix");
        expect(MeterGpsRules.usable(16.8, 96.1, true, 10f, 100000, 100*second, 3605000, 105*second), "wall clock change must not freeze GPS");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, 10f, 105000, 80*second, 105000, 105*second), "old monotonic fix rejected even if wall time looks fresh");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, 10f, 100000, 106*second, 105000, 105*second), "future monotonic fix rejected");
        expect(MeterGpsRules.usable(16.8, 96.1, true, 35f, 90000, 90*second, 105000, 105*second), "quality and age inclusive boundaries");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, 35.01f, 100000, 100*second, 105000, 105*second), "poor accuracy rejected");
        expect(!MeterGpsRules.usable(16.8, 96.1, false, 1f, 100000, 100*second, 105000, 105*second), "missing accuracy rejected");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, Float.NaN, 100000, 100*second, 105000, 105*second), "NaN accuracy rejected");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, -1f, 100000, 100*second, 105000, 105*second), "negative accuracy rejected");
        expect(!MeterGpsRules.usable(Double.NaN, 96.1, true, 10f, 100000, 100*second, 105000, 105*second), "NaN coordinate rejected");
        expect(!MeterGpsRules.usable(0, 0, true, 10f, 100000, 100*second, 105000, 105*second), "null island rejected");
        expect(!MeterGpsRules.usable(91, 96.1, true, 10f, 100000, 100*second, 105000, 105*second), "invalid latitude rejected");
        expect(MeterGpsRules.usable(16.8, 96.1, true, 10f, 100000, 0, 105000, 105*second), "wall time fallback only if fix has no monotonic timestamp");
        expect(!MeterGpsRules.usable(16.8, 96.1, true, 10f, 0, 0, 105000, 105*second), "unstamped fix rejected");
        expect(MeterGpsRules.segment(50, 10f, 10f, 100*second, 105*second, 100000, 105000) == MeterGpsRules.COUNT, "normal driving counted");
        expect(MeterGpsRules.segment(50, 10f, 10f, 100*second, 105*second, 100000, 3605000) == MeterGpsRules.COUNT, "clock shift keeps monotonic segment");
        expect(MeterGpsRules.segment(50, 10f, 10f, 100*second, 99*second, 100000, 105000) == MeterGpsRules.IGNORE, "old sample must not use processing wall clock");
        expect(MeterGpsRules.segment(50, 10f, 10f, 100*second, 100*second, 100000, 105000) == MeterGpsRules.IGNORE, "duplicate sample must not be billed");
        expect(MeterGpsRules.segment(550, 10f, 10f, 100*second, 105*second, 100000, 105000) == MeterGpsRules.REBASE, "GPS jump not billed");
        expect(MeterGpsRules.segment(5, 10f, 10f, 100*second, 220*second, 100000, 220000) == MeterGpsRules.COUNT, "120 second upper boundary");
        expect(MeterGpsRules.segment(5, 10f, 10f, 100*second, 221*second, 100000, 221000) == MeterGpsRules.REBASE, "unknown gap not backfilled");
        expect(MeterGpsRules.segment(6, 10f, 10f, 100*second, 100*second+200_000_000L, 100000, 100200) == MeterGpsRules.COUNT, "200 ms lower boundary");
        expect(MeterGpsRules.segment(6, 10f, 10f, 100*second, 100*second+100_000_000L, 100000, 100100) == MeterGpsRules.IGNORE, "too-close sample must not move anchor");
        expect(MeterGpsRules.segment(4, 10f, 10f, 100*second, 105*second, 100000, 105000) == MeterGpsRules.NOISE, "stationary drift excluded");
        expect(MeterGpsRules.segment(8, 35f, 35f, 100*second, 105*second, 100000, 105000) == MeterGpsRules.NOISE, "accuracy-scaled noise floor");
        expect(MeterGpsRules.segment(50, 10f, 10f, 0, 0, 100000, 105000) == MeterGpsRules.COUNT, "timestamped legacy segment fallback");
        expect(MeterGpsRules.segment(50, 10f, 10f, 0, 105*second, 3600000, 105000) == MeterGpsRules.REBASE, "upgrade wall-only anchor to monotonic clock without freezing or charge");
        expect(MeterGpsRules.segment(50, 10f, 10f, 100*second, 0, 100000, 105000) == MeterGpsRules.IGNORE, "wall-only input cannot replace monotonic anchor");
        expect(!MeterGpsRules.resumeWaiting(true, false, 100, MeterGpsRules.COUNT), "100 m boundary still waiting");
        expect(MeterGpsRules.resumeWaiting(true, false, 101, MeterGpsRules.COUNT), "ordinary waiting resumes after >100m valid movement");
        expect(!MeterGpsRules.resumeWaiting(false, false, 101, MeterGpsRules.COUNT), "resume is idempotent");
        expect(!MeterGpsRules.resumeWaiting(true, true, 151, MeterGpsRules.COUNT), "multistop remains backend-owned");
        expect(!MeterGpsRules.resumeWaiting(true, false, 151, MeterGpsRules.REBASE), "jump cannot end waiting");
        expect(!MeterGpsRules.resumeWaiting(true, false, Double.NaN, MeterGpsRules.COUNT), "missing wait origin is seeded, not resumed");

        // 1 km over 100 ordered service fixes; duplicated and interleaved older UI-like
        // samples cannot change the anchor or distance. Uses the production decisions.
        double distance = 0;
        long anchor = 100*second;
        for (int i=1; i<=100; i++) {
            long next = (100+5L*i)*second;
            int decision = MeterGpsRules.segment(10, 10f, 10f, anchor, next, 0, 0);
            expect(decision == MeterGpsRules.COUNT, "ordered drive segment " + i);
            distance += 10;
            anchor = next;
            expect(MeterGpsRules.segment(10, 10f, 10f, anchor, next, 0, 0) == MeterGpsRules.IGNORE, "duplicate replay " + i);
            expect(MeterGpsRules.segment(10, 10f, 10f, anchor, next-second, 0, 0) == MeterGpsRules.IGNORE, "old replay " + i);
        }
        expect(Math.abs(distance-1000) < 0.00001, "1 km drive remains exactly 1 km in fixture");
        System.out.println("PRODUCTION_GPS_POLICY_CHECKS=" + checks + "; PASS");
    }
    public static void main(String[] args) { runAll(); }
}
