// Fake (test) order accept window + realism v2, ported from the hosted backend test (runs against the adapted runtime).
import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import vm from "node:vm";
import crypto from "node:crypto";

const source = fs.readFileSync(new URL("../legacy/push-events/main.runtime.js", import.meta.url), "utf8");
const block = source.slice(source.indexOf("// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_BEGIN"),
  source.indexOf("// CALLMETAXI_GLOBAL_TEST_ORDER_SERVER_V1_END"));

function harness(seconds) {
  let now = 1_800_000_000_000, randomCalls = 0, workerRequest;
  const lastRange = [];
  const docs = new Map(), pushes = [], sleeps = [], writes = [];
  const copy = value => JSON.parse(JSON.stringify(value));
  const databases = {
    async getDocument({ collectionId, documentId }) {
      assert.equal(collectionId, "TestOrderEventV1");
      if (!docs.has(documentId)) throw Object.assign(new Error("missing"), { code: 404 });
      return copy(docs.get(documentId));
    },
    async createDocument({ collectionId, documentId, data }) {
      writes.push(collectionId); docs.set(documentId, copy(data)); return copy(data);
    },
    async updateDocument({ collectionId, documentId, data }) {
      writes.push(collectionId); docs.set(documentId, { ...docs.get(documentId), ...copy(data) });
      return copy(docs.get(documentId));
    },
    async deleteDocument({ collectionId, documentId }) {
      writes.push(collectionId); docs.delete(documentId);
    }
  };
  const context = vm.createContext({
    DATABASE_ID: "callmetaxi", Buffer, URL, createHash: crypto.createHash, randomBytes: crypto.randomBytes,
    crypto: { randomInt(min, max) { randomCalls++; lastRange.push([min, max]); return Math.min(max - 1, Math.max(min, seconds)); } },
    Date: { now: () => now },
    setTimeout(fn, ms) { sleeps.push(ms); now += ms; fn(); },
    capture: {
      async upload() { now += 5_000; return "https://example.test/audio.m4a"; },
      async spawn(runtime, eventId, workerToken) { workerRequest = { eventId, workerToken, testDisclosure: "TEST" }; return "worker"; },
      async send(db, payload) { pushes.push({ at: now, payload: copy(payload) }); return { successCount: 2, failureCount: 0 }; }
    }
  });
  vm.runInContext(block + `
    callmeTestActor = async () => ({ $id: "creator", userId: "0000", name: "fixture", phone: "fixture" });
    callmeTestCleanup = async () => {};
    callmeTestAcquireLock = async () => {};
    callmeTestReleaseLock = async () => {};
    callmeTestAudio = () => Buffer.from("fixture");
    callmeTestUploadAudio = capture.upload;
    callmeTestSpawnWorker = capture.spawn;
    callmeTestSendGlobal = capture.send;
    callmeTestDeleteAudio = async () => {};
    globalThis.api = { create: callmeTestCreate, worker: callmeTestWorker,
      payload: callmeTestPushPayload, delay: callmeTestPostUnlockDelay };
  `, context);
  return { api: context.api, runtime: { databases }, docs, pushes, sleeps, writes,
    now: () => now, randomCalls: () => randomCalls, worker: () => workerRequest, ranges: lastRange };
}

// The worker splits long waits and re-spawns itself; follow the chain like Appwrite would.
async function runWorker(h, limit = 30) {
  let result;
  for (let i = 0; i < limit; i += 1) {
    result = await h.api.worker(h.runtime, h.worker());
    if (!result?.rescheduled) return result;
  }
  throw new Error("worker chain did not finish");
}

function body(recordedAudioDurationMs = 8_000, introAudioDurationMs = 2_000) {
  return { testDisclosure: "TEST", orderSuffix: "123", acceptedUserId: "0989",
    locationLink: "https://www.google.com/maps/search/?api=1&query=16.8,96.1",
    operationKey: "one-operation", recordedAudioDurationMs, introAudioDurationMs };
}

for (const seconds of [1, 2, 3]) {
  for (const [recorded, intro] of [[250, 0], [8_000, 2_000], [25_000, 15_000]]) {
    test(`fake lifecycle: ${seconds}s open interval, ${recorded}+${intro}ms audio`, async () => {
      const h = harness(seconds);
      const created = await h.api.create(h.runtime, body(recorded, intro));
      const event = h.docs.get(created.eventId);
      assert.equal(event.createdAt, 1_800_000_005_000, "upload latency is outside the timer");
      assert.equal(event.acceptAt - event.createdAt, recorded + intro + 3_000 + seconds * 1_000);
      assert.equal(h.pushes[0].payload.action, "TEST_ORDER_NEW_V1");
      assert.equal(h.pushes[0].payload.postUnlockDelayMs, String(seconds * 1_000));
      const duplicate = await h.api.create(h.runtime, body(recorded, intro));
      assert.equal(duplicate.duplicate, true);
      assert.equal(duplicate.acceptAt, created.acceptAt);
      assert.equal(h.randomCalls(), 1, "retry must not reroll");
      assert.equal(h.pushes.length, 1, "retry must not republish NEW");
      const accepted = await runWorker(h);
      assert.equal(accepted.status, "ACCEPTED");
      assert.equal(h.pushes[1].at, event.acceptAt);
      assert.equal(h.pushes[1].payload.postUnlockDelayMs, String(seconds * 1_000));
      assert.equal(h.pushes[1].payload.acceptedUserId, "0989");
      assert.equal(h.pushes[1].payload.action, "TEST_ORDER_ACCEPTED_V1");
      assert.equal(h.docs.has(created.eventId), false, "normal cleanup still runs");
      assert.ok(h.writes.every(c => c === "TestOrderEventV1"), "no real order or finance writes");
      assert.equal(h.sleeps.at(-1), 30_000);
    });
  }
}

