// Customer point of view, end to end, against a running Mingalarpar scratch stack (api + worker):
// register -> staff approval -> login -> phone rule -> wallet gate -> fare quote -> booking -> driver offer ->
// accept -> tracking -> cancel rules -> phone change rule -> delete frees the phone -> permanent ban blocks.
// Prints PASS/FAIL lines plus INFO lines (observed rules). Env: TARGET (api), DATABASE_URL (scratch *_test db).
// Uses e2c-* / 0985xxxxxx test identities only and removes them afterwards.
import crypto from 'node:crypto';
import { pool } from '../src/db.js';
import { hashProof } from '../src/credentials.js';
if (!/_test$/.test(new URL(process.env.DATABASE_URL).pathname)) throw new Error('e2e-customer only runs on a *_test database');
const TARGET = process.env.TARGET, BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const op = (p) => `${p}:${Date.now()}:${crypto.randomUUID()}`;
const lines = []; let failed = 0;
const check = (ok, label, detail = '') => { lines.push(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail !== '' ? '  — ' + detail : ''}`); if (!ok) failed++; return ok; };
const info = (label, detail = '') => lines.push(`INFO  ${label}${detail !== '' ? '  — ' + detail : ''}`);
const post = async (body) => { const r = await fetch(TARGET + BO, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) }; };
const bo = (token, action, extra = {}) => post({ action, sessionToken: token, operationKey: op(action), ...extra });
const why = (r) => r.body?.code ? `${r.body.code}: ${r.body.message || ''}` : (r.body?.message || `HTTP ${r.status}`);
const one = async (sql, p) => (await pool.query(sql, p)).rows[0];
const PICK = { lat: 16.8053, lng: 96.1561 };
const staff = { id: 'e2c-admin', phone: '0985100001', uid: 'E2C1', role: 'SuperAdmin' };
const drivers = [
  { id: 'e2c-d1', phone: '0985100002', uid: 'E2C2', lat: PICK.lat + 0.002, lng: PICK.lng },
  { id: 'e2c-d2', phone: '0985100003', uid: 'E2C3', lat: PICK.lat + 0.02, lng: PICK.lng },
];
const custA = { phone: '0985200001', name: 'E2C Customer A', proof: sha('e2c-a') };
const custB = { phone: '0985200002', name: 'E2C Customer B', proof: sha('e2c-b') };
const testPhones = [staff.phone, ...drivers.map((d) => d.phone), custA.phone, custB.phone];
const cleanup = async () => {
  const ids = (await pool.query(`SELECT "userId" FROM app."UserAccount" WHERE phone = ANY($1)`, [testPhones])).rows.map((r) => r.userId).filter(Boolean);
  const orders = `SELECT "$id" FROM app."RideOrder" WHERE "creatorId" = ANY($1) OR "createdBy" = ANY($2)`;
  for (const t of ['DispatchOffer', 'DispatchClaim']) await pool.query(`DELETE FROM app."${t}" WHERE "orderId" IN (${orders})`, [ids, testPhones]).catch(() => {});
  await pool.query(`DELETE FROM app."RideOrder" WHERE "creatorId" = ANY($1) OR "createdBy" = ANY($2)`, [ids, testPhones]).catch(() => {});
  for (const t of ['ActiveDriverLocation', 'DriverProfile', 'RegistrationRequest']) await pool.query(`DELETE FROM app."${t}" WHERE phone = ANY($1)`, [testPhones]).catch(() => {});
  const accounts = (await pool.query(`SELECT "$id" FROM app."UserAccount" WHERE phone = ANY($1)`, [testPhones])).rows.map((r) => r.$id);
  await pool.query(`DELETE FROM backend_account_archive WHERE account_id = ANY($1)`, [accounts]).catch(() => {});
  await pool.query(`DELETE FROM backend_retired_user_id WHERE account_id = ANY($1) OR collection = 'e2c'`, [accounts]).catch(() => {});
  await pool.query(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" = ANY($1)`, [accounts]).catch(() => {});
  await pool.query(`DELETE FROM app."UserAccount" WHERE "$id" = ANY($1)`, [accounts]).catch(() => {});
};
const login = async (phone, proof, deviceId) => post({ action: 'ISSUE_SESSION', phone, passcodeProof: proof, deviceId });
try {
  await cleanup();
  // fixtures: one SuperAdmin and two online drivers near the pickup
  const staffProof = sha('e2c-staff');
  for (const u of [{ ...staff, proof: staffProof }, ...drivers.map((d) => ({ ...d, role: 'Driver', proof: staffProof }))]) {
    await pool.query(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"bannedUntil","currentDeviceId","vehicleClass")
      VALUES ($1,now(),now(),$2,$3,$4,$5,'E2C '||$5,100000,0,'','EV')`, [u.id, u.phone, await hashProof(u.proof), u.role, u.uid]);
    if (u.role === 'Driver') {
      await pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","vehicleClass") VALUES ($1,now(),now(),$2,'E2C','E2C-1','EV','EV')`, ['e2c-p-' + u.uid, u.phone]).catch(async () =>
        pool.query(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType") VALUES ($1,now(),now(),$2,'E2C','E2C-1','EV')`, ['e2c-p-' + u.uid, u.phone]));
      await pool.query(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,role,lat,lng,bearing,"lastUpdated","isTracking") VALUES ($1,now(),now(),$2,'Driver',$3,$4,0,$5,false)`,
        ['e2c-l-' + u.uid, u.phone, u.lat, u.lng, Date.now()]);
    }
    u.token = (await login(u.phone, u.proof, 'e2c-' + u.uid)).body?.result?.sessionToken;
    Object.assign(u.role === 'Driver' ? drivers.find((d) => d.id === u.id) : staff, { token: u.token });
  }
  check(!!staff.token && drivers.every((d) => d.token), 'fixtures: SuperAdmin and 2 drivers signed in');
  const keepFresh = setInterval(() => pool.query(`UPDATE app."ActiveDriverLocation" SET "lastUpdated"=$1 WHERE phone = ANY($2)`, [Date.now(), drivers.map((d) => d.phone)]).catch(() => {}), 5000);

  // 1. registration needs staff approval
  let r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: custA.name, phone: custA.phone, passcodeProof: custA.proof });
  check(r.body?.ok === true, 'customer registers (PUBLIC_CUSTOMER_REGISTER)', JSON.stringify(r.body?.result || why(r)));
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: custA.name, phone: custA.phone, passcodeProof: custA.proof });
  check(r.body?.ok !== true, 'registering again while pending is refused', why(r));
  r = await login(custA.phone, custA.proof, 'e2c-ca');
  check(!r.body?.result?.sessionToken, 'login before staff approval is refused', why(r));
  const reqRow = await one(`SELECT "$id" FROM app."RegistrationRequest" WHERE phone=$1`, [custA.phone]);
  r = await bo(staff.token, 'REGISTRATION_REVIEW', { requestId: reqRow?.$id, decision: 'approve', selectedRole: 'Customer' });
  check(r.body?.ok === true, 'staff approves the registration as Customer', r.body?.result?.userId || why(r));
  custA.uid = r.body?.result?.userId;
  r = await login(custA.phone, custA.proof, 'e2c-ca');
  custA.token = r.body?.result?.sessionToken;
  check(!!custA.token, 'customer signs in after approval', custA.token ? `role ${r.body?.result?.role || r.body?.result?.account?.role || '?'}` : why(r));

  // 2. phone rule
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: 'dup', phone: custA.phone, passcodeProof: custA.proof });
  check(r.body?.code === 'PHONE_ALREADY_REGISTERED', 'same phone cannot register again (customer form)', why(r));
  r = await post({ action: 'PUBLIC_REGISTRATION_SUBMIT', phone: custA.phone, passcodeProof: sha('x'), name: 'dup', requestedRole: 'Driver', vehicleClass: 'EV' });
  check(r.body?.code === 'PHONE_ALREADY_REGISTERED', 'same phone cannot register as a Driver either', why(r));
  r = await post({ action: 'PUBLIC_REGISTRATION_SUBMIT', phone: '+95' + custA.phone.slice(1), passcodeProof: sha('x'), name: 'dup', requestedRole: 'Driver', vehicleClass: 'EV' });
  check(r.body?.code === 'PHONE_ALREADY_REGISTERED', 'other phone format (+959…) is recognised as the same phone', why(r));

  // 3. wallet gate and fare quote
  r = await bo(custA.token, 'CUSTOMER_WALLET_STATUS');
  info('new customer wallet', JSON.stringify(r.body?.result ?? why(r)).slice(0, 200));
  const draft1 = crypto.randomUUID();
  const quote = async (id, extra = {}) => bo(custA.token, 'CUSTOMER_FARE_QUOTE', { orderDocumentId: id, dispatchType: 'DISTANCE', requestedVehicleClass: 'EV', pickupLat: PICK.lat, pickupLng: PICK.lng, ...extra });
  r = await quote(draft1);
  check(r.body?.ok === true, 'fare quote without destination (meter fare)', r.body?.ok ? `fixed=${r.body.result.fixed} startFare=${r.body.result.startFare} commission=${r.body.result.adminCommissionKs}` : why(r));
  const evStart = r.body?.result?.startFare;
  const rOthers = await bo(custA.token, 'CUSTOMER_FARE_QUOTE', { orderDocumentId: crypto.randomUUID(), dispatchType: 'DISTANCE', requestedVehicleClass: 'OTHERS', pickupLat: PICK.lat, pickupLng: PICK.lng });
  check(rOthers.body?.ok === true && evStart - rOthers.body.result.startFare === 1000, 'EV / Fielder start fare is 1,000 Ks more than Others', `EV ${evStart} vs Others ${rOthers.body?.result?.startFare}`);
  const rFixed = await quote(crypto.randomUUID(), { dropoffLat: PICK.lat + 0.03, dropoffLng: PICK.lng + 0.02 });
  info('fare quote with destination (fixed fare, needs the road router)', rFixed.body?.ok ? `total ${rFixed.body.result.totalFareKs} Ks, ${rFixed.body.result.distanceMeters} m` : why(rFixed));
  const order = (id, q) => ({ customId: id, customerPhone: custA.phone, pickupAddress: 'E2C pickup', dropoffAddress: '', pickupLat: PICK.lat, pickupLng: PICK.lng,
    mapLink: '', audioBase64: '', status: 'pending', timestamp: Date.now(), isDongOrder: q.fixed === true, dongPrice: 0, appCommission: 0, adminOrderCommission: 0,
    serviceFee: 0, customServiceFee: 0, domeFee: 0, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
    alertRequestedAt: Date.now(), alertExpiresAt: Date.now() + 120000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'DISTANCE',
    dispatchCenterLat: PICK.lat, dispatchCenterLng: PICK.lng, dispatchCenterName: 'E2C pickup', dispatchCenterSource: 'CUSTOMER_PICKUP', dispatchCenterRef: '',
    dispatchStartedAt: Date.now(), dispatchWave: '', dispatchHasClaim: false, dispatchClaimRevealAt: 0, audioDurationMs: 0, customerPortalOrder: true,
    paymentMethod: 'CASH', customerNote: 'E2C test note', requestedVehicleClass: 'EV' });
  const book = (id, q) => bo(custA.token, 'CREATE_ORDER', { orderDocumentId: id, operationKey: 'customer-order:' + id, quoteToken: q.quoteToken || '', orderData: order(id, q) });
  r = await book(draft1, r.body?.result || {});
  info('booking with an empty Trip Wallet (the app itself requires 3,000 Ks)', r.body?.ok ? 'server ACCEPTED it' : why(r));
  if (r.body?.ok) await bo(custA.token, 'CUSTOMER_CANCEL_SEARCH', { orderId: draft1, allowDriverCompensation: false });

  r = await bo(staff.token, 'CUSTOMER_ADMIN_DIRECT_TOPUP', { userId: custA.uid, amount: 5000 });
  check(r.body?.ok === true, 'staff tops up the customer Trip Wallet 5,000 Ks', r.body?.ok ? `wallet ${r.body.result.walletBalance}` : why(r));

  // 4. booking -> nearest driver first -> accept -> tracking
  const id2 = crypto.randomUUID();
  const q2 = (await quote(id2)).body?.result || {};
  r = await book(id2, q2);
  check(r.body?.ok === true, 'customer books a ride (DISTANCE, EV)', r.body?.ok ? `order ${r.body.result.displayId || ''} status ${r.body.result.status || ''}` : why(r));
  let offer = null, others = null;
  for (let k = 0; k < 60 && !offer; k++) { await sleep(500); offer = await one(`SELECT "userId",wave,"acceptNotBefore","expiresAt" FROM app."DispatchOffer" WHERE "orderId"=$1 ORDER BY "$createdAt" LIMIT 1`, [id2]); }
  others = Number((await one(`SELECT count(*) FROM app."DispatchOffer" WHERE "orderId"=$1`, [id2]))?.count || 0);
  check(offer?.userId === drivers[0].uid, 'the nearest eligible driver is offered first', offer ? `${offer.userId} wave ${offer.wave}, ${others} offer(s) so far, window ${Math.round((offer.expiresAt - offer.acceptNotBefore) / 1000)} s` : 'no offer');
  const staffOffer = await one(`SELECT wave FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id2, staff.uid]);
  info('staff are offered a DISTANCE customer order', staffOffer ? `yes (${staffOffer.wave})` : 'no');
  if (offer) await sleep(Math.max(0, Number(offer.acceptNotBefore) + 100 - Date.now()));
  r = await bo(drivers[0].token, 'CUSTOMER_OFFER_AUDIO_COMPLETE', { orderId: id2 });
  check(r.body?.ok === true, 'driver finishes the order presentation (required before accepting)', r.body?.ok ? '' : why(r));
  const after = await one(`SELECT "acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id2, drivers[0].uid]);
  await sleep(Math.max(0, Number(after?.acceptNotBefore || 0) + 100 - Date.now()));
  r = await bo(drivers[0].token, 'ACCEPT_ORDER', { orderId: id2, driverName: 'E2C', carNo: 'E2C-1', acceptanceLat: drivers[0].lat, acceptanceLng: drivers[0].lng, acceptanceFixAt: Date.now() });
  check(r.body?.ok === true, 'the offered driver accepts', r.body?.result?.status || why(r));
  let st = null;
  for (let k = 0; k < 40; k++) { st = await one(`SELECT status,"acceptedById" FROM app."RideOrder" WHERE "$id"=$1`, [id2]); if (st?.status === 'accepted') break; await sleep(250); }
  check(st?.status === 'accepted' && st.acceptedById === drivers[0].uid, 'order shows accepted by that driver', `${st?.status}/${st?.acceptedById}`);
  r = await bo(drivers[1].token, 'ACCEPT_ORDER', { orderId: id2, driverName: 'X', carNo: 'X', acceptanceLat: drivers[1].lat, acceptanceLng: drivers[1].lng, acceptanceFixAt: Date.now() });
  check(r.body?.ok !== true, 'a second driver cannot take the accepted order', why(r));
  r = await bo(custA.token, 'CUSTOMER_HOME_ORDERS');
  check(r.body?.ok === true && JSON.stringify(r.body.result).includes(id2), 'customer home shows the active ride', r.body?.ok ? '' : why(r));
  r = await bo(custA.token, 'CUSTOMER_DRIVER_TRACKING', { orderId: id2 });
  info('customer driver tracking', r.body?.ok ? JSON.stringify(r.body.result).slice(0, 160) : why(r));

  // 5. cancel rules
  r = await bo(custA.token, 'CUSTOMER_CANCEL_SEARCH', { orderId: id2, allowDriverCompensation: false });
  check(r.body?.ok !== true, 'after acceptance, cancelling without driver compensation is refused', why(r));
  const w0 = (await bo(custA.token, 'CUSTOMER_WALLET_STATUS')).body?.result;
  r = await bo(custA.token, 'CUSTOMER_CANCEL_SEARCH', { orderId: id2, allowDriverCompensation: true, expectedDriverId: drivers[0].uid });
  const w1 = (await bo(custA.token, 'CUSTOMER_WALLET_STATUS')).body?.result;
  info('cancelling an accepted ride with driver compensation', r.body?.ok ? `cancelled; wallet ${JSON.stringify(w0).slice(0, 80)} -> ${JSON.stringify(w1).slice(0, 80)}` : why(r));
  const id3 = crypto.randomUUID();
  await book(id3, (await quote(id3)).body?.result || {});
  r = await bo(custA.token, 'CUSTOMER_CANCEL_SEARCH', { orderId: id3, allowDriverCompensation: false });
  const w2 = (await bo(custA.token, 'CUSTOMER_WALLET_STATUS')).body?.result;
  check(r.body?.ok === true, 'cancelling while still searching is free', r.body?.ok ? `wallet ${JSON.stringify(w2).slice(0, 80)}` : why(r));

  // 6. phone change rule
  r = await bo(custA.token, 'CUSTOMER_PROFILE_UPDATE', { name: custA.name, phone: drivers[1].phone });
  check(r.body?.code === 'PHONE_ALREADY_REGISTERED', 'changing to a phone another account uses is refused', why(r));

  // 6b. a deleted driver: profile goes, history stays and shows "(Deleted)"
  r = await bo(staff.token, 'ACCOUNT_ADMIN_ARCHIVE', { accountId: drivers[0].id, reason: 'E2C delete driver' });
  check(r.body?.ok === true && r.body.result.deleted === true, 'staff permanently deletes the driver who took the ride', r.body?.ok ? '' : why(r));
  const prof = await one(`SELECT count(*)::int n FROM app."DriverProfile" WHERE phone=$1`, [drivers[0].phone]);
  check(prof?.n === 0, "the deleted driver's DriverProfile is deleted too", `profiles left ${prof?.n}`);
  const kept = await one(`SELECT "acceptedById","acceptedByName" FROM app."RideOrder" WHERE "$id"=$1`, [id2]);
  check(!!kept, 'the ride record is kept', kept ? `stored name "${kept.acceptedByName}"` : 'missing');
  await sleep(16000); // label cache refresh in other API processes
  r = await bo(custA.token, 'CUSTOMER_TRIPS');
  const row = (r.body?.result?.rows || []).find((x) => x.acceptedById === drivers[0].uid);
  if (row) check(String(row.acceptedByName || '').endsWith('(Deleted)'), 'customer trip list shows the deleted driver as "(Deleted)"', row.acceptedByName);
  else info('customer trip list: the cancelled ride no longer carries the driver', JSON.stringify((r.body?.result?.rows || []).map((x) => x.acceptedByName)).slice(0, 120));
  const doc = await fetch(`${TARGET}/v1/databases/mingalarpartaxi/collections/RideOrder/documents/${id2}`, { headers: { 'x-callme-session': staff.token } }).then((x) => x.json()).catch(() => ({}));
  if (kept?.acceptedByName) check(String(doc.acceptedByName || '').endsWith('(Deleted)'), 'staff screens (documents API) show the deleted driver as "(Deleted)"', doc.acceptedByName || JSON.stringify(doc).slice(0, 80));

  // 6c. a ride that departs: distance mark and SOS
  {
    const id4 = crypto.randomUUID();
    r = await book(id4, (await quote(id4)).body?.result || {});
    let o4 = null;
    for (let k = 0; k < 60 && !o4; k++) { await sleep(500); o4 = await one(`SELECT "userId","acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND status='OFFERED' ORDER BY "$createdAt" DESC LIMIT 1`, [id4]); }
    const d4 = drivers.find((d) => d.uid === o4?.userId);
    check(!!d4, 'second ride: the remaining driver is offered', o4?.userId || 'no offer');
    if (d4) {
      await bo(d4.token, 'CUSTOMER_OFFER_AUDIO_COMPLETE', { orderId: id4 });
      const a4 = await one(`SELECT "acceptNotBefore" FROM app."DispatchOffer" WHERE "orderId"=$1 AND "userId"=$2`, [id4, d4.uid]);
      await sleep(Math.max(0, Number(a4?.acceptNotBefore || 0) + 100 - Date.now()));
      r = await bo(d4.token, 'ACCEPT_ORDER', { orderId: id4, driverName: 'E2C', carNo: 'E2C-2', acceptanceLat: d4.lat, acceptanceLng: d4.lng, acceptanceFixAt: Date.now() });
      for (let k = 0; k < 40; k++) { if ((await one(`SELECT status FROM app."RideOrder" WHERE "$id"=$1`, [id4]))?.status === 'accepted') break; await sleep(250); }
      r = await bo(d4.token, 'START_ORDER', { orderId: id4 });
      check(r.body?.ok === true, 'driver starts the trip (departed)', r.body?.ok ? '' : why(r));
      r = await bo(custA.token, 'CUSTOMER_RIDE_SOS', { orderId: id4, operationKey: 'e2c-sos-1' });
      check(r.body?.ok === true && r.body.result.sent === true, 'customer SOS works as soon as the trip has departed', r.body?.ok ? '' : why(r));
      const sos = await one(`SELECT count(*)::int n FROM app."ChatMessage" WHERE "chatCategory"='support_chats' AND "channelId"=$1 AND text LIKE 'SOS%'`, [custA.phone]);
      check(sos?.n === 1, 'the SOS reaches the Admin support chat', `messages ${sos?.n}`);
      r = await bo(d4.token, 'MARK_ORDER_DISTANCE_THRESHOLD', { orderId: id4 });
      check(r.body?.ok === true, 'driver app marks 100 m travelled', r.body?.ok ? '' : why(r));
      r = await bo(custA.token, 'CUSTOMER_CANCEL_SEARCH', { orderId: id4, allowDriverCompensation: true, expectedDriverId: d4.uid });
      check(r.body?.ok !== true, 'a departed ride can no longer be cancelled by the customer', why(r));
    }
    await pool.query(`UPDATE app."RideOrder" SET status='completed' WHERE "$id"=$1`, [id4]);
    await pool.query(`DELETE FROM app."ChatMessage" WHERE "channelId"=$1`, [custA.phone]).catch(() => {});
  }

  // 7. Delete frees the phone
  r = await bo(staff.token, 'CUSTOMER_ADMIN_DELETE', { userId: custA.uid, reason: 'E2C delete test' });
  check(r.body?.ok === true && r.body.result.deleted === true, 'staff permanently deletes the customer (CUSTOMER_ADMIN_DELETE)', r.body?.ok ? JSON.stringify(r.body.result).slice(0, 100) : why(r));
  r = await login(custA.phone, custA.proof, 'e2c-ca');
  check(!r.body?.result?.sessionToken, 'deleted customer can no longer sign in', why(r));
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: custA.name, phone: custA.phone, passcodeProof: custA.proof });
  check(r.body?.ok === true, 'after a permanent Delete the same phone may register again', r.body?.ok ? '' : why(r));
  const reqA2 = await one(`SELECT "$id" FROM app."RegistrationRequest" WHERE phone=$1 AND status='pending'`, [custA.phone]);
  r = await bo(staff.token, 'REGISTRATION_REVIEW', { requestId: reqA2?.$id, decision: 'approve', selectedRole: 'Customer' });
  const newUid = r.body?.result?.userId;
  check(r.body?.ok === true && newUid && newUid !== custA.uid, 'the new account gets a NEW User ID (the deleted one is never reused)', `old ${custA.uid}, new ${newUid || why(r)}`);
  r = await login(custA.phone, custA.proof, 'e2c-ca2');
  check(!!r.body?.result?.sessionToken, 'the new account signs in normally', r.body?.result?.sessionToken ? '' : why(r));
  r = await bo(r.body?.result?.sessionToken, 'CUSTOMER_TRIPS');
  check(r.body?.ok === true && !JSON.stringify(r.body.result).includes(id2), 'the new account does not see the old account\'s rides', r.body?.ok ? '' : why(r));

  // 8. permanent ban blocks forever
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: custB.name, phone: custB.phone, passcodeProof: custB.proof });
  const reqB = await one(`SELECT "$id" FROM app."RegistrationRequest" WHERE phone=$1`, [custB.phone]);
  r = await bo(staff.token, 'REGISTRATION_REVIEW', { requestId: reqB?.$id, decision: 'approve', selectedRole: 'Customer' });
  const accB = await one(`SELECT "$id" FROM app."UserAccount" WHERE phone=$1`, [custB.phone]);
  r = await bo(staff.token, 'ACCOUNT_ADMIN_PERMANENT_BAN', { accountId: accB?.$id, accountKind: 'UserAccount', reason: 'E2C permanent ban test' });
  check(r.body?.ok === true, 'SuperAdmin permanently bans customer B', r.body?.ok ? '' : why(r));
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: 'again', phone: custB.phone, passcodeProof: custB.proof });
  check(r.body?.code === 'PHONE_PERMANENTLY_BANNED', 'banned phone cannot register again; ban message shown', why(r));
  r = await bo(staff.token, 'CUSTOMER_ADMIN_DELETE', { userId: (await one(`SELECT "userId" FROM app."UserAccount" WHERE "$id"=$1`, [accB?.$id]))?.userId, reason: 'E2C delete banned' });
  r = await post({ action: 'PUBLIC_CUSTOMER_REGISTER', name: 'again', phone: custB.phone, passcodeProof: custB.proof });
  check(r.body?.code === 'PHONE_PERMANENTLY_BANNED', 'banned phone stays banned after the account is deleted', why(r));
  clearInterval(keepFresh);
  // lift the test ban so the registry keeps no test data
  await pool.query(`DELETE FROM backend_permanent_phone_ban_account WHERE account_id=$1`, [accB?.$id]).catch(() => {});
} catch (e) { check(false, 'unexpected error', e.stack?.split('\n').slice(0, 3).join(' | ') || e.message); }
finally { await cleanup().catch(() => {}); await pool.end(); }
console.log(lines.join('\n'));
console.log(failed ? `E2E CUSTOMER: ${failed} check(s) FAILED` : `E2E CUSTOMER: all ${lines.filter((l) => l.startsWith('PASS')).length} checks passed`);
