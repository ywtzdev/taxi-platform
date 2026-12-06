import test from 'node:test';
import assert from 'node:assert/strict';

process.env.DATABASE_URL ??= 'postgres://unit:unit@127.0.0.1:5432/unit_test';
process.env.NODE_ENV ??= 'test';
const { check, shape } = await import('../src/public/policy.js');

const driver = { kind: 'user', role: 'driver', userId: 'D1', phone: '09111', $id: 'u1' };
const otherDriver = { kind: 'user', role: 'driver', userId: 'D2', phone: '09222', $id: 'u2' };
const customer = { kind: 'customer', role: 'customer', userId: 'C1', phone: '09555', $id: 'c1' };
const otherCustomer = { kind: 'customer', role: 'customer', userId: 'C2', phone: '09666', $id: 'c2' };
const staff = { kind: 'user', role: 'admin', userId: 'A1', phone: '09000', $id: 'a1' };

const canRead = (actor, doc) => {
  const decision = check('read', 'ChatMessage', actor, { queries: [] });
  return shape([doc], decision, actor, { customerOrders: new Set() }).length === 1;
};

const globalSys = (text, extra = {}) => ({
  $id: 'n1',
  chatCategory: 'system_notifications',
  channelId: 'global',
  text,
  message: text,
  ...extra,
});

test('system_notifications global order banners reach Drivers and owning Customers without leaking Staff alerts', () => {
  const acceptDoc = globalSys('ACCEPT_NOTI_V4|App-M001|D2|09222|ord-1|09555|16.8|96.1');
  const freezeDoc = globalSys('FREEZE_NOTI|App-M001|09555');
  const cancelDoc = globalSys('CANCEL_NOTI|App-M001|Admin|09111');
  const adminEscDoc = globalSys('ADMIN_CHAT_REQ|ord-1|App-M001|D1|DriverOne|Driver', { type: 'admin_connect_request' });
  const topupDoc = globalSys('💰 ငွေသွင်းလွှာအသစ်: ID-0821 (09000000106) မှ 5000 Ks ငွေသွင်းရန် တောင်းဆိုထားပါသည်။');

  // ACCEPT_NOTI_V4: drivers, staff, and owning customer see it; unrelated customer does NOT.
  assert.equal(canRead(driver, acceptDoc), true);
  assert.equal(canRead(staff, acceptDoc), true);
  assert.equal(canRead(customer, acceptDoc), true);
  assert.equal(canRead(otherCustomer, acceptDoc), false);

  // FREEZE_NOTI: drivers, staff, and owning customer see it; unrelated customer does NOT.
  assert.equal(canRead(driver, freezeDoc), true);
  assert.equal(canRead(staff, freezeDoc), true);
  assert.equal(canRead(customer, freezeDoc), true);
  assert.equal(canRead(otherCustomer, freezeDoc), false);

  // CANCEL_NOTI (global): staff and the cancelled accepted driver see it; other drivers and customers do NOT.
  assert.equal(canRead(driver, cancelDoc), true);
  assert.equal(canRead(staff, cancelDoc), true);
  assert.equal(canRead(otherDriver, cancelDoc), false);
  assert.equal(canRead(customer, cancelDoc), false);

  // Staff-only alerts (ADMIN_CHAT_REQ & Top-up requests): ONLY Staff see them!
  assert.equal(canRead(staff, adminEscDoc), true);
  assert.equal(canRead(driver, adminEscDoc), false);
  assert.equal(canRead(customer, adminEscDoc), false);

  assert.equal(canRead(staff, topupDoc), true);
  assert.equal(canRead(driver, topupDoc), false);
  assert.equal(canRead(customer, topupDoc), false);
});
