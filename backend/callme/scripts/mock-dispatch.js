// Mock dispatch test on the live server with the worker running (test accounts only, all removed at the end):
//   10 test drivers online (8901-8910): 8903 + 8904 are VIP, 8909 + 8910 are busy (on an accepted order).
//   8901 (A) and 8902 (B) each post an order with a voice note at the same moment.
//   Checks for each order: every other test driver gets it (the creator does not), VIP + free drivers at once
//   (G1), busy drivers 5 s later (G2), accept lock 0 s for VIP and 3 s for the others; ~6 s after posting the
//   creator cancels it, and the cancel is checked.
//   docker compose -p callme-core exec -T api node scripts/mock-dispatch.js
import crypto from 'node:crypto';
import { pool } from '../src/db.js';

const API = process.env.SMOKE_API || 'http://127.0.0.1:8080';
const BO = '/v1/fn/callmetaxi-v39-business-ops-v1';
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');
const PASS = sha(crypto.randomBytes(8).toString('hex')), RUN = 'mock-' + Date.now();
const post = async (body) => { const r = await fetch(API + BO, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }); return r.json().catch(() => ({})); };
const bo = async (token, action, payload = {}) => { const r = await post({ action, sessionToken: token, ...payload }); if (!r.ok) throw new Error(`${action}: ${r.code} ${r.message}`); return r.result; };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const q = (sql, p) => pool.query(sql, p);

const users = Array.from({ length: 10 }, (_, i) => {
  const n = String(i + 1).padStart(2, '0'), uid = '89' + n;
  return { id: 'mock-user-' + n, uid, phone: '09000089' + n, name: 'MOCK ' + n, vip: uid === '8903' || uid === '8904', busy: uid === '8909' || uid === '8910' };
});
const A = users[0], B = users[1];
const made = [], fakeBusy = [];
const results = []; let failed = 0;
const check = (ok, label, detail = '') => { results.push([ok, label, detail]); if (!ok) failed++; };

