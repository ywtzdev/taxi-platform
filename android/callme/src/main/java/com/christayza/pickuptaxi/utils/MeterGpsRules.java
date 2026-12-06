package com.christayza.pickuptaxi.utils;

/** CALLMETAXI_METER_SINGLE_OWNER_V1: shared GPS acceptance, independent of UI clocks. */
public final class MeterGpsRules {
    public static final int COUNT=1, NOISE=2, IGNORE=3, REBASE=4;
    public static final double WAITING_MOVEMENT_METERS = 100.0;
    private MeterGpsRules() {}
    public static boolean usable(double lat,double lng,boolean has,float accuracy,long wall,long elapsed,long nowWall,long nowElapsed) {
        if (!Double.isFinite(lat) || !Double.isFinite(lng) || lat < -90 || lat > 90 ||
            lng < -180 || lng > 180 || (lat == 0 && lng == 0) ||
            !has || !Float.isFinite(accuracy) || accuracy < 0 || accuracy > 35) return false;
        if (elapsed > 0) {
            return nowElapsed >= elapsed && nowElapsed-elapsed <= 15_000_000_000L;
        }
        return wall > 0 && nowWall >= wall && nowWall-wall <= 15_000L;
    }
    public static int segment(double moved,float a,float b,long before,long after,long wallBefore,long wallAfter) {
        if (!Double.isFinite(moved) || moved < 0) return IGNORE;
        if (before <= 0 && after > 0) return REBASE;
        if (before > 0 && after <= 0) return IGNORE;
        final double dt;
        if (before > 0 && after > 0) {
            if (after <= before) return IGNORE;
            dt = (after-before)/1e9;
        } else {
            if (wallBefore <= 0 || wallAfter <= wallBefore) return IGNORE;
            dt = (wallAfter-wallBefore)/1000.0;
        }
        if (dt < 0.2) return IGNORE;
        if(moved<Math.max(5,Math.min(12,(a+b)*0.15)))return NOISE;
        return dt<=120 && moved/dt<=55 ? COUNT:REBASE;
    }
    public static boolean resumeWaiting(boolean waiting,boolean multiStop,double origin,int decision) {
        return waiting && !multiStop && Double.isFinite(origin) && origin > WAITING_MOVEMENT_METERS && decision==COUNT;
    }
}