test("a recipient cannot turn a fake button tap into server acceptance", async () => {
  const h = harness(2);
  const created = await h.api.create(h.runtime, body());
  await assert.rejects(h.api.worker(h.runtime, { ...h.worker(), workerToken: "recipient-tap" }),
    e => e.code === "TEST_WORKER_DENIED");
  assert.equal(h.docs.get(created.eventId).status, "PENDING");
  assert.equal(h.pushes.length, 1);
});

test("old events with the previous 3001ms deadline remain compatible", () => {
  const h = harness(1);
  assert.equal(h.api.delay({ createdAt: 1_000, acceptAt: 4_001,
    recordedAudioDurationMs: 5_000, introAudioDurationMs: 1_000 }), 2_000);
});

// CALLMETAXI_FAKE_ORDER_REALISM_V2
for (const [mode, min, max, pick] of [["FAST", 1, 3, 2], ["MEDIUM", 3, 10, 7], ["SLOW", 10, 30, 25]]) {
  test(`take mode ${mode} picks ${min}-${max}s after the countdown and still accepts`, async () => {
    const h = harness(pick);
    const created = await h.api.create(h.runtime, { ...body(), acceptMode: mode });
    assert.deepEqual(h.ranges[0], [min, max + 1]);
    const event = h.docs.get(created.eventId);
    assert.equal(event.acceptAt - event.createdAt, 8_000 + 2_000 + 3_000 + pick * 1_000);
    assert.equal(h.pushes[0].payload.postUnlockDelayMs, String(pick * 1_000));
    assert.equal(h.pushes[0].payload.acceptMode, "TAKEN");
    const result = await runWorker(h);
    assert.equal(result.status, "ACCEPTED");
    assert.equal(h.pushes[1].at, event.acceptAt);
    assert.ok(h.sleeps.slice(0, -1).every(ms => ms <= 9_000 || ms === 30_000), "no single long sleep");
  });
}

test("take mode NONE: nobody takes it, no accepted push, alert window runs out", async () => {
  const h = harness(2);
  const created = await h.api.create(h.runtime, { ...body(), acceptMode: "NONE", acceptedUserId: "" });
  const event = h.docs.get(created.eventId);
  assert.equal(h.randomCalls(), 0);
  assert.equal(event.acceptedAccountId, "NO_TAKER");
  assert.equal(event.acceptAt - event.createdAt, 120_000);
  const pushed = h.pushes[0].payload;
  assert.equal(pushed.acceptMode, "NONE");
  assert.equal(pushed.acceptedUserId, "", "older apps skip it instead of inventing a winner");
  assert.equal(pushed.postUnlockDelayMs, "0");
  assert.equal(pushed.alertExpiresAt, String(event.createdAt + 120_000));
  const result = await runWorker(h);
  assert.equal(result.status, "EXPIRED");
  assert.equal(h.pushes.length, 1, "no ACCEPTED fanout");
  assert.equal(h.docs.get(created.eventId).status, "EXPIRED");
});

test("typed pickup text goes into the NEW push and real-style body; link is never the body", async () => {
  const h = harness(1);
  await h.api.create(h.runtime, { ...body(), pickupText: "  နေမျိုးသူရလမ်း\n ထိပ် " });
  const pushed = h.pushes[0].payload;
  assert.equal(pushed.pickupAddress, "နေမျိုးသူရလမ်း ထိပ်");
  assert.equal(pushed.body, "App-M123 • နေမျိုးသူရလမ်း ထိပ် → ");
  assert.doesNotMatch(pushed.body, /google|0 Ks|မဖော်ပြထားပါ/);
});

test("blank pickup keeps the real blank shape and an unknown take mode is rejected", async () => {
  const h = harness(1);
  await h.api.create(h.runtime, body());
  assert.equal(h.pushes[0].payload.body, "App-M123 •  → ");
  assert.equal(h.pushes[0].payload.pickupAddress, "");
  const h2 = harness(1);
  await assert.rejects(h2.api.create(h2.runtime, { ...body(), acceptMode: "LATER" }), /ယူမည့်အချိန်/);
});
