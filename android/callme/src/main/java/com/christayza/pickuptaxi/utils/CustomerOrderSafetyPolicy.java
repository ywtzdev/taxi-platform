package com.christayza.pickuptaxi.utils;
import java.util.Locale;
/** Pure presentation and list ownership rules; backend authorization remains authoritative. */
public final class CustomerOrderSafetyPolicy {
    private CustomerOrderSafetyPolicy() {}
    private static String s(String v) { return v == null ? "" : v.trim(); }
    public static boolean ownsPortal(String cid, boolean portal, String creator, boolean manual) {
        return portal && !manual && !s(cid).isEmpty() && s(cid).equals(s(creator));
    }
    public static boolean ownsCreator(String uid, String phone, String creator, String createdBy, boolean manual) {
        if (manual || s(uid).isEmpty() || s(phone).isEmpty()) return false;
        // A nonblank immutable creator ID always overrides phone matching.
        if (!s(creator).isEmpty()) return s(uid).equals(s(creator));
        return s(phone).equals(s(createdBy));
    }
    public static boolean searching(String status, String driverPhone, String driverId, boolean manual, boolean departed) {
        if (manual || departed || !s(driverPhone).isEmpty() || !s(driverId).isEmpty()) return false;
        String state = s(status).toLowerCase(Locale.ROOT);
        return state.equals("pending") || state.equals("searching") || state.equals("waiting");
    }
}