try {
  // ---------- setup
  for (const u of users) {
    await q(`INSERT INTO app."UserAccount" ("$id","$createdAt","$updatedAt",phone,passcode,role,"userId",name,balance,"cashWallet","bannedUntil","currentDeviceId","fcmToken")
      VALUES ($1,now(),now(),$2,$3,'Driver',$4,$5,100000,0,0,'',$6) ON CONFLICT ("$id") DO UPDATE SET "$updatedAt" = now(), passcode = EXCLUDED.passcode, "currentDeviceId" = '', balance = 100000, "fcmToken" = EXCLUDED."fcmToken"`,
      [u.id, u.phone, PASS, u.uid, u.name, 'mock-token-' + u.uid]);
    await q(`INSERT INTO app."DriverProfile" ("$id","$createdAt","$updatedAt",phone,name,"carNo","carType","hasCng") VALUES ($1,now(),now(),$2,$3,'MOCK-' || $4,'Test',false) ON CONFLICT DO NOTHING`, [u.id + '-profile', u.phone, u.name, u.uid]);
    await q(`INSERT INTO app."ActiveDriverLocation" ("$id","$createdAt","$updatedAt",phone,lat,lng,bearing,"lastUpdated","isTracking",role) VALUES ($1,now(),now(),$2,16.8,96.15,0,$3,false,'Driver')
      ON CONFLICT ("$id") DO UPDATE SET "lastUpdated" = EXCLUDED."lastUpdated"`, ['loc-' + u.id, u.phone, Date.now()]);
    if (u.vip) await q(`INSERT INTO app."DispatchVip" ("$id","$createdAt","$updatedAt","userId",enabled,"updatedAt") VALUES ($1,now(),now(),$2,true,$3) ON CONFLICT ("$id") DO UPDATE SET enabled = true`, ['vip-' + u.id, u.uid, Date.now()]);
    if (u.busy) { const id = 'mock-busy-' + u.uid; fakeBusy.push(id);
      await q(`INSERT INTO app."RideOrder" ("$id","$createdAt","$updatedAt","customId",status,"acceptedById","acceptedBy","isManualTrip","timestamp","createdBy","creatorId","pickupAddress","customerPhone")
        VALUES ($1,now(),now(),$1,'accepted',$2,$3,false,$4,'0900000000','0000','MOCK busy','0900000000') ON CONFLICT DO NOTHING`, [id, u.uid, u.phone, Date.now()]); }
  }
  for (const u of [A, B]) u.token = (await bo(undefined, 'ISSUE_SESSION', { phone: u.phone, passcodeProof: PASS, deviceId: RUN + '-' + u.uid })).sessionToken;
  const audio = (await q(`SELECT bucket, id FROM app."_files" WHERE mime LIKE 'audio/%' OR name ~* '\\.(m4a|aac|mp3|wav|ogg|3gp|amr)$' ORDER BY created_at DESC NULLS LAST LIMIT 1`)).rows[0];
  const audioUrl = audio ? `https://callme.kaitykoko.net/v1/storage/buckets/${audio.bucket}/files/${audio.id}/view?project=callme` : '';
  const settings = (await q(`SELECT * FROM app."AppSettings" LIMIT 1`)).rows[0] || {};

  // ---------- A and B post at the same moment
  const createOrder = async (u, label) => {
    const customId = crypto.randomUUID(), now = Date.now();
    let alloc = { displayId: '' };
    if (settings.orderIdV2Enabled) alloc = await bo(u.token, 'ALLOCATE_ORDER_ID', { source: 'app', mode: 'meter', operationKey: 'app-order:' + customId });
    const data = { customId, customerPhone: '0900000997', pickupAddress: 'MOCK ' + label, dropoffAddress: '', mapLink: '', pickupMapLink: '', dropoffMapLink: '',
      audioBase64: audioUrl, audioDurationMs: audioUrl ? 5000 : 0, status: 'pending', createdBy: u.phone, creatorId: u.uid, creatorName: u.name, iceOrder: false,
      timestamp: now, visibleOrderId: '001', isDongOrder: false, dongPrice: 0, appCommission: settings.appCommission ?? 500, adminOrderCommission: 0, serviceFee: 1000,
      customServiceFee: 0, domeFee: 0, isAdminOrder: false, excludedDriverIds: [], isLocked: false, isScheduled: false, scheduledAt: 0, alertRevision: 1,
      alertRequestedAt: now, alertExpiresAt: now + 60000, scheduledReminderSentAt: 0, dispatchRevision: 1, dispatchType: 'GLOBAL', dispatchCenterLat: 0,
      dispatchCenterLng: 0, dispatchCenterName: '', dispatchCenterSource: '', dispatchCenterRef: '', dispatchStartedAt: now, dispatchWave: '',
      dispatchHasClaim: false, dispatchClaimRevealAt: 0 };
    if (alloc.displayId) { data.orderDisplayIdV2 = alloc.displayId; data.orderIdSchemeVersion = 2; }
    const r = await bo(u.token, 'CREATE_ORDER', { orderDocumentId: customId, operationKey: 'app-order:' + customId, orderData: data });
    made.push(customId);
    return { id: customId, displayId: r.displayId, creator: u, postedAt: now };
  };
  const t0 = Date.now();
  const orders = await Promise.all([createOrder(A, 'A'), createOrder(B, 'B')]);
  console.log(`posted 2 orders in ${Date.now() - t0} ms (voice note: ${audioUrl ? 'yes, 5 s' : 'none found in storage'})`);

  // ---------- watch the offers of the 10 test drivers until ~6 s, then cancel
  const offersOf = async (o) => (await q(`SELECT "userId", wave, status, "isVip", "offeredAt", "acceptNotBefore", "revealNotBefore", "audioDurationMs" FROM app."DispatchOffer"
      WHERE "orderId" = $1 AND "userId" LIKE '89%' ORDER BY "userId"`, [o.id])).rows;
  const seen = new Map(orders.map((o) => [o.id, new Map()]));
  const deadline = t0 + 6000;
  while (Date.now() < deadline) {
    for (const o of orders) for (const r of await offersOf(o)) if (!seen.get(o.id).has(r.userId)) seen.get(o.id).set(r.userId, { ...r, seenAt: Date.now() - o.postedAt });
    await sleep(150);
  }
  for (const o of orders) {
    await bo(o.creator.token, 'CANCEL_ORDER', { orderId: o.id });
    o.cancelledAt = Date.now() - o.postedAt;
  }
  await sleep(2500);

  // ---------- results
  for (const o of orders) {
    const s = seen.get(o.id), others = users.filter((u) => u.uid !== o.creator.uid);
    console.log(`\nORDER ${o.displayId || o.id.slice(0, 8)} by ${o.creator.name} (${o.creator.uid})  cancelled at +${(o.cancelledAt / 1000).toFixed(1)} s`);
    console.log('  driver   kind        wave  offered after  accept lock  visible after');
    for (const u of others) {
      const r = s.get(u.uid);
      const kind = u.vip ? 'VIP' : u.busy ? 'busy' : 'free';
      console.log(`  ${u.uid}     ${kind.padEnd(10)}  ${(r?.wave || '-').padEnd(4)}  ${r ? ((Number(r.offeredAt) - o.postedAt) / 1000).toFixed(1).padStart(5) + ' s' : '  NOT REACHED'}      ${r ? ((Number(r.acceptNotBefore) - Number(r.offeredAt)) / 1000).toFixed(1) + ' s' : ''}${r ? '        ' + (r.seenAt / 1000).toFixed(1) + ' s' : ''}`);
    }
    const reached = others.filter((u) => s.has(u.uid));
    check(!s.has(o.creator.uid), `${o.creator.name}: the creator does not get their own order`);
    check(s.has((o.creator === A ? B : A).uid), `${o.creator.name}: the other poster gets it`);
    check(reached.filter((u) => !u.busy).length === 7, `${o.creator.name}: all 7 VIP + free drivers reached`, `${reached.filter((u) => !u.busy).length}/7`);
    for (const u of others.filter((x) => !x.busy)) {
      const r = s.get(u.uid); if (!r) continue;
      check(r.wave === 'G1' && Number(r.offeredAt) - o.postedAt < 2500, `${o.creator.name}: ${u.uid} (${u.vip ? 'VIP' : 'free'}) in the first wave at once`, `${r.wave} +${Number(r.offeredAt) - o.postedAt} ms`);
      const lock = u.vip ? 0 : Number(r.audioDurationMs || 0) + 3000;
      check(Number(r.acceptNotBefore) - Number(r.offeredAt) === lock, `${o.creator.name}: ${u.uid} accept lock ${u.vip ? '0 s (VIP)' : (lock / 1000) + ' s (voice note + 3 s)'}`);
      if (audioUrl) check(Number(r.audioDurationMs) === 5000 && Number(r.revealNotBefore) - Number(r.offeredAt) === 8000,
        `${o.creator.name}: ${u.uid} gets the 5 s voice note (details shown after voice + 3 s)`);
    }
    for (const u of others.filter((x) => x.busy)) {
      const r = s.get(u.uid);
      check(r && r.wave === 'G2' && Number(r.offeredAt) - o.postedAt >= 4900, `${o.creator.name}: ${u.uid} (busy) only after 5 s`, r ? `${r.wave} +${Number(r.offeredAt) - o.postedAt} ms` : 'not reached before the cancel');
    }
    const st = (await q(`SELECT status FROM app."RideOrder" WHERE "$id" = $1`, [o.id])).rows[0]?.status;
    check(/cancel/i.test(st || ''), `${o.creator.name}: cancel accepted`, st);
  }
} catch (e) {
  check(false, 'run', e.message);
} finally {
  const del = async (sql, p) => q(sql, p).then((r) => r.rowCount).catch(() => 0);
  const ids = [...made, ...fakeBusy];
  let n = 0;
  n += await del(`DELETE FROM app."DispatchOffer" WHERE "orderId" = ANY($1)`, [ids]);
  n += await del(`DELETE FROM app."DispatchClaim" WHERE "orderId" = ANY($1)`, [ids]);
  n += await del(`DELETE FROM app."ChatMessage" WHERE "channelId" = ANY($1) OR text LIKE '%MOCK %'`, [ids]);
  n += await del(`DELETE FROM app."RideOrder" WHERE "$id" = ANY($1)`, [ids]);
  n += await del(`DELETE FROM app."DispatchVip" WHERE "$id" LIKE 'vip-mock-user-%'`);
  n += await del(`DELETE FROM app."ActiveDriverLocation" WHERE "$id" LIKE 'loc-mock-user-%'`);
  n += await del(`DELETE FROM app."DriverProfile" WHERE "$id" LIKE 'mock-user-%'`);
  n += await del(`DELETE FROM app."LegacySessionV2" WHERE "accountDocumentId" LIKE 'mock-user-%'`);
  n += await del(`DELETE FROM app."UserAccount" WHERE "$id" LIKE 'mock-user-%'`);
  console.log('\nRESULT');
  for (const [ok, label, d] of results) console.log(`  ${ok ? '✔' : '✘'} ${label}${d ? '  (' + d + ')' : ''}`);
  console.log(`  cleanup: ${n} rows (test drivers 8901-8910, their orders, offers, sessions)`);
  console.log(failed ? `\n${failed} FAILED` : '\nALL PASSED');
  await pool.end();
  process.exit(failed ? 1 : 0);
}
