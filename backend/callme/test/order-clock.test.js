// CALLME_ORDER_SERVER_CLOCK_V1: a new order's times follow the server clock, keeping the durations the app chose.
import test from 'node:test';
import assert from 'node:assert/strict';
import { serverClockOrder } from '../src/compat/functions.js';

test('a phone 2 minutes behind: every order time moves onto the server clock', () => {
  const now = 1_800_000_000_000, phone = now - 120_000;
  const body = { action: 'CREATE_ORDER', orderData: { timestamp: phone, alertRequestedAt: phone, alertExpiresAt: phone + 60_000,
    dispatchStartedAt: phone, scheduledAt: now + 3_600_000, dongPrice: 5000 } };
  const out = serverClockOrder(body, now).orderData;
  assert.equal(out.timestamp, now);
  assert.equal(out.alertRequestedAt, now);
  assert.equal(out.alertExpiresAt, now + 60_000);
  assert.equal(out.dispatchStartedAt, now);
  assert.equal(out.scheduledAt, now + 3_600_000); // a time the user picked stays as picked
  assert.equal(out.dongPrice, 5000);
  assert.equal(body.orderData.timestamp, phone); // the caller's object is not changed
});

test('a correct clock and odd input are left alone', () => {
  const now = 1_800_000_000_000;
  const ok = { action: 'CREATE_ORDER', orderData: { timestamp: now - 400, alertExpiresAt: now + 59_600 } };
  assert.equal(serverClockOrder(ok, now), ok);
  for (const b of [{ action: 'CREATE_ORDER' }, { action: 'CREATE_ORDER', orderData: { timestamp: 0 } }, { action: 'CREATE_ORDER', orderData: { timestamp: 'x' } }]) {
    assert.equal(serverClockOrder(b, now), b);
  }
});
