// Read only: what a Customer's app gets for its latest rides (driver tracking + price), and the demand messages.
//   docker exec callme-core-api-1 node scripts/diag-customer-ride.js
import { pool } from '../src/db.js';
import { initFunctions, runNative, legacy } from '../src/compat/functions.js';

await initFunctions();
const hooks = legacy().hooks;
const orders = (await pool.query(`SELECT "$id" id, coalesce(nullif("orderDisplayIdV2",''), left("$id",8)) disp, status, "creatorId", "acceptedBy",
    "isDongOrder", "dongPrice", "adminOrderCommission", "customerDemandFare", "$createdAt" t
  FROM app."RideOrder" WHERE "customerPortalOrder" IS TRUE AND coalesce("acceptedBy",'') <> '' ORDER BY "$createdAt" DESC LIMIT 3`)).rows;
const now = Date.now();
for (const o of orders) {
  console.log(`\n== ${o.disp}  status=${o.status}  driver=${o.acceptedBy}  posted ${Math.round((now - new Date(o.t)) / 60000)} min ago`);
  const cust = (await pool.query(`SELECT "userId", role FROM app."Customer" WHERE "userId" = $1 LIMIT 1`, [o.creatorId])).rows[0];
  if (!cust) { console.log('  customer account not found'); continue; }
  const actor = { userId: cust.userId, role: 'Customer' };
  try {
    const r = await runNative(({ api }) => hooks.customerDriverTracking(api, actor, { orderId: o.id, includeRoute: false, includeDriverInfo: false }), { isolation: 'READ COMMITTED' });
    console.log(`  tracking: driverLocationState=${r.driverLocationState} rideStage=${r.rideStage} status=${r.status}`
      + (r.driver ? ` driver lat/lng=${r.driver.lat},${r.driver.lng} age=${Math.round((Date.now() - r.driver.lastUpdated) / 1000)}s` : ' driver=none'));
  } catch (e) { console.log(`  tracking FAILED: ${e.publicCode || e.code || ''} ${e.message}`); }
  try {
    const page = await runNative(({ api }) => hooks.customerOrdersPage(api, actor, { view: 'CURRENT', offset: 0 }), { isolation: 'READ COMMITTED' });
    const item = (page.items || []).find((i) => i.id === o.id);
    console.log(item ? `  order page: dongPrice=${item.dongPrice} commission=${item.adminOrderCommission} demand=${item.customerDemandFare ?? '(not sent)'}` : '  order page: not in CURRENT (closed)');
  } catch (e) { console.log(`  order page FAILED: ${e.message}`); }
  console.log(`  database: dongPrice=${o.dongPrice} commission=${o.adminOrderCommission} customerDemandFare=${o.customerDemandFare}`);
  const locs = (await pool.query(`SELECT phone, round(lat::numeric,5) lat, round(lng::numeric,5) lng, "lastUpdated", "$updatedAt" u FROM app."ActiveDriverLocation" WHERE phone = $1`, [o.acceptedBy])).rows;
  if (!locs.length) console.log('  driver GPS rows: none for this phone');
  for (const l of locs) console.log(`  driver GPS row: ${l.lat},${l.lng} fix age=${Math.round((now - Number(l.lastUpdated)) / 1000)}s, row written ${Math.round((now - new Date(l.u)) / 1000)}s ago`);
  const msgs = (await pool.query(`SELECT text, timestamp FROM app."ChatMessage" WHERE "channelId" = $1 AND text LIKE '%Demand%' ORDER BY timestamp`, [o.id])).rows;
  for (const m of msgs) console.log(`  demand message: ${String(m.text).replace(/\n/g, ' | ')}`);
}
await pool.end();
process.exit(0);
