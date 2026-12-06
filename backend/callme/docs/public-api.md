# Public API (replaces Appwrite for the Android app)

Base: `https://callme.kaitykoko.net/v1`. This is the same REST, realtime and storage protocol as the app's
bundled SDK (`callme-appwrite-5.0.0-realtime-safe.aar`).

| Appwrite feature | callme-core | Code |
|---|---|---|
| Functions `createExecution` | `POST /v1/functions/:id/executions`, original code + native actions | `src/app.js`, `src/compat`, `src/native` |
| Databases (236 call sites) | `/v1/databases/callmetaxi/collections/:c/documents[/:id]` | `src/public/documents.js` |
| Realtime | `wss://…/v1/realtime?project=…&channels[]=…` | `src/public/realtime.js` |
| Storage | `/v1/storage/buckets/:b/files[/:id[/view\|/download]]` (also chunked uploads) | `src/public/documents.js` |

## Who is calling
The caller is identified by the business-ops session token, checked with the original `actorFromSession` rules.
- **Header:** `X-Callme-Session: <token>`.
- **Cookie:** `callme_session`. The server mirrors the header into the SDK cookie jar, so the realtime socket is authenticated too.
- **No token, or an invalid one:** the caller is anonymous.

## Rules per collection

| Collection | Read | Write |
|---|---|---|
| UserAccount | Signed-in users read everything except `passcode`. Anonymous callers can only check one phone (`$id`, `phone`, `role`) | **Self:** fcmToken, currentDeviceId, name, passcode, firstLogin, profileImageUrl. **Staff:** everything else, but never above their own role. **Delete:** Admin and above |
| DriverProfile | Signed-in | Own phone, or staff. **Delete:** staff |
| RideOrder | Drivers and staff see all. Customers see only their own orders | None (actions only) |
| TripRecord | Drivers and staff | None |
| ChatMessage | Drivers and staff see all. Customers see their own channels and orders | **Create:** the sender must be yourself (`senderId=system` allowed for drivers/staff). **Update:** drivers/staff, but sender and channel fields are staff-only. **Delete:** staff |
| ActiveDriverLocation | Drivers and staff | Own phone only. Staff can delete any |
| AppSettings | Public | SuperAdmin |
| AppUpdateSettings, AnnouncementV1, AppGuide* | Public | None |
| TopUpRecord | Staff see all. Others see their own | Own record with `pending` status, or staff. **Update:** staff |
| RedeemCode | Staff see all. Others see their own, or one code looked up by exact value | Staff (drivers use the actions below) |
| WalletHistory | Staff see all. Others see their own | Staff |
| RegistrationRequest | Staff see all. Anyone can read one phone, without passcode or fcmToken | **Create:** anyone, but only a clean `pending` request. **Re-apply:** only after a decline. **Review:** staff |
| SystemCounters | Drivers and staff | Drivers and staff (`count` only) |
| AppVersionTracking, UpdateLogs, ChatExpiration | Own records | Own records |
| Everything else (sessions, finance ledgers, dispatch, Customer…) | **Never** | **Never** |

## Realtime
- Every committed write is sent to subscribers, whether it comes from the API, the worker or the original functions. It goes through Postgres `NOTIFY rt`.
- Each socket receives only documents its session may read, with the same rules and field stripping as above.
- ActiveDriverLocation events are coalesced: each socket gets at most 1 event per document per second, newest only.

## New server actions (replace direct money writes from the phone)

| Action | Body | Result |
|---|---|---|
| `DRIVER_REDEEM_APPLY` | `{code}` | `{amount, message, success}`. Atomic, credits only once. Writes the same WalletHistory and ChatMessage notice as before |
| `DRIVER_REDEEM_GENERATE` | `{amount, operationKey}` | `{code, amount, duplicate}`. Debits cashWallet (never below 0) and is idempotent |

## App changes needed (Test project, to be reviewed)
1. Change the endpoint to `https://callme.kaitykoko.net/v1`.
2. After `ISSUE_SESSION`, after a session restore, and on logout, call:
   ```kotlin
   AppwriteClient.client.addHeader("X-Callme-Session", token)   // "" on logout
   ```
   The business-ops calls stay as they are, because they already send `sessionToken` in the body.
3. Replace two money paths:
   - `FinanceRepository.applyRedeemCode` (driver) → `V39BusinessApi.call("DRIVER_REDEEM_APPLY", {code})`
   - `FinanceRepository.generateRedeemCode` → `V39BusinessApi.call("DRIVER_REDEEM_GENERATE", {amount, operationKey})`
4. Use the new Firebase project `google-services.json` (`callmetaxi-8ac7c`). Never commit it.
