package com.christayza.pickuptaxi.utils;

/** CALLMETAXI_KM_GPS_HEALTH_V2_1. Main-thread-only diagnostics; never changes billed distance. */
public final class MeterGpsHealth {
    public static final int IDLE=0, ACQUIRING=1, HEALTHY=2, PERMISSION_MISSING=3,
            LOCATION_DISABLED=4, NO_FRESH_FIX=5, LOW_ACCURACY=6;
    private static final long STALE_MS=90_000L, QUALITY_MS=45_000L;
    private long startedAt, lastFreshAt=-1, lastUsableAt=-1, nextRequestAt;
    private long retryDelay=30_000L;
    private long receivedCount, freshCount, usableCount, requestCount;

    public void reset(long now) {
        startedAt=now;lastFreshAt=-1;lastUsableAt=-1;nextRequestAt=now;retryDelay=30_000L;
        receivedCount=0;freshCount=0;usableCount=0;requestCount=0;
    }
    private static long age(long now,long then) {return now>=then?now-then:0;}
    public void onRequest(long now) {
        requestCount++;
        nextRequestAt=now+retryDelay;
        retryDelay=Math.min(120_000L,retryDelay*2);
    }
    public void onFix(long now,boolean fresh,boolean usable) {
        receivedCount++;
        if(!fresh)return;
        lastFreshAt=now;freshCount++;
        retryDelay=30_000L;nextRequestAt=now+30_000L;
        if(usable){lastUsableAt=now;usableCount++;}
    }
    public int status(long now,boolean active,boolean fine,boolean locationEnabled) {
        if(!active)return IDLE;
        if(!fine)return PERMISSION_MISSING;
        if(!locationEnabled)return LOCATION_DISABLED;
        if(lastUsableAt>=0&&age(now,lastUsableAt)<QUALITY_MS)return HEALTHY;
        if(age(now,lastFreshAt>=0?lastFreshAt:startedAt)>=STALE_MS)return NO_FRESH_FIX;
        if(lastFreshAt>=0&&age(now,lastFreshAt)<QUALITY_MS&&age(now,startedAt)>=QUALITY_MS)return LOW_ACCURACY;
        return ACQUIRING;
    }
    public boolean shouldRetry(long now,boolean active,boolean fine,boolean locationEnabled,
                               boolean registered,boolean pending) {
        if(!active||!fine||!locationEnabled||pending||now<nextRequestAt)return false;
        return !registered||age(now,lastFreshAt>=0?lastFreshAt:startedAt)>=STALE_MS;
    }
    public long getReceivedFixCount(){return receivedCount;}
    public long getFreshFixCount(){return freshCount;}
    public long getUsableFixCount(){return usableCount;}
    public long getRequestCount(){return requestCount;}
    public long freshAgeMillis(long now){return lastFreshAt<0?-1:age(now,lastFreshAt);}
    public long usableAgeMillis(long now){return lastUsableAt<0?-1:age(now,lastUsableAt);}
}
