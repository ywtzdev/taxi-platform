# legacy/ — original Appwrite function source, UNMODIFIED

`business-ops/`, `settlement/`, `push-events/`, `order-alerts/` are byte-for-byte copies of the code that was
ACTIVE on Appwrite Cloud (downloaded 2026-11-03, deployment ids in `functions.json`, checksums in `DEPLOYED.SHA256`).
`node_modules/node-appwrite` is OUR shim that routes the SDK calls into the Postgres emulator.
They run inside callme-core through `src/compat/emulator.js`, which answers the code's Appwrite REST
calls from Postgres inside one transaction per request. Do not edit these files: parity with the
production behaviour depends on them being identical. Fix behaviour in new code instead.

## Changes made after the move to callme-core (hashes in DEPLOYED.SHA256 updated with each)

* `business-ops/main.js` — CALLME_RELEASE_TO_DISTANCE_V1: a released start-only Customer order is dispatched as a
  DISTANCE order around the customer's pickup pin (was: Global broadcast).
* `push-events/main.js` — CALLME_STAFF_DISTANCE_BANDS_V1: Driver/Staff distance orders go to every driver of a band
  at once (D1 1 km, D2 2 km, D3 3 km, D4 4 km, then Global; band time = distance relay setting, default 15 s).
* `push-events/main.js` — CALLME_PUSH_TOKEN_SAFETY_V1 / CALLME_USER_CACHE_FRESHNESS_V1 / CALLME_PUSH_WARM_START_V1:
  a dead push token no longer removes a driver from dispatch (the offer is still created), a token is cleared only if
  it is still the dead one (a phone's new token was being wiped), the cached recipient lists are re-read as soon as
  UserAccount changes (was: up to 60 s stale), and the FCM sign-in is fetched at worker start.
* `push-events/main.js` — CALLME_BULK_OFFERS_V1: all new offers of a wave are written in one statement (was one per
  driver; with ~1000 drivers the last saw the order ~4 s late). Existing offers keep the original per-driver path.
* `push-events/main.js` — CALLME_PUSH_ERROR_SUMMARY_V1: one log line per send with the reasons pushes failed.
* `push-events/main.js` — CALLME_ACCEPT_AFTER_AUDIO_V1: a non-VIP Global offer is locked for the voice note + 3 s
  (was 3 s); VIP 0 s. Distance offers unchanged.
* `business-ops/customer-fare-quote-v1.js` — CALLME_FARE_FASTEST_ROUTE_V1: the fixed Customer price uses the road
  route cars normally take (openrouteservice "fastest"), not the shortest possible road.
* `business-ops/main.js` — CUSTOMER_ORDERS_PAGE also returns `customerDemandFare` (the Customer saw the price
  without the demands the driver added).
* `settlement/main.js` — CALLME_CUSTOMER_FIXED_DEMANDS_V1: a fixed-price Customer trip may include demands
  (extra charges) the driver added; total = fixed price + demands + admin commission.
