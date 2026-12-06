package com.christayza.pickuptaxi.utils;
/** Stable pseudo-random choice per ride and assigned driver; no disk or network access. */
public final class TaxiVariantPolicy {
 private TaxiVariantPolicy(){}
 public static int variant(String orderId, String driverId) {
  String key=(orderId==null?"":orderId)+":"+(driverId==null?"":driverId);
  long seed=0xcbf29ce484222325L;
  for(int i=0;i<key.length();i++){seed^=key.charAt(i);seed*=0x100000001b3L;}
  return new java.util.Random(seed).nextInt(2);
 }
}
