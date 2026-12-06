package com.christayza.pickuptaxi.utils;

public final class MeterGpsHealthRegression {
    private static int checks;
    private static void check(boolean condition,String name) {
        checks++;
        if(!condition)throw new AssertionError(name);
    }
    private static MeterGpsHealth started() {
        MeterGpsHealth h=new MeterGpsHealth();h.reset(1000L);return h;
    }
    public static void main(String[] args) {
        MeterGpsHealth h=started();
        check(h.status(1000,true,true,true)==MeterGpsHealth.ACQUIRING,"initial acquiring");
        check(h.shouldRetry(1000,true,true,true,false,false),"first registration allowed");
        h.onRequest(1000);
        check(!h.shouldRetry(30999,true,true,true,false,false),"no early retry");
        check(h.shouldRetry(31000,true,true,true,false,false),"30s retry");
        h.onRequest(31000);
        check(!h.shouldRetry(90999,true,true,true,false,false),"60s backoff");
        check(h.shouldRetry(91000,true,true,true,false,false),"second retry");
        h.onRequest(91000);
        check(!h.shouldRetry(210999,true,true,true,false,false),"120s cap interval");
        check(h.shouldRetry(211000,true,true,true,false,false),"capped retry due");
        h.onRequest(211000);
        check(!h.shouldRetry(330999,true,true,true,false,false),"cap retained");
        check(h.shouldRetry(331000,true,true,true,false,false),"cap retained at boundary");

        h=started();h.onRequest(1000);
        check(!h.shouldRetry(90999,true,true,true,true,false),"registered grace period");
        check(h.shouldRetry(91000,true,true,true,true,false),"registration success cannot hide callback stall");
        check(h.status(91000,true,true,true)==MeterGpsHealth.NO_FRESH_FIX,"silent GPS visible");
        h.onRequest(91000);
        check(h.status(92000,true,true,true)==MeterGpsHealth.NO_FRESH_FIX,"re-register cannot mask missing fix");
        check(!h.shouldRetry(999999,true,true,true,true,true),"pending request never duplicated");

        h=started();h.onRequest(1000);
        // Fresh stationary/Waiting fixes are healthy even when billed distance stays exactly zero.
        for(long t=1000;t<=3_601_000;t+=15000) {
            h.onFix(t,true,true);
            check(h.status(t,true,true,true)==MeterGpsHealth.HEALTHY,"stationary fresh health");
            check(!h.shouldRetry(t,true,true,true,true,false),"stationary must not reconnect");
        }
        check(h.getFreshFixCount()==241,"stationary delivery count");
        check(h.getRequestCount()==1,"one request during healthy stationary hour");

        h=started();h.onRequest(1000);h.onFix(2000,true,true);
        check(h.status(62000,true,true,true)==MeterGpsHealth.ACQUIRING,"silence does not falsely mean poor accuracy");
        for(long t=17000;t<=107000;t+=15000)h.onFix(t,false,false);
        check(h.status(107000,true,true,true)==MeterGpsHealth.NO_FRESH_FIX,"cached fixes do not mask stale GPS");
        check(h.shouldRetry(107000,true,true,true,true,false),"stale delivery retries");
        h.onFix(108000,true,true);
        check(h.status(108000,true,true,true)==MeterGpsHealth.HEALTHY,"fresh GPS recovers");
        check(!h.shouldRetry(108000,true,true,true,true,false),"fresh GPS stops reconnects");

        h=started();
        for(long t=1000;t<=121000;t+=15000)h.onFix(t,true,false);
        check(h.status(121000,true,true,true)==MeterGpsHealth.LOW_ACCURACY,"fresh but inaccurate GPS is distinct");
        check(!h.shouldRetry(121000,true,true,true,true,false),"weak accuracy does not thrash active registration");
        check(h.getUsableFixCount()==0,"accuracy gate preserved");

        h=started();
        check(h.status(1000,true,false,true)==MeterGpsHealth.PERMISSION_MISSING,"permission status");
        check(h.status(1000,true,true,false)==MeterGpsHealth.LOCATION_DISABLED,"location status");
        for(boolean registered:new boolean[]{false,true}) {
            check(!h.shouldRetry(999999,false,true,true,registered,false),"idle/paused no retry");
            check(!h.shouldRetry(999999,true,false,true,registered,false),"denied permission no retry");
            check(!h.shouldRetry(999999,true,true,false,registered,false),"disabled location no retry");
        }
        check(h.status(999999,false,false,false)==MeterGpsHealth.IDLE,"inactive state dominates");
        check(h.shouldRetry(999999,true,true,true,false,false),"conditions restored allow recovery");
        h.onRequest(999999);h.onFix(1_000_000,true,true);
        check(h.status(1_000_000,true,true,true)==MeterGpsHealth.HEALTHY,"permission restore and fresh fix");
        h.reset(2_000_000);
        check(h.getFreshFixCount()==0&&h.getRequestCount()==0,"new trip clears diagnostics");
        check(h.status(2_000_000,true,true,true)==MeterGpsHealth.ACQUIRING,"new trip cannot inherit healthy status");
        check(!h.shouldRetry(1_999_999,true,true,true,true,false),"clock reversal no false stall");
        System.out.println("PRODUCTION_GPS_HEALTH_CHECKS="+checks+"; PASS");
    }
}
